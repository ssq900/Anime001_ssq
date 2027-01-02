package com.hexadecinull.vineos.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hexadecinull.vineos.data.models.VMInstance
import com.hexadecinull.vineos.data.models.VMStatus
import com.hexadecinull.vineos.data.models.VmSnapshot
import com.hexadecinull.vineos.data.repository.InstanceRepository
import com.hexadecinull.vineos.data.repository.SnapshotRepository
import com.hexadecinull.vineos.domain.VineVMManager
import dagger.hilt.android.lifecycle.HiltViewModel
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SnapshotUiState(
    val instance: VMInstance? = null,
    val snapshots: List<VmSnapshot> = emptyList(),
    val message: String? = null,
    val busy: Boolean = false,
)

@HiltViewModel
class SnapshotViewModel @Inject constructor(
    private val instanceRepo: InstanceRepository,
    private val snapshotRepo: SnapshotRepository,
    private val vmManager: VineVMManager,
) : ViewModel() {
    private val instanceIdFlow = MutableStateFlow("")
    private val snapshotsFlow = MutableStateFlow<List<VmSnapshot>>(emptyList())
    private val messageFlow = MutableStateFlow<String?>(null)
    private val busyFlow = MutableStateFlow(false)

    val uiState: StateFlow<SnapshotUiState> = combine(
        instanceIdFlow,
        instanceRepo.observeAll(),
        snapshotsFlow,
        messageFlow,
        busyFlow,
    ) { id, all, snaps, message, busy ->
        SnapshotUiState(instance = all.find { it.id == id }, snapshots = snaps, message = message, busy = busy)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), SnapshotUiState())

    fun load(id: String) {
        instanceIdFlow.value = id
        viewModelScope.launch { refresh(id) }
    }

    fun clearMessage() {
        messageFlow.value = null
    }

    private suspend fun refresh(id: String) {
        snapshotsFlow.value = snapshotRepo.list(id)
    }

    fun createSnapshot(name: String) {
        val id = instanceIdFlow.value
        if (id.isBlank()) return
        viewModelScope.launch {
            busyFlow.value = true
            val instance = instanceRepo.getById(id)
            if (instance == null) {
                busyFlow.value = false
                messageFlow.value = "实例不存在"
                return@launch
            }
            val label = name.trim().ifBlank {
                "快照 ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, Locale.SIMPLIFIED_CHINESE).format(Date())}"
            }
            val result = runCatching { snapshotRepo.create(instance, label) }
            refresh(id)
            busyFlow.value = false
            messageFlow.value = result.fold({ "已创建快照：${it.name}" }, { "创建快照失败：${it.message}" })
        }
    }

    fun restoreSnapshot(snapshot: VmSnapshot) {
        val id = instanceIdFlow.value
        if (id.isBlank()) return
        viewModelScope.launch {
            val instance = instanceRepo.getById(id) ?: return@launch
            if (instance.status != VMStatus.STOPPED && instance.status != VMStatus.ERROR) {
                messageFlow.value = "请先停止实例后再恢复快照"
                return@launch
            }
            busyFlow.value = true
            val result = snapshotRepo.restore(snapshot)
            busyFlow.value = false
            messageFlow.value = result.fold({ "已恢复快照：${snapshot.name}" }, { "恢复失败：${it.message}" })
        }
    }

    fun deleteSnapshot(snapshot: VmSnapshot) {
        val id = instanceIdFlow.value
        if (id.isBlank()) return
        viewModelScope.launch {
            snapshotRepo.delete(snapshot)
            refresh(id)
            messageFlow.value = "已删除快照：${snapshot.name}"
        }
    }

    fun pause(instance: VMInstance) {
        vmManager.pauseInstance(instance.id)
    }

    fun resume(instance: VMInstance) {
        vmManager.resumeInstance(instance.id)
    }

    // 异常状态一键回滚：先终止异常实例，再恢复最近一次快照
    fun rollbackLatest() {
        val id = instanceIdFlow.value
        if (id.isBlank()) return
        viewModelScope.launch {
            val latest = snapshotRepo.list(id).firstOrNull()
            if (latest == null) {
                messageFlow.value = "暂无可回滚的快照"
                return@launch
            }
            busyFlow.value = true
            val instance = instanceRepo.getById(id)
            if (instance != null && instance.status != VMStatus.STOPPED && instance.status != VMStatus.ERROR) {
                vmManager.killInstance(id)
                delay(ROLLBACK_SETTLE_MS)
            }
            val result = snapshotRepo.restore(latest)
            refresh(id)
            busyFlow.value = false
            messageFlow.value = result.fold({ "已一键回滚到快照：${latest.name}" }, { "回滚失败：${it.message}" })
        }
    }

    companion object {
        private const val ROLLBACK_SETTLE_MS = 600L
    }
}
