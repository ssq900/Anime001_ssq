package com.hexadecinull.vineos.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hexadecinull.vineos.data.models.SystemComponent
import com.hexadecinull.vineos.data.models.VMInstance
import com.hexadecinull.vineos.data.repository.InstanceRepository
import com.hexadecinull.vineos.domain.VineVMManager
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SystemTrimUiState(
    val instance: VMInstance? = null,
    val components: List<SystemComponent> = emptyList(),
    val loading: Boolean = false,
    val message: String? = null,
)

@HiltViewModel
class SystemTrimViewModel @Inject constructor(
    private val instanceRepo: InstanceRepository,
    private val vmManager: VineVMManager,
) : ViewModel() {
    private val instanceIdFlow = MutableStateFlow("")
    private val componentsFlow = MutableStateFlow<List<SystemComponent>>(emptyList())
    private val loadingFlow = MutableStateFlow(false)
    private val messageFlow = MutableStateFlow<String?>(null)

    val uiState: StateFlow<SystemTrimUiState> = combine(
        instanceIdFlow,
        instanceRepo.observeAll(),
        componentsFlow,
        loadingFlow,
        messageFlow,
    ) { id, all, components, loading, message ->
        SystemTrimUiState(
            instance = all.find { it.id == id },
            components = components,
            loading = loading,
            message = message,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), SystemTrimUiState())

    fun load(id: String) {
        instanceIdFlow.value = id
    }

    fun clearMessage() {
        messageFlow.value = null
    }

    fun scan() {
        val id = instanceIdFlow.value
        if (id.isBlank()) return
        viewModelScope.launch {
            loadingFlow.value = true
            val result = vmManager.scanSystemComponents(id)
            loadingFlow.value = false
            result.onSuccess { list ->
                componentsFlow.value = list
                messageFlow.value = if (list.isEmpty()) {
                    "未找到 APK/APEX 组件（请确认实例已启动并完成挂载）"
                } else {
                    "扫描到 ${list.size} 个系统组件"
                }
            }.onFailure { messageFlow.value = "扫描失败：${it.message}" }
        }
    }

    fun toggle(component: SystemComponent) {
        val id = instanceIdFlow.value
        if (id.isBlank()) return
        viewModelScope.launch {
            val target = !component.enabled
            val result = vmManager.setSystemComponentEnabled(id, component.relativePath, target)
            result.onSuccess { ok ->
                if (ok) {
                    componentsFlow.value = componentsFlow.value.map {
                        if (it.relativePath == component.relativePath) it.copy(enabled = target) else it
                    }
                    messageFlow.value = if (target) {
                        "已启用：${component.relativePath}"
                    } else {
                        "已禁用：${component.relativePath}（重启后生效）"
                    }
                } else {
                    messageFlow.value = "操作失败：无法重命名组件"
                }
            }.onFailure { messageFlow.value = "操作失败：${it.message}" }
        }
    }
}
