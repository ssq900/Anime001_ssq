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
data class ChatUiState(
    val statusText: String = "正在连接 Agent…",
    val activeSessionId: String? = null,
    val workspacePath: String? = null,
    val isSending: Boolean = false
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

    fun resetConversationState() {
        mutableUiState.value = mutableUiState.value.copy(
            activeSessionId = null,
            isSending = false
        )
    }
}
