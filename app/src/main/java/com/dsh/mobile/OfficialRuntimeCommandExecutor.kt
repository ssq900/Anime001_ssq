package com.dsh.mobile

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.system.Os
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Executes a narrow set of guest tools through the verified official PRoot runtime.
 * This is not a kernel sandbox: each invocation requires explicit user approval.
 */
class OfficialRuntimeCommandExecutor(
    private val context: Context,
    private val runtime: OfficialRuntimeRootfsInstaller.InstalledRuntime,
    workspace: File
) : WorkspaceCommandRunner {
    private val workspace = workspace.canonicalFile
    private val nativeDir = File(context.applicationInfo.nativeLibraryDir)
    private val proot = File(nativeDir, "libproot.so")
    private val loader = File(nativeDir, "libproot-loader.so")
    private val runDir = File(context.filesDir, "dsh-runtime/run")
    private val prootTmp = File(context.cacheDir, "dsh-runtime/proot-tmp")
    private val resolver = File(runDir, "resolv-command.conf")

    init {
        check(Build.VERSION.SDK_INT >= 26) { "Official local DSH runtime requires Android 8.0 or newer" }
        require(runtime.abi in Build.SUPPORTED_ABIS && runtime.rootfs.isDirectory) {
            "Official runtime does not match this Android process"
        }
        require(workspace.isDirectory && workspace.canRead()) { "Workspace is unavailable" }
        require(proot.isFile && proot.canExecute() && loader.isFile) {
            "Official PRoot binaries are unavailable in APK nativeLibraryDir"
        }
        if (!runDir.isDirectory && !runDir.mkdirs()) throw IllegalStateException("Cannot create runtime run directory")
        if (!prootTmp.isDirectory && !prootTmp.mkdirs()) throw IllegalStateException("Cannot create PRoot temp directory")
        Os.chmod(prootTmp.absolutePath, 0x1c0)
        writeSynced(resolver, buildResolver())
    }

    override fun execute(commandLine: String, timeoutSeconds: Long): WorkspaceCommandResult {
        require(timeoutSeconds in 1..120) { "Command timeout is invalid" }
        writeSynced(resolver, buildResolver()) // Refresh DNS before each short-lived guest command.
        val tokens = tokenize(commandLine)
        require(tokens.isNotEmpty()) { "Enter a command" }
        if (tokens.first() == "git") WorkspaceGitReadOnlyPolicy.requireAllowed(tokens)
        val executable = EXECUTABLES[tokens.first()]
            ?: throw IllegalArgumentException("Command is not in the official Runtime workbench allowlist")
        require(tokens.size <= 128 && tokens.sumOf { it.length.toLong() } <= 32_768) {
            "Command argument list is too large"
        }
        require(tokens.none { it.contains('\u0000') }) { "Command contains a NUL byte" }

        val root = runtime.rootfs.canonicalFile
        val guestExecutable = File(root, executable.removePrefix("/")).canonicalFile
        require(guestExecutable.path.startsWith(root.path + File.separator) &&
            guestExecutable.isFile && guestExecutable.canExecute()) {
            "Guest executable is missing or escapes the verified root filesystem"
        }

        val args = arrayListOf(
            proot.absolutePath,
            "--kill-on-exit", "--link2symlink", "-0", "-r", runtime.rootfs.absolutePath,
            "-b", "/dev", "-b", "/proc", "-b", "/sys", "-b", "/proc/self/fd:/dev/fd",
            "-b", "${File(runtime.rootfs, "tmp").absolutePath}:/dev/shm",
            "-b", "${resolver.absolutePath}:${runtime.manifest.resolvConf}",
            "-b", "${runtime.home.absolutePath}:/root",
            "-b", "${runtime.workspaces.absolutePath}:/workspaces",
            "-b", "${workspace.absolutePath}:/workspace",
            "-w", "/workspace",
            "/usr/bin/env", "-i",
            "HOME=/root", "USER=root", "LOGNAME=root",
            "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:/opt/node/bin",
            "LANG=C.UTF-8", "TERM=dumb", "TMPDIR=/tmp",
            *(if (tokens.first() == "git") GIT_ENVIRONMENT else emptyList()).toTypedArray(),
            executable
        )
        if (runtime.manifest.permissionDefaultEnv != null &&
            runtime.manifest.permissionAskValue != null) {
            args.add(args.lastIndex, "${runtime.manifest.permissionDefaultEnv}=${runtime.manifest.permissionAskValue}")
        }
        val fakeProcBinds = ArrayList<String>()
        runtime.manifest.fakeProc.forEach { fake ->
            val source = File(runtime.rootfs, fake.source.removePrefix("/"))
            require(source.isFile) { "Official Runtime fake /proc source is missing: ${fake.source}" }
            fakeProcBinds.addAll(listOf("-b", "${source.absolutePath}:${fake.target}"))
        }
        val workdirIndex = args.indexOf("-w")
        if (workdirIndex >= 0 && fakeProcBinds.isNotEmpty()) args.addAll(workdirIndex, fakeProcBinds)
        args.addAll(tokens.drop(1))
        if (tokens.first() == "git") {
            val gitExecutableIndex = args.indexOf(executable)
            args.addAll(gitExecutableIndex + 1, GIT_CONFIG_ARGUMENTS)
        }
        val builder = ProcessBuilder(args).directory(workspace).redirectErrorStream(true)
        builder.environment().apply {
            clear()
            put("PROOT_LOADER", loader.absolutePath)
            put("PROOT_TMP_DIR", prootTmp.absolutePath)
            remove("LD_PRELOAD")
        }
        val process = builder.start()
        val output = ByteArrayOutputStream()
        val truncated = AtomicBoolean(false)
        val reader = Thread({ capture(process.inputStream, output) { truncated.set(true) } }, "dsh-proot-command-output")
            .apply { isDaemon = true; start() }
        val completed = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
        if (!completed) {
            process.destroy()
            if (!process.waitFor(500, TimeUnit.MILLISECONDS)) process.destroyForcibly()
        }
        reader.join(2_000)
        if (reader.isAlive) reader.interrupt()
        return WorkspaceCommandResult(
            command = tokens,
            exitCode = if (completed) process.exitValue() else -1,
            output = output.toString(Charsets.UTF_8.name()),
            timedOut = !completed,
            outputTruncated = truncated.get()
        )
    }

    private fun tokenize(line: String): List<String> {
        require(line.isNotBlank() && line.length <= 8 * 1024) { "Command line is empty or too long" }
        val result = ArrayList<String>()
        val token = StringBuilder()
        var quote: Char? = null
        var escaped = false
        for (ch in line) {
            if (escaped) { token.append(ch); escaped = false; continue }
            if (ch == '\\') { escaped = true; continue }
            if (quote != null) { if (ch == quote) quote = null else token.append(ch); continue }
            if (ch == '\'' || ch == '"') { quote = ch; continue }
            require(ch !in SHELL_OPERATORS) { "Shell operators, substitutions and redirection are disabled" }
            if (ch.isWhitespace()) {
                if (token.isNotEmpty()) { result += token.toString(); token.setLength(0) }
            } else token.append(ch)
        }
        require(!escaped && quote == null) { "Unclosed quote or escape" }
        if (token.isNotEmpty()) result += token.toString()
        return result
    }

    private fun capture(input: InputStream, output: ByteArrayOutputStream, markTruncated: () -> Unit) {
        input.use {
            val buffer = ByteArray(8192)
            while (true) {
                val count = it.read(buffer)
                if (count < 0) break
                synchronized(output) {
                    val remaining = MAX_OUTPUT_BYTES - output.size()
                    if (remaining > 0) output.write(buffer, 0, minOf(count, remaining))
                    if (count > remaining) markTruncated()
                }
            }
        }
    }

    private fun buildResolver(): String {
        val servers = runCatching {
            val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = manager.activeNetwork
            if (network == null) emptyList() else manager.getLinkProperties(network)
                ?.dnsServers?.mapNotNull { it.hostAddress }?.distinct().orEmpty()
        }.getOrDefault(emptyList())
        return buildString {
            append("# DSH Mobile Android DNS\n")
            (servers.ifEmpty { listOf("8.8.8.8", "1.1.1.1") }).take(3).forEach {
                val address = it.substringBefore('%')
                if (address.all { ch -> ch.isLetterOrDigit() || ch == '.' || ch == ':' }) {
                    append("nameserver ").append(address).append('\n')
                }
            }
        }
    }

    private fun writeSynced(file: File, value: String) {
        FileOutputStream(file, false).use {
            it.write(value.toByteArray(Charsets.UTF_8))
            it.fd.sync()
        }
    }

    companion object {
        const val MAX_OUTPUT_BYTES = 1024 * 1024
        private val GIT_ENVIRONMENT = listOf(
            "GIT_CONFIG_NOSYSTEM=1", "GIT_CONFIG_GLOBAL=/dev/null",
            "GIT_TERMINAL_PROMPT=0", "GIT_PAGER=cat", "PAGER=cat",
            "GIT_OPTIONAL_LOCKS=0"
        )
        private val GIT_CONFIG_ARGUMENTS = listOf(
            "-c", "core.fsmonitor=false", "-c", "core.pager=cat",
            "-c", "pager.diff=false", "-c", "pager.log=false", "-c", "pager.status=false"
        )
        private val SHELL_OPERATORS = setOf(';', '|', '&', '<', '>', '$', '`', '(', ')')
        private val EXECUTABLES = mapOf(
            "git" to "/usr/bin/git",
            "ls" to "/usr/bin/ls",
            "cat" to "/usr/bin/cat",
            "pwd" to "/usr/bin/pwd",
            "find" to "/usr/bin/find",
            "grep" to "/usr/bin/grep",
            "sed" to "/usr/bin/sed",
            "awk" to "/usr/bin/awk",
            "head" to "/usr/bin/head",
            "tail" to "/usr/bin/tail",
            "wc" to "/usr/bin/wc",
            "mkdir" to "/usr/bin/mkdir",
            "rmdir" to "/usr/bin/rmdir",
            "rm" to "/usr/bin/rm",
            "cp" to "/usr/bin/cp",
            "mv" to "/usr/bin/mv",
            "touch" to "/usr/bin/touch",
            "chmod" to "/usr/bin/chmod",
            "stat" to "/usr/bin/stat",
            "du" to "/usr/bin/du",
            "df" to "/usr/bin/df",
            "tar" to "/usr/bin/tar",
            "gzip" to "/usr/bin/gzip",
            "zstd" to "/usr/bin/zstd",
            "node" to "/opt/node/bin/node",
            "npm" to "/opt/node/bin/npm",
            "python3" to "/usr/bin/python3",
            "sort" to "/usr/bin/sort",
            "uniq" to "/usr/bin/uniq",
            "cut" to "/usr/bin/cut",
            "tr" to "/usr/bin/tr",
            "which" to "/usr/bin/which",
            "file" to "/usr/bin/file"
        )
    }
}
