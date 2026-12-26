package com.dsh.mobile

import android.content.Context
import java.io.Closeable

/**
 * Owns chat-session lifecycle and local history operations.
 *
 * The Activity remains responsible for rendering and user interaction; this class owns
 * ACP create/resume operations and the durable transcript boundary.
 */
class ChatSessionManager(context: Context) : Closeable, ChatSessionOperations {
    data class HistoryItem(
        val sessionId: String,
        val title: String,
        val workspacePath: String,
        val updatedAt: Long,
        val messageCount: Int
    )

    data class Message(
        val sequence: Long,
        val author: String,
        val body: String,
        val user: Boolean
    )

    data class Conversation(
        val session: AcpStdioClient.Session,
        val workspacePath: String,
        val modelSettings: List<ModelSetting>,
        val messages: List<Message>,
        val resumed: Boolean
    )

    private val store = ChatSessionStore(context.applicationContext)

    override fun create(client: AcpGateway, workspacePath: String): Conversation {
        requireWorkspace(workspacePath)
        val session = client.createSession(workspacePath)
        return try {
            store.saveSession(session.id, workspacePath)
            Conversation(
                session = session,
                workspacePath = workspacePath,
                modelSettings = AcpModelAdapter(client).readSettings(session.configOptions),
                messages = emptyList(),
                resumed = false
            )
        } catch (failure: Exception) {
            runCatching { store.deleteSession(session.id) }
            runCatching { client.closeSession(session.id) }
            throw failure
        }
    }

    override fun openLatestOrCreate(client: AcpGateway, workspacePath: String): Conversation {
        requireWorkspace(workspacePath)
        val latest = store.recentSessions(workspacePath, 1).firstOrNull()
        if (latest != null) {
            val target = HistoryItem(
                sessionId = latest.sessionId,
                title = latest.title,
                workspacePath = latest.workspacePath,
                updatedAt = latest.updatedAt,
                messageCount = latest.messageCount
            )
            val resumed = runCatching { open(client, target) }.getOrNull()
            if (resumed != null) return resumed
        }
        return create(client, workspacePath)
    }

    override fun open(client: AcpGateway, target: HistoryItem): Conversation {
        requireWorkspace(target.workspacePath)
        val session = client.resumeSession(target.sessionId, target.workspacePath)
        return Conversation(
            session = session,
            workspacePath = target.workspacePath,
            modelSettings = AcpModelAdapter(client).readSettings(session.configOptions),
            messages = store.messages(target.sessionId).map {
                Message(it.sequence, it.author, it.body, it.user)
            },
            resumed = true
        )
    }

    fun history(workspacePath: String, limit: Int = 30): List<HistoryItem> {
        requireWorkspace(workspacePath)
        return store.recentSessions(workspacePath, limit).map {
            HistoryItem(it.sessionId, it.title, it.workspacePath, it.updatedAt, it.messageCount)
        }
    }

    fun rename(sessionId: String, title: String) {
        require(sessionId.isNotBlank())
        store.renameSession(sessionId, title)
    }

    fun delete(sessionId: String) {
        require(sessionId.isNotBlank())
        store.deleteSession(sessionId)
    }

    fun saveMessage(sessionId: String, author: String, body: String, isUser: Boolean) {
        store.appendMessage(sessionId, author, body, isUser)
    }

    fun updateLatestAssistantMessage(sessionId: String, body: String) {
        store.updateLatestAssistantMessage(sessionId, body)
    }

    override fun listen(
        client: AcpGateway,
        sessionId: String,
        listener: (org.json.JSONObject) -> Unit
    ): Closeable {
        require(sessionId.isNotBlank())
        return client.addSessionUpdateListener { params ->
            if (params.optString("sessionId") == sessionId) listener(params)
        }
    }

    override fun close() {
        store.close()
    }

    private fun requireWorkspace(path: String) {
        require(path.startsWith("/") && path.length <= MAX_WORKSPACE_PATH_CHARS) {
            "Chat workspace must be an absolute bounded path"
        }
    }

    companion object {
        private const val MAX_WORKSPACE_PATH_CHARS = 4096
    }
}
