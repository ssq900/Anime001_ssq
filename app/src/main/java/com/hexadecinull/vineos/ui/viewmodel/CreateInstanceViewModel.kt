package com.hexadecinull.vineos.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hexadecinull.vineos.data.models.ROMImage
import com.hexadecinull.vineos.data.models.VMInstance
import com.hexadecinull.vineos.data.models.VMStatus
import com.hexadecinull.vineos.data.repository.AppPreferences
import com.hexadecinull.vineos.data.repository.InstanceRepository
import com.hexadecinull.vineos.data.repository.ROMRepository
import com.hexadecinull.vineos.native.VineRuntime
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import java.util.UUID
import java.util.zip.ZipFile
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed class CreateInstanceState {
    data object Idle : CreateInstanceState()

    data object Creating : CreateInstanceState()

    data class Success(val instanceId: String) : CreateInstanceState()

    data class Error(val message: String) : CreateInstanceState()
}

@HiltViewModel
class CreateInstanceViewModel @Inject constructor(
    private val instanceRepo: InstanceRepository,
    private val romRepo: ROMRepository,
    private val prefs: AppPreferences,
) : ViewModel() {
    private val stateFlow = MutableStateFlow<CreateInstanceState>(CreateInstanceState.Idle)
    val state: StateFlow<CreateInstanceState> = stateFlow.asStateFlow()

    private val romFlow = MutableStateFlow<ROMImage?>(null)
    val rom: StateFlow<ROMImage?> = romFlow.asStateFlow()

    val instanceName = MutableStateFlow("")
    val selectedRamMb = MutableStateFlow(AppPreferences.DEFAULT_RAM_MB)
    val selectedStorageMb = MutableStateFlow(AppPreferences.DEFAULT_STORAGE_MB)
    val selectedCpuCores = MutableStateFlow(AppPreferences.DEFAULT_CPU_CORES)
    val selectedEmoji = MutableStateFlow("\uD83D\uDFE2")
    val selectedRoot = MutableStateFlow(false)

    val allowRootInstances: StateFlow<Boolean> = prefs.allowRootInstances
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val isFormValid: StateFlow<Boolean> = instanceName
        .map { it.isNotBlank() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    init {
        viewModelScope.launch {
            selectedRamMb.value = prefs.defaultRamMb.first()
            selectedStorageMb.value = prefs.defaultStorageMb.first()
            selectedCpuCores.value = prefs.defaultCpuCores.first()
        }
    }

    fun loadRom(romId: String) {
        romFlow.value = romRepo.getRom(romId)
        if (instanceName.value.isBlank()) {
            instanceName.value = romFlow.value?.displayName.orEmpty()
        }
    }

    fun createInstance() {
        val selectedRom = romFlow.value ?: return
        if (stateFlow.value is CreateInstanceState.Creating) return
        stateFlow.value = CreateInstanceState.Creating

        viewModelScope.launch {
            val name = instanceName.value.trim()
            val ram = selectedRamMb.value
            val storage = selectedStorageMb.value
            val cpuCores = selectedCpuCores.value
            val isRooted = allowRootInstances.value && selectedRoot.value

            val instanceId = UUID.randomUUID().toString()
            val instancePath = VineRuntime.createInstance(
                instanceId = instanceId,
                romImagePath = selectedRom.localPath ?: "",
                storageMb = storage,
            )

            if (instancePath == null) {
                stateFlow.value = CreateInstanceState.Error(
                    "创建实例存储失败，请检查设备可用空间。",
                )
                return@launch
            }

            withContext(Dispatchers.IO) {
                prepareRootfs(selectedRom, instancePath)
            }

            val instance = VMInstance(
                id = instanceId,
                name = name,
                romId = selectedRom.id,
                romVersion = selectedRom.androidVersion,
                storagePath = instancePath,
                status = VMStatus.STOPPED,
                ramMb = ram,
                cpuCores = cpuCores,
                storageMb = storage,
                androidVersionDisplay = selectedRom.displayName,
                isRooted = isRooted,
                iconEmoji = selectedEmoji.value,
            )
            instanceRepo.save(instance)
            stateFlow.value = CreateInstanceState.Success(instanceId)
        }
    }

    fun resetState() {
        stateFlow.value = CreateInstanceState.Idle
    }

    // 将本地导入的 system.img / ROM.zip / .vrom 中的镜像准备为容器需要的 rootfs.img
    private fun prepareRootfs(rom: ROMImage, instancePath: String) {
        val rootfs = File(instancePath, "rootfs.img")
        if (rootfs.isFile && rootfs.length() > 0L) return
        val source = rom.localPath?.let { File(it) } ?: return
        if (!source.isFile) return
        when (source.extension.lowercase()) {
            "img" -> runCatching { source.copyTo(rootfs, overwrite = true) }
            "vrom", "zip" -> runCatching {
                ZipFile(source).use { zip ->
                    val entry = zip.getEntry("rootfs.img")
                        ?: zip.getEntry("system.img")
                        ?: zip.entries().asSequence().firstOrNull {
                            it.name.endsWith("/rootfs.img") || it.name.endsWith("/system.img")
                        }
                    if (entry != null) {
                        zip.getInputStream(entry).use { input ->
                            rootfs.outputStream().buffered().use { output -> input.copyTo(output) }
                        }
                    }
                }
            }
        }
    }
}
