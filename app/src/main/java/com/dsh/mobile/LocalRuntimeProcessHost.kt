package com.dsh.mobile

import android.annotation.TargetApi
import android.os.Build
import java.io.File
import java.io.BufferedInputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Starts only executables explicitly named by the verified runtime manifest.
 *
 * This class deliberately accepts an argument vector, never a shell command string. The
 * caller must supply the upstream runtime's documented arguments; DSH CLI flags are not
 * guessed here. Local runtime hosting is API 26+ only.
 */
@TargetApi(26)
class LocalRuntimeProcessHost(
    private val runtimeRoot: File,
    private val manifest: LocalRuntimeManifest,
    private val onOutput: (String) -> Unit = {}
) {
    data class RunningProcess(val port: Int, val version: String, val abi: String)

    private var process: Process? = null
    private var outputThread: Thread? = null
    private var errorThread: Thread? = null

    @Synchronized
    fun start(
        executableRelativePath: String,
        arguments: List<String>,
        port: Int,
        startupTimeoutMillis: Long = DEFAULT_STARTUP_TIMEOUT_MILLIS
    ): RunningProcess {
        check(Build.VERSION.SDK_INT >= 26) { "Local runtime hosting requires Android 8.0 or newer" }
        check(!isAlive(process)) { "A local runtime process is already running" }
        val executable = validateLaunch(runtimeRoot, manifest, executableRelativePath, arguments, port)
        require(startupTimeoutMillis in 1_000..120_000) { "Startup timeout is invalid" }

        val home = File(runtimeRoot, "home")
        val temporary = File(runtimeRoot, "tmp")
        require(home.isDirectory || home.mkdirs()) { "Cannot create runtime HOME" }
        require(temporary.isDirectory || temporary.mkdirs()) { "Cannot create runtime TMPDIR" }

        val command = ArrayList<String>(arguments.size + 1).apply {
            add(executable.absolutePath)
            addAll(arguments)
        }
        val builder = ProcessBuilder(command)
            .directory(runtimeRoot.canonicalFile)
            .redirectErrorStream(false)
        builder.environment().apply {
            clear()
            put("HOME", home.absolutePath)
            put("TMPDIR", temporary.absolutePath)
            put("TMP", temporary.absolutePath)
            put("HOST", "127.0.0.1")
            put("PORT", port.toString())
            put("PATH", listOf(File(runtimeRoot, "bin").absolutePath, "/system/bin", "/system/xbin").joinToString(File.pathSeparator))
            put("LANG", "C.UTF-8")
        }

        val started = builder.start()
        process = started
        outputThread = drain(started.inputStream, "dsh-runtime-stdout")
        errorThread = drain(started.errorStream, "dsh-runtime-stderr")

        val deadline = System.nanoTime() + startupTimeoutMillis * 1_000_000L
        while (System.nanoTime() < deadline) {
            if (!isAlive(started)) {
                val exit = runCatching { started.exitValue() }.getOrNull()
                clearProcess(started)
                throw IllegalStateException("Runtime process exited during startup (code=$exit)")
            }
            if (isLoopbackPortOpen(port)) {
                return RunningProcess(port, manifest.runtimeVersion, manifest.abi)
            }
            Thread.sleep(100)
        }

        stopInternal(started)
        throw IllegalStateException("Runtime did not open its loopback port before timeout")
    }

    @Synchronized
    fun stop(gracePeriodMillis: Long = DEFAULT_STOP_GRACE_MILLIS) {
        require(gracePeriodMillis in 0..30_000) { "Stop grace period is invalid" }
        val current = process ?: return
        if (isAlive(current)) {
            current.destroy()
            val deadline = System.nanoTime() + gracePeriodMillis * 1_000_000L
            while (isAlive(current) && System.nanoTime() < deadline) Thread.sleep(50)
            if (isAlive(current)) current.destroyForcibly()
        }
        clearProcess(current)
    }

    @Synchronized
    fun isRunning(): Boolean = isAlive(process)

    private fun stopInternal(current: Process) {
        if (isAlive(current)) current.destroy()
        val deadline = System.nanoTime() + 2_000_000_000L
        while (isAlive(current) && System.nanoTime() < deadline) Thread.sleep(50)
        if (isAlive(current)) current.destroyForcibly()
        clearProcess(current)
    }

    private fun clearProcess(expected: Process) {
        if (process === expected) {
            process = null
            outputThread = null
            errorThread = null
        }
    }

    private fun drain(stream: java.io.InputStream, threadName: String): Thread =
        Thread({
            BufferedInputStream(stream).use { input ->
                val buffer = ByteArray(4096)
                val line = StringBuilder()
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    for (index in 0 until count) {
                        val char = (buffer[index].toInt() and 0xff).toChar()
                        if (char == '\n') {
                            if (line.isNotEmpty()) runCatching { onOutput(line.toString()) }
                            line.setLength(0)
                        } else if (line.length < MAX_LOG_LINE_CHARS && char != '\r') {
                            line.append(char)
                        }
                    }
                }
                if (line.isNotEmpty()) runCatching { onOutput(line.toString()) }
            }
        }, threadName).apply {
            isDaemon = true
            start()
        }

    private fun isLoopbackPortOpen(port: Int): Boolean = runCatching {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 200)
            true
        }
    }.getOrDefault(false)

    companion object {
        const val DEFAULT_STARTUP_TIMEOUT_MILLIS = 20_000L
        const val DEFAULT_STOP_GRACE_MILLIS = 3_000L
        private const val MAX_LOG_LINE_CHARS = 8 * 1024

        @JvmStatic
        fun validateLaunch(
            runtimeRoot: File,
            manifest: LocalRuntimeManifest,
            executableRelativePath: String,
            arguments: List<String>,
            port: Int
        ): File {
            require(executableRelativePath in manifest.executablePaths) {
                "Executable is not allowlisted by the signed runtime manifest"
            }
            require(!executableRelativePath.startsWith("/") &&
                !executableRelativePath.contains('\\') &&
                executableRelativePath.split('/').none { it.isEmpty() || it == "." || it == ".." }) {
                "Executable path is invalid"
            }
            require(arguments.size <= 128 && arguments.sumOf { it.length.toLong() } <= 32_768) {
                "Runtime argument list is too large"
            }
            require(arguments.none { it.contains('\u0000') }) { "Runtime argument contains a NUL byte" }
            require(port in 1024..65535) { "Runtime port must be an unprivileged TCP port" }
            return validateExecutable(runtimeRoot, manifest, executableRelativePath, arguments)
        }

        @JvmStatic
        @JvmStatic
        fun validateExecutable(
            runtimeRoot: File,
            manifest: LocalRuntimeManifest,
            executableRelativePath: String,
            arguments: List<String>
        ): File {
            require(executableRelativePath in manifest.executablePaths) {
                "Executable is not allowlisted by the signed runtime manifest"
            }
            require(!executableRelativePath.startsWith("/") &&
                !executableRelativePath.contains('\\') &&
                executableRelativePath.split('/').none { it.isEmpty() || it == "." || it == ".." }) {
                "Executable path is invalid"
            }
            require(arguments.size <= 128 && arguments.sumOf { it.length.toLong() } <= 32_768) {
                "Runtime argument list is too large"
            }
            require(arguments.none { it.contains('\u0000') }) { "Runtime argument contains a NUL byte" }
            val root = runtimeRoot.canonicalFile
            require(root.isDirectory) { "Runtime root is unavailable" }
            val executable = File(root, executableRelativePath)
            val canonical = executable.canonicalFile
            require(canonical.path.startsWith(root.path + File.separator)) {
                "Runtime executable escapes the installed runtime"
            }
            val lexical = executable.absoluteFile.toPath().normalize().toFile()
            require(canonical == lexical) {
                "Runtime executable must not traverse symbolic links"
            }
            require(canonical.isFile && canonical.canExecute()) {
                "Runtime executable is missing or not executable"
            }
            return canonical
        }

        private fun isAlive(process: Process?): Boolean {
            if (process == null) return false
            return try {
                process.exitValue()
                false
            } catch (_: IllegalThreadStateException) {
                true
            }
        }

    }
}
