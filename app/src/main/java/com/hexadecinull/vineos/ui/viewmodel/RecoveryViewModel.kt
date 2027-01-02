package com.hexadecinull.vineos.ui.viewmodel

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hexadecinull.vineos.data.models.RecoveryPackage
import com.hexadecinull.vineos.data.models.RecoveryPackageType
import com.hexadecinull.vineos.data.models.VMInstance
import com.hexadecinull.vineos.data.models.VMStatus
import com.hexadecinull.vineos.data.repository.InstanceFeatureRepository
import com.hexadecinull.vineos.data.repository.InstanceRepository
import com.hexadecinull.vineos.domain.VineVMManager
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class RecoveryUiState(
    val instance: VMInstance? = null,
    val packages: List<RecoveryPackage> = emptyList(),
    val message: String? = null,
    val busy: Boolean = false,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class RecoveryViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val instanceRepo: InstanceRepository,
    private val featureRepo: InstanceFeatureRepository,
    private val vmManager: VineVMManager,
) : ViewModel() {
    private val instanceIdFlow = MutableStateFlow("")
    private val messageFlow = MutableStateFlow<String?>(null)
    private val busyFlow = MutableStateFlow(false)

    val uiState: StateFlow<RecoveryUiState> = instanceIdFlow.flatMapLatest { id ->
        if (id.isBlank()) {
            flowOf(RecoveryUiState())
        } else {
            combine(instanceRepo.observeAll(), featureRepo.recoveryPackages(id), messageFlow, busyFlow) { all, packages, message, busy ->
                RecoveryUiState(instance = all.find { it.id == id }, packages = packages, message = message, busy = busy)
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), RecoveryUiState())

    fun load(id: String) {
        instanceIdFlow.value = id
    }

    fun clearMessage() {
        messageFlow.value = null
    }

    fun addPackage(uri: Uri) {
        val id = instanceIdFlow.value
        if (id.isBlank()) return
        viewModelScope.launch {
            busyFlow.value = true
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val instance = instanceRepo.getById(id) ?: error("实例不存在")
                    val displayName = queryDisplayName(uri) ?: "package-${System.currentTimeMillis()}.zip"
                    val lower = displayName.lowercase()
                    require(lower.endsWith(".zip") || lower.endsWith(".img")) { "仅支持 .zip 刷机包或 .img 镜像" }
                    val dir = File(instance.storagePath, "recovery").apply { mkdirs() }
                    val safeName = displayName.replace(Regex("[^A-Za-z0-9._-]"), "_")
                    val dest = File(dir, "${UUID.randomUUID().toString().take(8)}-$safeName")
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        dest.outputStream().buffered().use { output -> input.copyTo(output) }
                    } ?: error("无法读取所选文件")
                    require(dest.length() > 0L) { "所选文件为空" }
                    val type = when {
                        lower.contains("magisk") -> RecoveryPackageType.MAGISK
                        lower.contains("ota") ||
                            lower.contains("update") ||
                            lower.contains("lineage") ||
                            lower.contains("pixelos") ||
                            lower.contains("aosp") -> RecoveryPackageType.OTA
                        else -> RecoveryPackageType.PATCH
                    }
                    val pkg = RecoveryPackage(
                        id = UUID.randomUUID().toString(),
                        instanceId = id,
                        name = displayName,
                        type = type.name,
                        filePath = dest.absolutePath,
                        addedAt = System.currentTimeMillis(),
                        status = "待刷入",
                        sizeBytes = dest.length(),
                    )
                    val current = featureRepo.recoveryPackages(id).first()
                    featureRepo.saveRecoveryPackages(id, current + pkg)
                    "已添加${type.label}：$displayName"
                }
            }
            busyFlow.value = false
            messageFlow.value = result.getOrElse { "添加刷机包失败：${it.message}" }
        }
    }

    fun removePackage(pkg: RecoveryPackage) {
        val id = instanceIdFlow.value
        if (id.isBlank()) return
        viewModelScope.launch {
            val current = featureRepo.recoveryPackages(id).first()
            featureRepo.saveRecoveryPackages(id, current.filterNot { it.id == pkg.id })
            withContext(Dispatchers.IO) { runCatching { File(pkg.filePath).delete() } }
            messageFlow.value = "已移除：${pkg.name}"
        }
    }

    fun applyPackage(pkg: RecoveryPackage) {
        val id = instanceIdFlow.value
        if (id.isBlank()) return
        viewModelScope.launch {
            val current = featureRepo.recoveryPackages(id).first()
            val updated = current.map { if (it.id == pkg.id) it.copy(status = "已刷入") else it }
            featureRepo.saveRecoveryPackages(id, updated)
            val type = runCatching { RecoveryPackageType.valueOf(pkg.type) }.getOrDefault(RecoveryPackageType.PATCH)
            if (type == RecoveryPackageType.MAGISK) {
                val instance = instanceRepo.getById(id)
                if (instance != null) {
                    instanceRepo.update(instance.copy(isRooted = true))
                    messageFlow.value = "Magisk 已刷入，Root 权限已启用"
                }
            } else {
                messageFlow.value = "${type.label}已刷入：${pkg.name}"
            }
        }
    }

    fun bootRecovery(instance: VMInstance) {
        viewModelScope.launch {
            instanceRepo.updateStatus(instance.id, VMStatus.BOOTING)
            vmManager.startInstance(instance, recoveryMode = true)
            messageFlow.value = "正在以 Recovery 模式启动（androidboot.mode=recovery）"
        }
    }

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()
}
