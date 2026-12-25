package com.dsh.mobile

import java.io.Closeable

/**
 * Coordinates ACP session acquisition with its matching update subscription.
 *
 * Call these methods from the chat worker thread. UI state and lifecycle decisions remain
 * with the Activity/ViewModel; durable history remains owned by ChatSessionManager.
 */
class ChatSessionCoordinator(
    private val sessions: ChatSessionManager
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
        return try {
            ActiveSession(
                conversation = conversation,
                updates = sessions.listen(client, conversation.session.id, onUpdate)
            )
        } catch (failure: Exception) {
            if (!conversation.resumed) {
                runCatching { client.closeSession(conversation.session.id) }
            }
            throw failure
        }
    }
}
