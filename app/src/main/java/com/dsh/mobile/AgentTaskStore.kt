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

    /**
     * Persists scheduler state only while the caller still owns a non-expired lease.
     * Lease verification and task update share one SQLite transaction, closing the
     * check-then-write race between a heartbeat and a competing scheduler.
     */
    @Synchronized
    fun saveOwned(task: AgentTask, ownerId: String): Boolean {
        require(task.id.isNotBlank() && ownerId.isNotBlank())
        val db = writableDatabase
        db.beginTransaction()
        try {
            val ownsLiveLease = db.query(
                EXECUTION_LEASE_TABLE,
                arrayOf("owner_id"),
                "task_id = ? AND owner_id = ? AND expires_at > ?",
                arrayOf(task.id, ownerId, System.currentTimeMillis().toString()),
                null, null, null, "1"
            ).use { it.moveToFirst() }
            if (!ownsLiveLease) return false
            save(task)
            db.setTransactionSuccessful()
            return true
        } finally {
            db.endTransaction()
        }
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

    /**
     * Claims exclusive execution ownership for a task across scheduler instances and processes.
     * The transaction makes expiry inspection and lease replacement atomic in SQLite.
     */
    fun acquireExecutionLease(
        taskId: String,
        ownerId: String,
        nowEpochMillis: Long,
        leaseDurationMillis: Long
    ): Boolean {
        require(taskId.isNotBlank() && ownerId.isNotBlank())
        require(leaseDurationMillis in MIN_EXECUTION_LEASE_MILLIS..MAX_EXECUTION_LEASE_MILLIS)
        val db = writableDatabase
        db.beginTransaction()
        try {
            var currentOwner: String? = null
            var expiresAt = Long.MIN_VALUE
            db.query(
                EXECUTION_LEASE_TABLE,
                arrayOf("owner_id", "expires_at"),
                "task_id = ?",
                arrayOf(taskId),
                null, null, null, "1"
            ).use { cursor ->
                if (cursor.moveToFirst()) {
                    currentOwner = cursor.getString(0)
                    expiresAt = cursor.getLong(1)
                }
            }
            if (!AgentExecutionLeasePolicy.canAcquire(
                    currentOwner, expiresAt.takeIf { currentOwner != null }, ownerId, nowEpochMillis
                )) {
                return false
            }
            val values = ContentValues().apply {
                put("task_id", taskId)
                put("owner_id", ownerId)
                put("expires_at", nowEpochMillis + leaseDurationMillis)
            }
            db.insertWithOnConflict(
                EXECUTION_LEASE_TABLE, null, values, SQLiteDatabase.CONFLICT_REPLACE
            )
            db.setTransactionSuccessful()
            return true
        } finally {
            db.endTransaction()
        }
    }

    /** Extends only a still-live lease owned by this executor; expired leases cannot be revived. */
    fun renewExecutionLease(
        taskId: String,
        ownerId: String,
        nowEpochMillis: Long,
        leaseDurationMillis: Long
    ): Boolean {
        require(leaseDurationMillis in MIN_EXECUTION_LEASE_MILLIS..MAX_EXECUTION_LEASE_MILLIS)
        val values = ContentValues().apply { put("expires_at", nowEpochMillis + leaseDurationMillis) }
        return writableDatabase.update(
            EXECUTION_LEASE_TABLE,
            values,
            "task_id = ? AND owner_id = ? AND expires_at > ?",
            arrayOf(taskId, ownerId, nowEpochMillis.toString())
        ) == 1
    }

    fun releaseExecutionLease(taskId: String, ownerId: String): Boolean =
        writableDatabase.delete(
            EXECUTION_LEASE_TABLE,
            "task_id = ? AND owner_id = ?",
            arrayOf(taskId, ownerId)
        ) == 1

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
        createExecutionLeaseTable(db)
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
        if (oldVersion < 3) createExecutionLeaseTable(db)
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
                .put("acpSessionId", step.acpSessionId ?: JSONObject.NULL)
                .put("executionId", step.executionId ?: JSONObject.NULL)
                .put("qualityGateRound", step.qualityGateRound))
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
            val executionId = item.opt("executionId").takeUnless { it == null || it == JSONObject.NULL } as? String
            val qualityGateRound = item.optInt("qualityGateRound", 0)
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
                acpSessionId = acpSessionId,
                executionId = executionId,
                qualityGateRound = qualityGateRound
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
        private const val DATABASE_VERSION = 3
        private const val TABLE = "agent_tasks"
        private const val EXECUTION_LEASE_TABLE = "agent_task_execution_leases"
        private const val MIN_EXECUTION_LEASE_MILLIS = 30_000L
        private const val MAX_EXECUTION_LEASE_MILLIS = 10 * 60_000L

        private fun createExecutionLeaseTable(db: SQLiteDatabase) {
            db.execSQL(
                """CREATE TABLE IF NOT EXISTS $EXECUTION_LEASE_TABLE (
                    task_id TEXT PRIMARY KEY NOT NULL,
                    owner_id TEXT NOT NULL,
                    expires_at INTEGER NOT NULL
                )"""
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_agent_execution_lease_expiry ON $EXECUTION_LEASE_TABLE(expires_at)")
        }
    }
}
