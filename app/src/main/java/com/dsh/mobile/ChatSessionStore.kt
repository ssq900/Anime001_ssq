package com.dsh.mobile

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Bounded local transcript storage. ACP credentials and runtime secrets are never stored here. */
class ChatSessionStore(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    DATABASE_NAME,
    null,
    DATABASE_VERSION
) {
    data class SessionSummary(
        val sessionId: String,
        val title: String,
        val workspacePath: String,
        val updatedAt: Long,
        val messageCount: Int
    )

    data class StoredMessage(
        val sequence: Long,
        val author: String,
        val body: String,
        val user: Boolean
    )

    @Synchronized
    fun saveSession(sessionId: String, workspacePath: String, title: String = DEFAULT_TITLE) {
        require(sessionId.isNotBlank() && workspacePath.startsWith("/"))
        val now = System.currentTimeMillis()
        val values = ContentValues().apply {
            put("session_id", sessionId)
            put("workspace_path", workspacePath)
            put("title", title.take(MAX_TITLE_CHARS))
            put("created_at", now)
            put("updated_at", now)
        }
        writableDatabase.insertWithOnConflict(SESSIONS, null, values, SQLiteDatabase.CONFLICT_IGNORE)
        writableDatabase.update(
            SESSIONS,
            ContentValues().apply {
                put("workspace_path", workspacePath)
                put("updated_at", now)
            },
            "session_id = ?",
            arrayOf(sessionId)
        )
    }

    @Synchronized
    fun appendMessage(sessionId: String, author: String, body: String, user: Boolean) {
        require(sessionId.isNotBlank())
        val db = writableDatabase
        db.beginTransaction()
        try {
            val sequence = db.rawQuery(
                "SELECT COALESCE(MAX(sequence), -1) + 1 FROM $MESSAGES WHERE session_id = ?",
                arrayOf(sessionId)
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else 0L }
            val values = ContentValues().apply {
                put("session_id", sessionId)
                put("sequence", sequence)
                put("author", author.take(MAX_AUTHOR_CHARS))
                put("body", body.take(MAX_MESSAGE_CHARS))
                put("is_user", if (user) 1 else 0)
                put("created_at", System.currentTimeMillis())
            }
            db.insertOrThrow(MESSAGES, null, values)
            db.execSQL(
                "DELETE FROM $MESSAGES WHERE session_id = ? AND sequence NOT IN " +
                    "(SELECT sequence FROM $MESSAGES WHERE session_id = ? ORDER BY sequence DESC LIMIT ?)",
                arrayOf(sessionId, sessionId, MAX_MESSAGES_PER_SESSION)
            )
            val sessionUpdate = ContentValues().apply {
                put("updated_at", System.currentTimeMillis())
            }
            db.update(SESSIONS, sessionUpdate, "session_id = ?", arrayOf(sessionId))
            if (user) {
                val title = body.trim().take(MAX_TITLE_CHARS).ifBlank { DEFAULT_TITLE }
                db.execSQL(
                    "UPDATE $SESSIONS SET title = CASE WHEN title = ? THEN ? ELSE title END WHERE session_id = ?",
                    arrayOf(DEFAULT_TITLE, title, sessionId)
                )
            }
            db.execSQL(
                "DELETE FROM $SESSIONS WHERE session_id NOT IN " +
                    "(SELECT session_id FROM $SESSIONS ORDER BY updated_at DESC LIMIT ?)",
                arrayOf(MAX_SESSIONS)
            )
            db.execSQL(
                "DELETE FROM $MESSAGES WHERE message_id NOT IN " +
                    "(SELECT message_id FROM $MESSAGES ORDER BY message_id DESC LIMIT ?)",
                arrayOf(MAX_TOTAL_MESSAGES)
            )
            db.execSQL(
                "DELETE FROM $MESSAGES WHERE session_id NOT IN (SELECT session_id FROM $SESSIONS)"
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun updateLatestAssistantMessage(sessionId: String, body: String) {
        val db = writableDatabase
        val values = ContentValues().apply { put("body", body.take(MAX_MESSAGE_CHARS)) }
        db.update(
            MESSAGES,
            values,
            "session_id = ? AND sequence = (SELECT MAX(sequence) FROM $MESSAGES WHERE session_id = ? AND is_user = 0 AND author = 'DSH')",
            arrayOf(sessionId, sessionId)
        )
        db.update(
            SESSIONS,
            ContentValues().apply { put("updated_at", System.currentTimeMillis()) },
            "session_id = ?",
            arrayOf(sessionId)
        )
    }

    @Synchronized
    fun messages(sessionId: String): List<StoredMessage> {
        val result = ArrayList<StoredMessage>()
        readableDatabase.query(
            MESSAGES,
            arrayOf("sequence", "author", "body", "is_user"),
            "session_id = ?",
            arrayOf(sessionId),
            null,
            null,
            "sequence ASC",
            MAX_MESSAGES_PER_SESSION.toString()
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result += StoredMessage(
                    cursor.getLong(0),
                    cursor.getString(1),
                    cursor.getString(2),
                    cursor.getInt(3) != 0
                )
            }
        }
        return result
    }

    @Synchronized
    fun recentSessions(workspacePath: String, limit: Int = 30): List<SessionSummary> {
        require(workspacePath.startsWith("/"))
        val result = ArrayList<SessionSummary>()
        readableDatabase.rawQuery(
            "SELECT s.session_id, s.title, s.workspace_path, s.updated_at, COUNT(m.sequence) " +
                "FROM $SESSIONS s LEFT JOIN $MESSAGES m ON m.session_id = s.session_id " +
                "WHERE s.workspace_path = ? GROUP BY s.session_id ORDER BY s.updated_at DESC LIMIT ?",
            arrayOf(workspacePath, limit.coerceIn(1, MAX_SESSIONS).toString())
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result += SessionSummary(
                    cursor.getString(0),
                    cursor.getString(1),
                    cursor.getString(2),
                    cursor.getLong(3),
                    cursor.getInt(4)
                )
            }
        }
        return result
    }

    @Synchronized
    fun renameSession(sessionId: String, title: String) {
        require(sessionId.isNotBlank())
        val normalized = title.trim().take(MAX_TITLE_CHARS)
        require(normalized.isNotBlank()) { "Chat title cannot be empty" }
        writableDatabase.update(
            SESSIONS,
            ContentValues().apply {
                put("title", normalized)
                put("updated_at", System.currentTimeMillis())
            },
            "session_id = ?",
            arrayOf(sessionId)
        )
    }

    @Synchronized
    fun deleteSession(sessionId: String) {
        writableDatabase.delete(MESSAGES, "session_id = ?", arrayOf(sessionId))
        writableDatabase.delete(SESSIONS, "session_id = ?", arrayOf(sessionId))
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE $SESSIONS (" +
                "session_id TEXT PRIMARY KEY NOT NULL, workspace_path TEXT NOT NULL, " +
                "title TEXT NOT NULL, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)"
        )
        db.execSQL("CREATE INDEX chat_sessions_workspace_updated ON $SESSIONS(workspace_path, updated_at DESC)")
        db.execSQL(
            "CREATE TABLE $MESSAGES (" +
                "message_id INTEGER PRIMARY KEY AUTOINCREMENT, session_id TEXT NOT NULL, " +
                "sequence INTEGER NOT NULL, author TEXT NOT NULL, body TEXT NOT NULL, " +
                "is_user INTEGER NOT NULL, created_at INTEGER NOT NULL, " +
                "UNIQUE(session_id, sequence), " +
                "FOREIGN KEY(session_id) REFERENCES $SESSIONS(session_id) ON DELETE CASCADE)"
        )
        db.execSQL("CREATE INDEX chat_messages_session_sequence ON $MESSAGES(session_id, sequence)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // v1 is the first durable chat schema. Future migrations must preserve transcripts.
    }

    companion object {
        private const val DATABASE_NAME = "dsh_chat_history.db"
        private const val DATABASE_VERSION = 1
        private const val SESSIONS = "chat_sessions"
        private const val MESSAGES = "chat_messages"
        private const val DEFAULT_TITLE = "新对话"
        private const val MAX_TITLE_CHARS = 80
        private const val MAX_AUTHOR_CHARS = 32
        private const val MAX_MESSAGE_CHARS = 16_000
        private const val MAX_MESSAGES_PER_SESSION = 300
        private const val MAX_TOTAL_MESSAGES = 2_000
        private const val MAX_SESSIONS = 50
    }
}
