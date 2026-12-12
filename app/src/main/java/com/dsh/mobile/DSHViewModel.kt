package com.dsh.mobile

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class DSHViewModel(application: Application) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow<RuntimeManager.State>(RuntimeManager.State.STOPPED)
    val uiState: StateFlow<RuntimeManager.State> = _uiState

    init {
        // 观察 RuntimeManager 的状态并同步到 UI
        viewModelScope.launch {
            RuntimeManager.state.collect {
                _uiState.value = it
            }
        }
    }

    fun startEngine() {
        RuntimeManager.start(getApplication())
    }

    fun stopEngine() {
        RuntimeManager.stop()
    }

    fun restartEngine() {
        stopEngine()
        startEngine()
    }
}
