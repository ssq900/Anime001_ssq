package com.hexadecinull.vineos.shizuku

import android.content.Context
import android.os.ParcelFileDescriptor
import androidx.annotation.Keep
import java.io.File
import java.io.FileOutputStream

// Instantiated by Shizuku's server inside the shell (ADB) or root process, not VineOS's own app process; both constructors and System.loadLibrary must stay reachable after ProGuard, hence @Keep
@Keep
class VineShizukuService : IVineShizukuService.Stub {
    private var nativeLibDir: String = ""
    private var runtimeInitialized = false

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
    ): Long {
        val id = instanceId?.takeIf { INSTANCE_ID.matches(it) }
            ?: throw IllegalArgumentException("Invalid instance id")
        if (rootfsImage == null) throw IllegalArgumentException("rootfsImage fd is null")
        ensureRuntime()

        val instanceDir = File(RUNTIME_ROOT, "instances/$id")
        val mountDir = File(instanceDir, "rootfs_mnt")
        if (!mountDir.isDirectory && !mountDir.mkdirs()) {
            throw IllegalStateException("Cannot create shell runtime directory $mountDir")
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
            )
            if (handle == 0L) {
                throw IllegalStateException("Container start failed for $id; run capability diagnostics for details")
            }
            return handle
        } finally {
            runCatching { rootfsImage.close() }
            runCatching { qemuArm?.close() }
        }
    }

    override fun stopInstance(handle: Long) {
        nativeStopInstance(handle)
    }

    override fun killInstance(handle: Long) {
        nativeKillInstance(handle)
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
            throw IllegalStateException("Cannot create shell runtime root $root")
        }
        if (!nativeInitRuntime(RUNTIME_ROOT, nativeLibDir)) {
            throw IllegalStateException("Native runtime init failed in Shizuku service")
        }
        runtimeInitialized = true
    }

    private fun materializeQemu(pfd: ParcelFileDescriptor): String {
        val binDir = File(RUNTIME_ROOT, "bin")
        if (!binDir.isDirectory && !binDir.mkdirs()) {
            throw IllegalStateException("Cannot create $binDir")
        }
        val dest = File(binDir, "qemu-arm")
        ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
            FileOutputStream(dest).use { output -> input.copyTo(output) }
        }
        if (!dest.setExecutable(true, false)) {
            throw IllegalStateException("Cannot mark $dest executable")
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
    ): Long

    private external fun nativeStopInstance(handle: Long)

    private external fun nativeKillInstance(handle: Long)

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
