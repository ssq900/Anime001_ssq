package com.dsh.mobile

import java.io.File

/**
 * Launches the signed DSH executable in ACP stdio mode.
 *
 * The DSH runtime bundle is not shipped yet. This launcher is therefore an integration
 * seam: it refuses unverified executables and requires the caller to provide the
 * upstream-documented ACP arguments rather than guessing a CLI command.
 */
class LocalRuntimeAcpLauncher(
    private val runtimeRoot: File,
    private val manifest: LocalRuntimeManifest
) {
    fun registerForegroundRuntime(
        executableRelativePath: String,
        arguments: List<String>,
        workspace: File,
        onSessionUpdate: (org.json.JSONObject) -> Unit = {},
        onPermissionRequest: (org.json.JSONObject) -> String = { "reject-once" },
        onStderr: (String) -> Unit = {}
    ) {
        val canonicalWorkspace = workspace.canonicalFile
        require(canonicalWorkspace.isDirectory && canonicalWorkspace.canRead())
        RuntimeServiceRegistry.activeWorkspace = canonicalWorkspace
        RuntimeServiceRegistry.activeRuntimeRoot = runtimeRoot.canonicalFile
        RuntimeServiceRegistry.activeManifest = manifest
        RuntimeServiceRegistry.processFactory = {
            lateinit var created: AcpStdioClient
            created = launch(
                executableRelativePath = executableRelativePath,
                arguments = arguments,
                workspace = canonicalWorkspace,
                onSessionUpdate = onSessionUpdate,
                onPermissionRequest = onPermissionRequest,
                onStderr = onStderr,
                onClosed = {
                    if (RuntimeServiceRegistry.activeClient === created) {
                        RuntimeServiceRegistry.activeClient = null
                    }
                }
            )
            try {
                val handshake = created.initialize()
                check(handshake.optInt("protocolVersion") == 1) {
                    "DSH ACP did not negotiate protocol version 1"
                }
                RuntimeServiceRegistry.activeClient = created
                created
            } catch (failure: Throwable) {
                created.close()
                throw failure
            }
        }
    }

    fun launch(
        executableRelativePath: String,
        arguments: List<String>,
        workspace: File,
        onSessionUpdate: (org.json.JSONObject) -> Unit = {},
        onPermissionRequest: (org.json.JSONObject) -> String = { "reject-once" },
        onStderr: (String) -> Unit = {},
        onClosed: (Int?) -> Unit = {}
    ): AcpStdioClient {
        check(android.os.Build.VERSION.SDK_INT >= 26) {
            "Local DSH runtime requires Android 8.0 or newer"
        }
        val executable = LocalRuntimeProcessHost.validateExecutable(
            runtimeRoot = runtimeRoot,
            manifest = manifest,
            executableRelativePath = executableRelativePath,
            arguments = arguments
        )
        val canonicalWorkspace = workspace.canonicalFile
        require(canonicalWorkspace.isDirectory && canonicalWorkspace.canRead()) {
            "Workspace must be an existing readable directory"
        }
        require(arguments.none { it.contains('\u0000') }) { "Invalid runtime argument" }

        val home = File(runtimeRoot, "home")
        val temporary = File(runtimeRoot, "tmp")
        require(home.isDirectory || home.mkdirs()) { "Cannot create runtime HOME" }
        require(temporary.isDirectory || temporary.mkdirs()) { "Cannot create runtime TMPDIR" }

        val command = ArrayList<String>(arguments.size + 1).apply {
            add(executable.absolutePath)
            addAll(arguments)
        }
        val builder = ProcessBuilder(command)
            .directory(canonicalWorkspace)
            .redirectErrorStream(false)
        builder.environment().apply {
            clear()
            put("HOME", home.absolutePath)
            put("TMPDIR", temporary.absolutePath)
            put("TMP", temporary.absolutePath)
            put("PATH", listOf(
                File(runtimeRoot, "bin").absolutePath,
                "/system/bin",
                "/system/xbin"
            ).joinToString(File.pathSeparator))
            put("LANG", "C.UTF-8")
            put("DSH_WORKSPACE", canonicalWorkspace.absolutePath)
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

}
