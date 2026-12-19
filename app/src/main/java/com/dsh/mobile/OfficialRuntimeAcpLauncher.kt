package com.dsh.mobile

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.system.Os
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Starts the official DSH CLI through the PRoot binaries packaged in APK jniLibs.
 * ACP stdout is kept clean: all diagnostics stay on stderr.
 */
class OfficialRuntimeAcpLauncher(
    private val context: Context,
    private val runtime: OfficialRuntimeRootfsInstaller.InstalledRuntime,
    private val manifest: OfficialDshRuntimeManifest
) {
    fun registerForegroundRuntime(
        workspace: File,
        onSessionUpdate: (JSONObject) -> Unit = {},
        onPermissionRequest: (JSONObject) -> String = { "reject-once" },
        onStderr: (String) -> Unit = {}
    ) {
        val canonicalWorkspace = validateWorkspace(workspace)
        RuntimeServiceRegistry.activeWorkspace = canonicalWorkspace
        RuntimeServiceRegistry.activeGuestWorkspace = GUEST_WORKSPACE
        RuntimeServiceRegistry.activeRuntimeRoot = runtime.rootfs
        RuntimeServiceRegistry.activeManifest = null
        registerDnsMonitor()
        RuntimeServiceRegistry.processFactory = {
            lateinit var created: AcpStdioClient
            created = launch(
                canonicalWorkspace,
                onSessionUpdate,
                { params -> RuntimeServiceRegistry.permissionRequestHandler?.invoke(params) ?: "reject-once" },
                onStderr
            ) {
                if (RuntimeServiceRegistry.activeClient === created) {
                    RuntimeServiceRegistry.activeClient = null
                    RuntimeServiceRegistry.notifyClientLifecycleChanged()
                }
            }
            try {
                val handshake = created.initialize()
                check(handshake.optInt("protocolVersion") == 1) {
                    "Official DSH ACP did not negotiate protocol version 1"
                }
                RuntimeServiceRegistry.activeClient = created
                RuntimeServiceRegistry.notifyClientLifecycleChanged()
                created
            } catch (failure: Throwable) {
                created.close()
                throw failure
            }
        }
    }

    fun launch(
        workspace: File,
        onSessionUpdate: (JSONObject) -> Unit = {},
        onPermissionRequest: (JSONObject) -> String = { "reject-once" },
        onStderr: (String) -> Unit = {},
        onClosed: (Int?) -> Unit = {}
    ): AcpStdioClient {
        check(Build.VERSION.SDK_INT >= 26) { "Official local DSH runtime requires Android 8.0 or newer" }
        require(runtime.abi in Build.SUPPORTED_ABIS) {
            "Installed DSH runtime ABI does not match this Android process"
        }
        val canonicalWorkspace = validateWorkspace(workspace)
        require(runtime.rootfs.isDirectory) { "Installed DSH root filesystem is missing" }

        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        val proot = File(nativeDir, "libproot.so")
        val loader = File(nativeDir, "libproot-loader.so")
        require(proot.isFile && proot.canExecute()) {
            "Official PRoot binary is not packaged in APK nativeLibraryDir for ${runtime.abi}"
        }
        require(loader.isFile) { "Official PRoot loader is missing from APK nativeLibraryDir" }

        val runDir = File(context.filesDir, "dsh-runtime/run")
        val prootTmp = File(context.cacheDir, "dsh-runtime/proot-tmp")
        if (!runDir.exists() && !runDir.mkdirs()) throw IOException("Cannot create runtime run directory")
        if (!prootTmp.exists() && !prootTmp.mkdirs()) throw IOException("Cannot create PRoot temp directory")
        Os.chmod(prootTmp.absolutePath, 0x1c0)

        val resolver = File(runDir, "resolv.conf")
        writeSynced(resolver, resolvConf(activeDnsServers()))
        val args = ArrayList<String>()
        args += proot.absolutePath
        args += listOf("--kill-on-exit", "--link2symlink", "-0", "-r", runtime.rootfs.absolutePath)
        args += listOf("-b", "/dev", "-b", "/proc", "-b", "/sys", "-b", "/proc/self/fd:/dev/fd")
        args += listOf("-b", "${File(runtime.rootfs, "tmp").absolutePath}:/dev/shm")

        for (fake in manifest.fakeProc) {
            val source = if (fake.target == "/proc/stat") {
                val generated = File(runDir, "proc-stat")
                val shipped = File(runtime.rootfs, fake.source.removePrefix("/"))
                writeSynced(generated, procStat(shipped.takeIf { it.isFile }?.readText(), Runtime.getRuntime().availableProcessors()))
                generated
            } else {
                File(runtime.rootfs, fake.source.removePrefix("/"))
            }
            require(source.isFile) { "Runtime fake /proc source is missing: ${fake.source}" }
            args += listOf("-b", "${source.absolutePath}:${fake.target}")
        }
        args += listOf("-b", "${resolver.absolutePath}:${manifest.resolvConf}")
        args += listOf("-b", "${runtime.home.absolutePath}:/root")
        args += listOf("-b", "${runtime.workspaces.absolutePath}:/workspaces")
        args += listOf("-b", "${canonicalWorkspace.absolutePath}:/workspace")
        args += listOf("-w", "/workspace")
        args += listOf(
            "/usr/bin/env", "-i",
            "HOME=/root", "USER=root", "LOGNAME=root",
            "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:/opt/node/bin",
            "LANG=C.UTF-8", "TERM=dumb", "TMPDIR=/tmp"
        )
        if (manifest.permissionDefaultEnv != null && manifest.permissionAskValue != null) {
            args += "${manifest.permissionDefaultEnv}=${manifest.permissionAskValue}"
        }
        args += listOf("/bin/bash", "-c", """umask 022; exec "$@" """, "bash", manifest.entrypoint, "--profile", "acp")

        val builder = ProcessBuilder(args)
            .directory(canonicalWorkspace)
            .redirectErrorStream(false)
        builder.environment().apply {
            clear()
            put("PROOT_LOADER", loader.absolutePath)
            put("PROOT_TMP_DIR", prootTmp.absolutePath)
            // PROOT_NO_SECCOMP is deliberately absent; it breaks git's rename path.
            remove("LD_PRELOAD")
        }
        val process = builder.start()
        return try {
            AcpStdioClient(
                process = process,
                onSessionUpdate = onSessionUpdate,
                onPermissionRequest = onPermissionRequest,
                onStderr = onStderr,
                onClosed = onClosed
            )
        } catch (failure: Throwable) {
            process.destroyForcibly()
            throw failure
        }
    }

    private fun validateWorkspace(workspace: File): File {
        val canonical = workspace.canonicalFile
        require(canonical.isDirectory && canonical.canRead()) {
            "Workspace must be an existing readable directory"
        }
        require(!canonical.path.contains(':') && !canonical.path.contains('\u0000')) {
            "Workspace path contains a character unsupported by PRoot bind syntax"
        }
        return canonical
    }

    private fun registerDnsMonitor() {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        RuntimeServiceRegistry.unregisterDnsMonitor()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) {
                refreshResolver(manager.getLinkProperties(network)?.dnsServers?.mapNotNull { it.hostAddress }.orEmpty())
            }
            override fun onLinkPropertiesChanged(network: android.net.Network, linkProperties: android.net.LinkProperties) {
                refreshResolver(linkProperties.dnsServers.mapNotNull { it.hostAddress })
            }
            override fun onLost(network: android.net.Network) {
                refreshResolver(activeDnsServers())
            }
        }
        runCatching {
            manager.registerDefaultNetworkCallback(callback)
            RuntimeServiceRegistry.registerDnsMonitor(manager, callback)
        }
    }

    private fun refreshResolver(servers: List<String>) {
        runCatching { writeSynced(File(context.filesDir, "dsh-runtime/run/resolv.conf"), resolvConf(servers)) }
    }

    private fun activeDnsServers(): List<String> = runCatching {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = manager.activeNetwork
        if (network == null) emptyList() else
            manager.getLinkProperties(network)?.dnsServers?.mapNotNull { it.hostAddress }.orEmpty()
    }.getOrDefault(emptyList())

    private fun resolvConf(dnsServers: List<String>): String {
        val clean = dnsServers.map { it.trim().removePrefix("/").substringBefore('%') }
            .filter { it.isNotEmpty() && it.all { ch -> ch.isLetterOrDigit() || ch == '.' || ch == ':' } }
            .distinct()
        val ordered = clean.filter { ':' !in it } + clean.filter { ':' in it }
        return buildString {
            append("# Generated by DSH Mobile from Android LinkProperties.\n")
            (ordered.ifEmpty { listOf("8.8.8.8", "1.1.1.1") }).take(3)
                .forEach { append("nameserver ").append(it).append('\n') }
        }
    }

    private fun procStat(shipped: String?, cpuCount: Int): String {
        val count = cpuCount.coerceIn(1, 1024)
        val perCpu = "500 0 250 8000 12 0 6 0 0 0"
        val lines = shipped?.lines()?.filter { it.isNotBlank() }.orEmpty()
        val template = lines.firstOrNull { it.matches(Regex("^cpu\\d+ .+")) }
            ?.substringAfter(' ')?.trim() ?: perCpu
        val rest = lines.filterNot { it.startsWith("cpu") }.ifEmpty {
            listOf("intr 0", "ctxt 0", "btime 0", "processes 1", "procs_running 1", "procs_blocked 0")
        }
        val fields = template.split(Regex("\\s+")).map { it.toLongOrNull() ?: 0L }
        val total = fields.map { it * count }.joinToString(" ")
        return buildString {
            append("cpu  ").append(total).append('\n')
            repeat(count) { append("cpu").append(it).append(' ').append(template).append('\n') }
            rest.forEach { append(it).append('\n') }
        }
    }

    companion object { private const val GUEST_WORKSPACE = "/workspace" }

    private fun writeSynced(file: File, text: String) {
        FileOutputStream(file, false).use { output ->
            output.write(text.toByteArray(Charsets.UTF_8))
            output.fd.sync()
        }
    }
}
