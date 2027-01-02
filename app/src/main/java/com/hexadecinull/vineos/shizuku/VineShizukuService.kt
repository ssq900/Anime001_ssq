package com.hexadecinull.vineos.shizuku

import android.content.Context
import android.os.ParcelFileDescriptor
import androidx.annotation.Keep
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap

// Instantiated by Shizuku's server inside the shell (ADB) or root process, not VineOS's own app process; both constructors and System.loadLibrary must stay reachable after ProGuard, hence @Keep
@Keep
class VineShizukuService : IVineShizukuService.Stub {
    private var nativeLibDir: String = ""
    private var runtimeInitialized = false
    private val instanceMounts = ConcurrentHashMap<Long, File>()

    constructor() : super()

    @Keep
    constructor(context: Context) : this() {
        nativeLibDir = context.applicationInfo.nativeLibraryDir
    }

    override fun destroy() {
        runCatching { nativeShutdown() }
        System.exit(0)
    }

    override fun exit() {
        destroy()
    }

    override fun shutdown() {
        nativeShutdown()
    }

    override fun probeNamespaces(): String = nativeProbeNamespaces()

    override fun probeCapabilities(): String = nativeProbeCapabilities()

    override fun startInstance(
        instanceId: String?,
        rootfsImage: ParcelFileDescriptor?,
        ramMb: Int,
        cpuCores: Int,
        needsQemu: Boolean,
        qemuArm: ParcelFileDescriptor?,
        recoveryMode: Boolean,
    ): Long {
        val id = instanceId?.takeIf { INSTANCE_ID.matches(it) }
            ?: throw IllegalArgumentException("无效的实例 ID")
        if (rootfsImage == null) throw IllegalArgumentException("系统镜像文件描述符为空")
        ensureRuntime()

        val instanceDir = File(RUNTIME_ROOT, "instances/$id")
        val mountDir = File(instanceDir, "rootfs_mnt")
        if (!mountDir.isDirectory && !mountDir.mkdirs()) {
            throw IllegalStateException("无法创建 Shell 运行目录：$mountDir")
        }

        var qemuPath = ""
        try {
            if (needsQemu && qemuArm != null) {
                qemuPath = materializeQemu(qemuArm)
            }
            val handle = nativeStartInstance(
                id,
                rootfsImage.fd,
                ramMb,
                cpuCores,
                needsQemu && qemuPath.isNotEmpty(),
                qemuPath,
                recoveryMode,
            )
            if (handle == 0L) {
                throw IllegalStateException("容器 $id 启动失败，请运行能力探测查看详细诊断")
            }
            instanceMounts[handle] = mountDir
            return handle
        } finally {
            runCatching { rootfsImage.close() }
            runCatching { qemuArm?.close() }
        }
    }

    override fun stopInstance(handle: Long) {
        nativeStopInstance(handle)
        instanceMounts.remove(handle)
    }

    override fun killInstance(handle: Long) {
        nativeKillInstance(handle)
        instanceMounts.remove(handle)
    }

    override fun pauseInstance(handle: Long) {
        nativePauseInstance(handle)
    }

    override fun resumeInstance(handle: Long) {
        nativeResumeInstance(handle)
    }

    override fun scanSystemComponents(handle: Long): String {
        val mountDir = instanceMounts[handle] ?: return ""
        return SystemComponents.format(SystemComponents.scan(mountDir))
    }

    override fun setSystemComponentEnabled(handle: Long, relativePath: String?, enabled: Boolean): Boolean {
        val mountDir = instanceMounts[handle] ?: return false
        if (relativePath == null) return false
        return SystemComponents.toggle(mountDir, relativePath, enabled)
    }

    override fun getInstanceStatus(handle: Long): Int = nativeGetInstanceStatus(handle)

    override fun getInstanceDiagnostics(handle: Long): String = nativeGetInstanceDiagnostics(handle)

    override fun openFramebuffer(handle: Long): ParcelFileDescriptor? {
        val fd = nativeOpenGuestDevice(handle, "dev/graphics/fb0", false)
        if (fd < 0) return null
        return ParcelFileDescriptor.adoptFd(fd)
    }

    override fun openUinput(handle: Long): ParcelFileDescriptor? {
        val fd = nativeOpenGuestDevice(handle, "dev/uinput", true)
        if (fd < 0) return null
        return ParcelFileDescriptor.adoptFd(fd)
    }

    @Synchronized
    private fun ensureRuntime() {
        if (runtimeInitialized) return
        val root = File(RUNTIME_ROOT)
        if (!root.isDirectory && !root.mkdirs()) {
            throw IllegalStateException("无法创建 Shell 运行根目录：$root")
        }
        if (!nativeInitRuntime(RUNTIME_ROOT, nativeLibDir)) {
            throw IllegalStateException("Shizuku 服务中的 Native Runtime 初始化失败")
        }
        runtimeInitialized = true
    }

    private fun materializeQemu(pfd: ParcelFileDescriptor): String {
        val binDir = File(RUNTIME_ROOT, "bin")
        if (!binDir.isDirectory && !binDir.mkdirs()) {
            throw IllegalStateException("无法创建目录：$binDir")
        }
        val dest = File(binDir, "qemu-arm")
        ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
            FileOutputStream(dest).use { output -> input.copyTo(output) }
        }
        if (!dest.setExecutable(true, false)) {
            throw IllegalStateException("无法将 $dest 设为可执行文件")
        }
        return dest.absolutePath
    }

    private external fun nativeProbeNamespaces(): String

    private external fun nativeProbeCapabilities(): String

    private external fun nativeInitRuntime(dataDir: String, nativeLibDir: String): Boolean

    private external fun nativeStartInstance(
        instanceId: String,
        rootfsImageFd: Int,
        ramMb: Int,
        cpuCores: Int,
        needsQemu: Boolean,
        qemuPath: String,
        recoveryMode: Boolean,
    ): Long

    private external fun nativeStopInstance(handle: Long)

    private external fun nativeKillInstance(handle: Long)

    private external fun nativePauseInstance(handle: Long)

    private external fun nativeResumeInstance(handle: Long)

    private external fun nativeGetInstanceStatus(handle: Long): Int

    private external fun nativeGetInstanceDiagnostics(handle: Long): String

    private external fun nativeOpenGuestDevice(handle: Long, relativePath: String, writeOnly: Boolean): Int

    private external fun nativeShutdown()

    companion object {
        private const val RUNTIME_ROOT = "/data/local/tmp/vineos"
        private val INSTANCE_ID = Regex("[A-Za-z0-9._-]{1,64}")

        init {
            System.loadLibrary("vine_runtime")
        }
    }
}
