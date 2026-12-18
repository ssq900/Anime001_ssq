package com.dsh.mobile

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject

/** Durable, schema-versioned storage for resumable multi-agent task graphs. */
class AgentTaskStore(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    DATABASE_NAME,
    null,
    DATABASE_VERSION
) {
    private val keyProvider = AndroidKeystoreTaskKeyProvider()
    private val payloadCipher = TaskPayloadCipher(
        keyProvider,
        AgentResourceSettings(context).snapshot().maxTaskPayloadBytes
    )
    // Legacy v1 rows predate the user-configurable write limit. Migration must
    // preserve every payload within the format's historical 16 MiB envelope.
    private val migrationCipher = TaskPayloadCipher(
        keyProvider,
        AgentResourceLimits.MAX_TASK_PAYLOAD_BYTES
    )

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.execSQL("PRAGMA secure_delete=ON")
    }

    @Synchronized
    fun save(task: AgentTask) {
        require(task.id.isNotBlank()) { "Task ID must not be blank" }
        val values = ContentValues().apply {
            put("task_id", task.id)
            // Keep queryable operational metadata, but never duplicate task content in plaintext.
            put("goal", "")
            put("status", task.status.name)
            put("created_at", task.createdAtEpochMillis)
            put("updated_at", task.updatedAtEpochMillis)
            put("payload", "")
            put("payload_encrypted", payloadCipher.encrypt(task.id, encode(task).toString()))
        }
        writableDatabase.insertWithOnConflict(TABLE, null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun find(taskId: String): AgentTask? {
        readableDatabase.query(
            TABLE, arrayOf("payload_encrypted"), "task_id = ?", arrayOf(taskId),
            null, null, null, "1"
        ).use { cursor ->
            if (!cursor.moveToFirst()) return null
            return decode(taskId, cursor.getBlob(0))
        }
    }

    @Synchronized
    fun recent(limit: Int = 10): List<AgentTask> {
        require(limit > 0)
        // Bound bulk decryption/memory use even if a caller requests more.
        val boundedLimit = limit.coerceAtMost(10)
        val tasks = ArrayList<AgentTask>()
        readableDatabase.query(
            TABLE, arrayOf("task_id", "payload_encrypted"), null, null, null, null,
            "updated_at DESC", boundedLimit.toString()
        ).use { cursor ->
            while (cursor.moveToNext()) {
                tasks += decode(cursor.getString(0), cursor.getBlob(1))
            }
        }
        return tasks
    }

    @Synchronized
    fun delete(taskId: String): Boolean =
        writableDatabase.delete(TABLE, "task_id = ?", arrayOf(taskId)) > 0

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE $TABLE (
                task_id TEXT PRIMARY KEY NOT NULL,
                goal TEXT NOT NULL,
                status TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                payload TEXT NOT NULL,
                payload_encrypted BLOB NOT NULL
            )"""
        )
        db.execSQL("CREATE INDEX idx_agent_tasks_updated ON $TABLE(updated_at DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE $TABLE ADD COLUMN payload_encrypted BLOB")
            val legacyRows = ArrayList<Pair<String, String>>()
            db.query(TABLE, arrayOf("task_id", "payload"), null, null, null, null, null).use { cursor ->
                while (cursor.moveToNext()) {
                    legacyRows += cursor.getString(0) to cursor.getString(1)
                }
            }
            legacyRows.forEach { (taskId, payload) ->
                val values = ContentValues().apply {
                    put("goal", "")
                    put("payload", "")
                    put("payload_encrypted", migrationCipher.encrypt(taskId, payload))
                }
                check(db.update(TABLE, values, "task_id = ?", arrayOf(taskId)) == 1) {
                    "Unable to migrate encrypted task payload"
                }
            }
        }
    }

    private fun encode(task: AgentTask): JSONObject {
        val steps = JSONArray()
        task.steps.forEach { step ->
            val dependencies = JSONArray()
            step.dependencies.forEach(dependencies::put)
            steps.put(JSONObject()
                .put("id", step.id)
                .put("role", step.role.name)
                .put("title", step.title)
                .put("instruction", step.instruction)
                .put("dependencies", dependencies)
                .put("status", step.status.name)
                .put("attempts", step.attempts)
                .put("output", step.output ?: JSONObject.NULL)
                .put("error", step.error ?: JSONObject.NULL)
                .put("acpSessionId", step.acpSessionId ?: JSONObject.NULL))
        }
        return JSONObject()
            .put("id", task.id)
            .put("goal", task.goal)
            .put("status", task.status.name)
            .put("createdAtEpochMillis", task.createdAtEpochMillis)
            .put("updatedAtEpochMillis", task.updatedAtEpochMillis)
            .put("workspacePath", task.workspacePath ?: JSONObject.NULL)
            .put("steps", steps)
    }

    private fun decode(taskId: String, encryptedPayload: ByteArray): AgentTask {
        val json = JSONObject(payloadCipher.decrypt(taskId, encryptedPayload))
        val stepsJson = json.optJSONArray("steps") ?: JSONArray()
        val steps = ArrayList<AgentStep>(stepsJson.length())
        for (index in 0 until stepsJson.length()) {
            val item = stepsJson.getJSONObject(index)
            val dependenciesJson = item.optJSONArray("dependencies") ?: JSONArray()
            val dependencies = (0 until dependenciesJson.length()).map { dependenciesJson.getString(it) }
            val output = item.opt("output").takeUnless { it == null || it == JSONObject.NULL } as? String
            val error = item.opt("error").takeUnless { it == null || it == JSONObject.NULL } as? String
            val acpSessionId = item.opt("acpSessionId").takeUnless { it == null || it == JSONObject.NULL } as? String
            steps += AgentStep(
                id = item.getString("id"),
                role = AgentRole.valueOf(item.getString("role")),
                title = item.getString("title"),
                instruction = item.getString("instruction"),
                dependencies = dependencies,
                status = AgentStepStatus.valueOf(item.getString("status")),
                attempts = item.optInt("attempts", 0),
                output = output,
                error = error,
                acpSessionId = acpSessionId
            )
        }
        return AgentTask(
            id = json.getString("id"),
            goal = json.getString("goal"),
            status = AgentTaskStatus.valueOf(json.getString("status")),
            steps = steps,
            createdAtEpochMillis = json.getLong("createdAtEpochMillis"),
            updatedAtEpochMillis = json.getLong("updatedAtEpochMillis"),
            workspacePath = json.opt("workspacePath").takeUnless { it == null || it == JSONObject.NULL } as? String
        )
    }

    companion object {
        private const val DATABASE_NAME = "dsh_agent_tasks.db"
        private const val DATABASE_VERSION = 2
        private const val TABLE = "agent_tasks"
    }
}
