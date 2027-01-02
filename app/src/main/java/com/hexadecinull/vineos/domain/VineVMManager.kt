package com.hexadecinull.vineos.domain

import android.content.Context
import android.content.Intent
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.content.ContextCompat
import com.hexadecinull.vineos.data.models.AbiCompat
import com.hexadecinull.vineos.data.models.ROMImage
import com.hexadecinull.vineos.data.models.VMInstance
import com.hexadecinull.vineos.data.models.VMStatus
import com.hexadecinull.vineos.native.VineRuntime
import com.hexadecinull.vineos.service.VineService
import com.hexadecinull.vineos.shizuku.ShizukuManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

@Singleton
class VineVMManager @Inject constructor(@ApplicationContext private val context: Context, private val shizukuManager: ShizukuManager) {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private enum class RuntimeBackend { LOCAL, SHIZUKU }

    private data class RunningInstance(val handle: Long, val backend: RuntimeBackend, var displayHandle: Long = 0L)

    private val running = ConcurrentHashMap<String, RunningInstance>()
    private val statusFlows = ConcurrentHashMap<String, MutableStateFlow<VMStatus>>()
    private val errorMessages = ConcurrentHashMap<String, String>()

    val hostAbis: List<String> = AbiCompat.currentHostAbis()
    val hostSupports32bit: Boolean by lazy { VineRuntime.hostSupportsAArch32() }

    init {
        VineRuntime.initialize(
            context.filesDir.absolutePath,
            context.applicationInfo.nativeLibraryDir,
        )
        scope.launch {
            shizukuManager.serviceLost.collect {
                failShizukuInstances("Shizuku service disconnected")
            }
        }
    }

    fun isRomCompatible(rom: ROMImage): Boolean = AbiCompat.romRunMode(rom, hostAbis) != AbiCompat.RunMode.UNAVAILABLE

    fun statusFlow(instanceId: String): StateFlow<VMStatus> =
        statusFlows.getOrPut(instanceId) { MutableStateFlow(VMStatus.STOPPED) }.asStateFlow()

    fun getHandle(instanceId: String): Long? {
        val instance = running[instanceId] ?: return null
        return if (instance.backend == RuntimeBackend.SHIZUKU) instance.displayHandle.takeIf { it != 0L } else instance.handle
    }

    fun errorFor(instanceId: String): String? = errorMessages[instanceId]

    fun startInstance(instance: VMInstance) {
        scope.launch {
            val flow = statusFlows.getOrPut(instance.id) { MutableStateFlow(VMStatus.STOPPED) }
            flow.value = VMStatus.BOOTING
            errorMessages.remove(instance.id)

            ContextCompat.startForegroundService(
                context,
                Intent(context, VineService::class.java).apply { action = VineService.ACTION_START },
            )

            shizukuManager.refresh()
            val useShizuku = shizukuManager.isRuntimeAvailable()
            val backend = if (useShizuku) RuntimeBackend.SHIZUKU else RuntimeBackend.LOCAL
            val handle = if (useShizuku) {
                startViaShizuku(instance)
            } else {
                Log.w(TAG, "Shizuku runtime unavailable, starting ${instance.id} with local app-UID runtime")
                startLocal(instance)
            }

            if (handle == 0L) {
                flow.value = VMStatus.ERROR
                stopServiceIfIdle()
                return@launch
            }

            running[instance.id] = RunningInstance(handle = handle, backend = backend)
            flow.value = VMStatus.RUNNING
            monitorInstance(instance.id, handle, flow, backend)
        }
    }

    private fun startLocal(instance: VMInstance): Long {
        val handle = VineRuntime.startInstance(
            instanceId = instance.id,
            instancePath = instance.storagePath,
            ramMb = instance.ramMb,
            cpuCores = instance.cpuCores,
        )
        if (handle == 0L) {
            errorMessages[instance.id] = "Local container start failed (app UID has no mount/namespace privilege)"
        }
        return handle
    }

    private suspend fun startViaShizuku(instance: VMInstance): Long {
        val rootfs = File(instance.storagePath, "rootfs.img")
        if (!rootfs.isFile) {
            errorMessages[instance.id] = "rootfs.img not found at ${rootfs.absolutePath}"
            return 0L
        }
        val rootfsPfd = openReadWrite(rootfs)
        if (rootfsPfd == null) {
            errorMessages[instance.id] = "Cannot open rootfs.img: ${rootfs.absolutePath}"
            return 0L
        }

        val needsQemu = !hostSupports32bit
        val qemuPfd = if (needsQemu) {
            val qemu = File(context.applicationInfo.nativeLibraryDir, "libqemu_arm.so")
            if (qemu.isFile) runCatching { ParcelFileDescriptor.open(qemu, ParcelFileDescriptor.MODE_READ_ONLY) }.getOrNull() else null
        } else {
            null
        }

        val result = try {
            shizukuManager.withRuntimeService { service ->
                service.startInstance(instance.id, rootfsPfd, instance.ramMb, instance.cpuCores, needsQemu, qemuPfd)
            }
        } finally {
            runCatching { rootfsPfd.close() }
            runCatching { qemuPfd?.close() }
        }

        return result.getOrElse {
            errorMessages[instance.id] = it.message ?: "Shizuku container start failed"
            Log.e(TAG, "Shizuku startInstance(${instance.id}) failed", it)
            0L
        }
    }

    private fun openReadWrite(file: File): ParcelFileDescriptor? = runCatching {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE)
    }.recoverCatching {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }.getOrNull()

    fun stopInstance(instance: VMInstance) {
        scope.launch {
            val current = running[instance.id] ?: return@launch
            if (current.backend == RuntimeBackend.SHIZUKU) {
                shizukuManager.withRuntimeService { it.stopInstance(current.handle) }
                    .onFailure { Log.w(TAG, "stopInstance(${instance.id}) remote stop failed", it) }
            } else {
                VineRuntime.stopInstance(current.handle)
            }
            releaseInstance(instance.id, current)
            statusFlows[instance.id]?.value = VMStatus.STOPPED
            stopServiceIfIdle()
        }
    }

    fun killInstance(instanceId: String) {
        scope.launch {
            val current = running[instanceId] ?: return@launch
            if (current.backend == RuntimeBackend.SHIZUKU) {
                shizukuManager.withRuntimeService { it.killInstance(current.handle) }
                    .onFailure { Log.w(TAG, "killInstance($instanceId) remote kill failed", it) }
            } else {
                VineRuntime.killInstance(current.handle)
            }
            releaseInstance(instanceId, current)
            statusFlows[instanceId]?.value = VMStatus.STOPPED
            stopServiceIfIdle()
        }
    }

    private fun releaseInstance(instanceId: String, current: RunningInstance) {
        running.remove(instanceId, current)
        if (current.displayHandle != 0L) {
            VineRuntime.releaseExternalInstance(current.displayHandle)
        }
        if (running.values.none { it.backend == RuntimeBackend.SHIZUKU }) {
            shizukuManager.releaseRuntimeService()
        }
    }

    // Resolves a native display handle for the SurfaceView; for Shizuku-backed containers this lazily requests the guest fb/uinput FDs over Binder
    suspend fun prepareDisplayHandle(instanceId: String): Long? {
        val current = running[instanceId] ?: return null
        if (current.backend == RuntimeBackend.LOCAL) {
            return if (VineRuntime.getFramebufferFd(current.handle) >= 0) current.handle else null
        }
        if (current.displayHandle != 0L) {
            return if (VineRuntime.getFramebufferFd(current.displayHandle) >= 0) current.displayHandle else null
        }

        val result = shizukuManager.withRuntimeService { service ->
            val fbPfd = service.openFramebuffer(current.handle) ?: return@withRuntimeService 0L
            val uinputPfd = runCatching { service.openUinput(current.handle) }.getOrNull()
            try {
                VineRuntime.registerExternalInstance(instanceId, fbPfd.fd, uinputPfd?.fd ?: -1)
            } finally {
                runCatching { fbPfd.close() }
                runCatching { uinputPfd?.close() }
            }
        }
        val localHandle = result.getOrNull()
        if (localHandle == null || localHandle == 0L) {
            Log.w(TAG, "prepareDisplayHandle($instanceId) failed: ${result.exceptionOrNull()?.message}")
            return null
        }
        if (VineRuntime.getFramebufferFd(localHandle) < 0) {
            if (localHandle != 0L) VineRuntime.releaseExternalInstance(localHandle)
            return null
        }
        current.displayHandle = localHandle
        return localHandle
    }

    fun sendTouch(instanceId: String, action: Int, x: Float, y: Float) {
        val handle = displayHandle(instanceId) ?: return
        VineRuntime.sendTouchEvent(handle, action, x, y)
    }

    fun sendKey(instanceId: String, keycode: Int, down: Boolean) {
        val handle = displayHandle(instanceId) ?: return
        VineRuntime.sendKeyEvent(handle, keycode, down)
    }

    private fun displayHandle(instanceId: String): Long? {
        val current = running[instanceId] ?: return null
        return if (current.backend == RuntimeBackend.SHIZUKU) current.displayHandle.takeIf { it != 0L } else current.handle
    }

    fun getDiagnostics(instanceId: String): String {
        val current = running[instanceId] ?: return errorMessages[instanceId]?.let { "Last error: $it" } ?: "Instance not running"
        val backend = if (current.backend == RuntimeBackend.SHIZUKU) "shizuku-shell" else "local-app-uid"
        val header = "=== VineOS Runtime ===\nBackend : $backend\n"
        val error = errorMessages[instanceId]?.let { "Last error: $it\n" } ?: ""
        val remote = if (current.backend == RuntimeBackend.SHIZUKU) {
            runBlocking {
                withTimeoutOrNull(DIAGNOSTICS_TIMEOUT_MS) {
                    shizukuManager.withRuntimeService { it.getInstanceDiagnostics(current.handle) }
                        .getOrElse { "Shizuku diagnostics failed: ${it.message}" }
                } ?: "Shizuku diagnostics timed out"
            }
        } else {
            VineRuntime.getDiagnostics(current.handle)
        }
        val display = current.displayHandle.takeIf { it != 0L }?.let { VineRuntime.getDiagnostics(it) } ?: ""
        return header + error + remote + if (display.isNotBlank()) "\n--- Display session ---\n$display" else ""
    }

    private fun monitorInstance(instanceId: String, handle: Long, flow: MutableStateFlow<VMStatus>, backend: RuntimeBackend) {
        scope.launch {
            while (running.containsKey(instanceId)) {
                delay(2000L)
                if (!running.containsKey(instanceId)) break
                val statusCode = if (backend == RuntimeBackend.SHIZUKU) {
                    shizukuManager.withRuntimeService { it.getInstanceStatus(handle) }.getOrNull() ?: -1
                } else {
                    VineRuntime.getInstanceStatus(handle)
                }
                val newStatus = when (statusCode) {
                    0 -> VMStatus.STOPPED
                    1 -> VMStatus.BOOTING
                    2 -> VMStatus.RUNNING
                    else -> VMStatus.ERROR
                }
                if (newStatus != flow.value) flow.value = newStatus
                if (newStatus == VMStatus.STOPPED || newStatus == VMStatus.ERROR) {
                    val current = running[instanceId]
                    if (current != null) releaseInstance(instanceId, current)
                    stopServiceIfIdle()
                    break
                }
            }
        }
    }

    private fun failShizukuInstances(reason: String) {
        val ids = running.filterValues { it.backend == RuntimeBackend.SHIZUKU }.keys.toList()
        for (id in ids) {
            val current = running.remove(id) ?: continue
            if (current.displayHandle != 0L) VineRuntime.releaseExternalInstance(current.displayHandle)
            errorMessages[id] = reason
            statusFlows[id]?.value = VMStatus.ERROR
        }
        if (ids.isNotEmpty()) stopServiceIfIdle()
    }

    private fun stopServiceIfIdle() {
        if (running.isEmpty()) context.stopService(Intent(context, VineService::class.java))
    }

    fun cleanup() {
        scope.cancel()
        VineRuntime.shutdown()
        shizukuManager.releaseRuntimeService()
    }

    companion object {
        private const val TAG = "VineVMManager"
        private const val DIAGNOSTICS_TIMEOUT_MS = 3000L
    }
}
