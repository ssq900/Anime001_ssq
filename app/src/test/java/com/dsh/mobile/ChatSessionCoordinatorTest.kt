package com.dsh.mobile

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.Closeable

class ChatSessionCoordinatorTest {

    @Test
    fun successfulAcquisitionTransfersSubscriptionOwnershipToCaller() {
        val conversation = conversation(resumed = false)
        val sessions = FakeSessions(conversation)
        val gateway = FakeGateway()
        val coordinator = ChatSessionCoordinator(sessions)

        val active = coordinator.create(gateway, "/workspace") {}

        assertSame(conversation, active.conversation)
        assertEquals(0, sessions.closeCount)
        assertEquals(0, gateway.closeSessionCount)
        assertEquals(0, sessions.subscriptionCloseCount)

        active.updates.close()
        assertEquals(1, sessions.subscriptionCloseCount)
        assertEquals(0, gateway.closeSessionCount)
    }

    @Test
    fun listenerRegistrationFailureClosesNewlyCreatedSession() {
        val sessions = FakeSessions(conversation(resumed = false)).apply {
            listenFailure = IllegalStateException("listener registration failed")
        }
        val gateway = FakeGateway()
        val coordinator = ChatSessionCoordinator(sessions)

        assertThrows(IllegalStateException::class.java) {
            coordinator.create(gateway, "/workspace") {}
        }

        assertEquals(1, gateway.closeSessionCount)
        assertEquals("session-1", gateway.closedSessionId)
        assertEquals(0, sessions.subscriptionCloseCount)
    }

    @Test
    fun listenerRegistrationFailureDoesNotClosePersistedResumedSession() {
        val sessions = FakeSessions(conversation(resumed = true)).apply {
            listenFailure = IllegalStateException("listener registration failed")
        }
        val gateway = FakeGateway()
        val coordinator = ChatSessionCoordinator(sessions)
        val target = ChatSessionManager.HistoryItem(
            sessionId = "session-1",
            title = "Existing",
            workspacePath = "/workspace",
            updatedAt = 1L,
            messageCount = 3
        )

        assertThrows(IllegalStateException::class.java) {
            coordinator.resume(gateway, target) {}
        }

        assertEquals(0, gateway.closeSessionCount)
    }

    @Test
    fun returnedSubscriptionRemainsCallerOwnedUntilCallerClosesIt() {
        // The coordinator's ownership contract is intentionally narrow: subscription
        // registration is the final fallible acquisition step before returning the owner.
        val sessions = FakeSessions(conversation(resumed = false))
        val gateway = FakeGateway()
        val active = ChatSessionCoordinator(sessions).connectOrRestore(gateway, "/workspace") {}

        assertEquals(0, sessions.subscriptionCloseCount)
        active.updates.close()
        assertEquals(1, sessions.subscriptionCloseCount)
    }

    private fun conversation(resumed: Boolean) = ChatSessionManager.Conversation(
        session = AcpStdioClient.Session("session-1", JSONArray()),
        workspacePath = "/workspace",
        modelSettings = emptyList(),
        messages = emptyList(),
        resumed = resumed
    )

    private class FakeSessions(
        private val result: ChatSessionManager.Conversation
    ) : ChatSessionOperations {
        var listenFailure: Exception? = null
        var subscriptionCloseCount = 0
        var closeCount = 0

        override fun create(client: AcpGateway, workspacePath: String) = result
        override fun openLatestOrCreate(client: AcpGateway, workspacePath: String) = result
        override fun open(client: AcpGateway, target: ChatSessionManager.HistoryItem) = result

        override fun listen(
            client: AcpGateway,
            sessionId: String,
            listener: (JSONObject) -> Unit
        ): Closeable {
            listenFailure?.let { throw it }
            return Closeable { subscriptionCloseCount++ }
        }
    }

    private class FakeGateway : AcpGateway {
        var closeSessionCount = 0
        var closedSessionId: String? = null

        override fun createSession(absoluteWorkspace: String, timeout: Long) =
            AcpStdioClient.Session("session-1", JSONArray())
        override fun resumeSession(sessionId: String, absoluteWorkspace: String, timeout: Long) =
            AcpStdioClient.Session(sessionId, JSONArray())
        override fun prompt(sessionId: String, text: String, timeout: Long) = JSONObject()
        override fun cancel(sessionId: String) = Unit
        override fun setConfigOption(sessionId: String, configId: String, value: String) = JSONObject()
        override fun closeSession(sessionId: String): JSONObject {
            closeSessionCount++
            closedSessionId = sessionId
            return JSONObject()
        }
        override fun addSessionUpdateListener(listener: (JSONObject) -> Unit): Closeable =
            Closeable { }
    }
}
