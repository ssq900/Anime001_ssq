package com.dsh.mobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatViewModelTest {
    @Test
    fun startsWithEmptyConversationAndDefaultStatus() {
        val viewModel = ChatViewModel()

        assertEquals("正在连接 Agent…", viewModel.uiState.value.statusText)
        assertTrue(viewModel.uiState.value.messages.isEmpty())
        assertEquals(-1, viewModel.uiState.value.assistantMessageIndex)
        assertFalse(viewModel.uiState.value.isSending)
    }

    @Test
    fun appendsAndUpdatesMessagesWithoutMutatingPreviousState() {
        val viewModel = ChatViewModel()
        val first = ChatMessageUi("你", "你好", true)
        val index = viewModel.appendMessage(first)
        val previous = viewModel.uiState.value

        assertEquals(0, index)
        assertTrue(viewModel.updateMessage(index) { it.copy(body = "你好，DSH") })
        assertEquals("你好", previous.messages.single().body)
        assertEquals("你好，DSH", viewModel.uiState.value.messages.single().body)
    }

    @Test
    fun replacesAndClearsMessagesAndValidatesAssistantIndex() {
        val viewModel = ChatViewModel()
        viewModel.replaceMessages(listOf(
            ChatMessageUi("你", "问题", true),
            ChatMessageUi("DSH", "回答", false)
        ))

        viewModel.setAssistantMessageIndex(1)
        assertEquals(1, viewModel.uiState.value.assistantMessageIndex)
        viewModel.setAssistantMessageIndex(8)
        assertEquals(-1, viewModel.uiState.value.assistantMessageIndex)
        assertFalse(viewModel.updateMessage(-1) { it.copy(body = "invalid") })

        viewModel.clearMessages()
        assertTrue(viewModel.uiState.value.messages.isEmpty())
        assertEquals(-1, viewModel.uiState.value.assistantMessageIndex)
    }

    @Test
    fun resetConversationStateClearsSessionSendingAndTranscript() {
        val viewModel = ChatViewModel()
        viewModel.setSession("session-1", "/workspace")
        viewModel.setSending(true)
        viewModel.appendMessage(ChatMessageUi("DSH", "进行中", false))
        viewModel.setAssistantMessageIndex(0)

        viewModel.resetConversationState()

        assertEquals(null, viewModel.uiState.value.activeSessionId)
        assertFalse(viewModel.uiState.value.isSending)
        assertTrue(viewModel.uiState.value.messages.isEmpty())
        assertEquals(-1, viewModel.uiState.value.assistantMessageIndex)
        assertEquals("/workspace", viewModel.uiState.value.workspacePath)
    }
    @Test
    fun sessionIdentityAndWorkspaceAreUpdatedAsOneStateSnapshot() {
        val viewModel = ChatViewModel()
        viewModel.setSession("session-1", "/workspace-a")

        val connected = viewModel.uiState.value
        assertEquals("session-1", connected.activeSessionId)
        assertEquals("/workspace-a", connected.workspacePath)

        viewModel.setSession("session-2", "/workspace-b")
        val switched = viewModel.uiState.value
        assertEquals("session-2", switched.activeSessionId)
        assertEquals("/workspace-b", switched.workspacePath)

        viewModel.setSession(null, "/workspace-b")
        val disconnected = viewModel.uiState.value
        assertEquals(null, disconnected.activeSessionId)
        assertEquals("/workspace-b", disconnected.workspacePath)
    }

}
