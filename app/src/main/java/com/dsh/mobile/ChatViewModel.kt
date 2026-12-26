package com.dsh.mobile

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * UI-facing state for the native chat surface.
 *
 * Runtime and persistence objects deliberately stay out of this class. The Activity
 * translates lifecycle/ACP callbacks into state updates and renders the resulting state.
 */
data class ChatMessageUi(val author: String, val body: String, val user: Boolean)

data class ChatUiState(
    val statusText: String = "正在连接 Agent…",
    val activeSessionId: String? = null,
    val workspacePath: String? = null,
    val isSending: Boolean = false,
    val messages: List<ChatMessageUi> = emptyList(),
    val assistantMessageIndex: Int = -1
)

class ChatViewModel : ViewModel() {
    private val mutableUiState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = mutableUiState.asStateFlow()

    fun setStatus(text: String) {
        mutableUiState.value = mutableUiState.value.copy(statusText = text)
    }

    fun setSession(sessionId: String?, workspacePath: String?) {
        mutableUiState.value = mutableUiState.value.copy(
            activeSessionId = sessionId,
            workspacePath = workspacePath
        )
    }

    fun setSending(sending: Boolean) {
        mutableUiState.value = mutableUiState.value.copy(isSending = sending)
    }

    fun appendMessage(message: ChatMessageUi): Int {
        val next = mutableUiState.value.messages + message
        mutableUiState.value = mutableUiState.value.copy(messages = next)
        return next.lastIndex
    }

    fun replaceMessages(messages: List<ChatMessageUi>) {
        mutableUiState.value = mutableUiState.value.copy(messages = messages.toList(), assistantMessageIndex = -1)
    }

    fun updateMessage(index: Int, transform: (ChatMessageUi) -> ChatMessageUi): Boolean {
        val current = mutableUiState.value
        if (index !in current.messages.indices) return false
        val updated = current.messages.toMutableList()
        updated[index] = transform(updated[index])
        mutableUiState.value = current.copy(messages = updated)
        return true
    }

    fun clearMessages() {
        mutableUiState.value = mutableUiState.value.copy(messages = emptyList(), assistantMessageIndex = -1)
    }

    fun setAssistantMessageIndex(index: Int) {
        val messages = mutableUiState.value.messages
        mutableUiState.value = mutableUiState.value.copy(assistantMessageIndex = index.takeIf { it in messages.indices } ?: -1)
    }

    fun resetConversationState() {
        mutableUiState.value = mutableUiState.value.copy(
            activeSessionId = null,
            isSending = false,
            messages = emptyList(),
            assistantMessageIndex = -1
        )
    }
}
