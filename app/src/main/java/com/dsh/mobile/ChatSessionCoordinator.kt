package com.dsh.mobile

import java.io.Closeable

/**
 * Narrow application boundary used by the coordinator. Keeping it independent from the
 * Android-backed manager lets lifecycle/ownership behavior be tested without SQLite.
 */
internal interface ChatSessionOperations {
    fun create(client: AcpGateway, workspacePath: String): ChatSessionManager.Conversation
    fun openLatestOrCreate(client: AcpGateway, workspacePath: String): ChatSessionManager.Conversation
    fun open(client: AcpGateway, target: ChatSessionManager.HistoryItem): ChatSessionManager.Conversation
    fun listen(
        client: AcpGateway,
        sessionId: String,
        listener: (org.json.JSONObject) -> Unit
    ): Closeable
}

/**
 * Coordinates ACP session acquisition with its matching update subscription.
 *
 * The returned ActiveSession is the ownership-transfer object: before it is returned the
 * coordinator owns cleanup on failure; after return the caller owns the subscription and
 * must close it when replaced or destroyed. Session lifetime itself remains with ACP/history.
 */
class ChatSessionCoordinator(
    private val sessions: ChatSessionOperations
) {
    data class ActiveSession(
        val conversation: ChatSessionManager.Conversation,
        val updates: Closeable
    )

    fun connectOrRestore(
        client: AcpGateway,
        workspacePath: String,
        onUpdate: (org.json.JSONObject) -> Unit
    ): ActiveSession = acquire(
        client = client,
        conversation = sessions.openLatestOrCreate(client, workspacePath),
        onUpdate = onUpdate
    )

    fun create(
        client: AcpGateway,
        workspacePath: String,
        onUpdate: (org.json.JSONObject) -> Unit
    ): ActiveSession = acquire(
        client = client,
        conversation = sessions.create(client, workspacePath),
        onUpdate = onUpdate
    )

    fun resume(
        client: AcpGateway,
        target: ChatSessionManager.HistoryItem,
        onUpdate: (org.json.JSONObject) -> Unit
    ): ActiveSession = acquire(
        client = client,
        conversation = sessions.open(client, target),
        onUpdate = onUpdate
    )

    private fun acquire(
        client: AcpGateway,
        conversation: ChatSessionManager.Conversation,
        onUpdate: (org.json.JSONObject) -> Unit
    ): ActiveSession {
        var subscription: Closeable? = null
        return try {
            subscription = sessions.listen(client, conversation.session.id, onUpdate)
            ActiveSession(conversation, subscription)
        } catch (failure: Exception) {
            runCatching { subscription?.close() }
            if (!conversation.resumed) {
                runCatching { client.closeSession(conversation.session.id) }
            }
            throw failure
        }
    }
}
