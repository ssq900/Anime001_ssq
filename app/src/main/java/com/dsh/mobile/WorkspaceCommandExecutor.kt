package com.dsh.mobile

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class WorkspaceCommandResult(
    val command: List<String>,
    val exitCode: Int,
    val output: String,
    val timedOut: Boolean,
    val outputTruncated: Boolean
)

interface WorkspaceCommandRunner {
    fun execute(commandLine: String, timeoutSeconds: Long = 30L): WorkspaceCommandResult
}

/**
 * Runs a single allowlisted executable in the selected workspace.
 *
 * This is deliberately not a shell: no pipes, redirects, substitutions, globbing,
 * command chaining, or shell interpreter aliases are accepted. The PRoot runtime is
 * not a sandbox, so callers must obtain explicit per-command user approval.
 */
class WorkspaceCommandExecutor(
    private val runtimeRoot: File,
    private val manifest: LocalRuntimeManifest,
    workspace: File
) : WorkspaceCommandRunner {
    private val workingDirectory = workspace.canonicalFile

    init { require(workingDirectory.isDirectory && workingDirectory.canRead()) }

    override fun execute(commandLine: String, timeoutSeconds: Long): WorkspaceCommandResult {
        require(timeoutSeconds in 1..MAX_TIMEOUT_SECONDS)
        val tokens = tokenize(commandLine)
        require(tokens.isNotEmpty()) { "Enter a command" }
        val commandName = tokens.first()
        if (commandName == "git") WorkspaceGitReadOnlyPolicy.requireAllowed(tokens)
        require(commandName.matches(Regex("^[A-Za-z0-9._+-]{1,64}$"))) { "Invalid executable name" }
        require(commandName !in BLOCKED_SHELLS) { "Shell interpreters are disabled; run an allowlisted program directly" }
        val candidates = manifest.executablePaths.filter { it.substringAfterLast('/') == commandName }
        require(candidates.size == 1) { "Executable is not uniquely allowlisted by the signed runtime manifest" }
        val executable = LocalRuntimeProcessHost.validateExecutable(
            runtimeRoot, manifest, candidates.single(), tokens.drop(1)
        )
        val args = ArrayList<String>(tokens.size + 12).apply {
            add(executable.absolutePath)
            if (commandName == "git") addAll(GIT_CONFIG_ARGUMENTS)
            addAll(tokens.drop(1))
        }
        val builder = ProcessBuilder(args)
            .directory(workingDirectory)
            .redirectErrorStream(true)
        builder.environment().apply {
            clear()
            put("HOME", File(runtimeRoot, "home").absolutePath)
            put("TMPDIR", File(runtimeRoot, "tmp").absolutePath)
            put("PATH", listOf(File(runtimeRoot, "bin").absolutePath, "/system/bin", "/system/xbin")
                .joinToString(File.pathSeparator))
            put("LANG", "C.UTF-8")
            put("DSH_WORKSPACE", workingDirectory.absolutePath)
            if (commandName == "git") {
                put("GIT_CONFIG_NOSYSTEM", "1")
                put("GIT_CONFIG_GLOBAL", "/dev/null")
                put("GIT_TERMINAL_PROMPT", "0")
                put("GIT_PAGER", "cat")
                put("PAGER", "cat")
                put("GIT_OPTIONAL_LOCKS", "0")
            }
        }
        val process = builder.start()
        val captured = ByteArrayOutputStream()
        val truncated = AtomicBoolean(false)
        val reader = Thread({ capture(process.inputStream, captured) { truncated.set(true) } }, "dsh-command-output")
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
            output = captured.toString(StandardCharsets.UTF_8.name()),
            timedOut = !completed,
            outputTruncated = truncated.get()
        )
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

    private fun tokenize(line: String): List<String> {
        require(line.isNotBlank() && line.length <= MAX_COMMAND_CHARS) { "Command line is empty or too long" }
        val result = ArrayList<String>()
        val token = StringBuilder()
        var quote: Char? = null
        var escaped = false
        for (char in line) {
            if (escaped) {
                token.append(char)
                escaped = false
                continue
            }
            if (char == '\\') {
                escaped = true
                continue
            }
            if (quote != null) {
                if (char == quote) quote = null else token.append(char)
                continue
            }
            if (char == '\'' || char == '"') {
                quote = char
                continue
            }
            require(char !in SHELL_METACHARACTERS) { "Shell operators and substitutions are not supported" }
            if (char.isWhitespace()) {
                if (token.isNotEmpty()) {
                    result += token.toString()
                    token.setLength(0)
                }
            } else {
                token.append(char)
            }
        }
        require(!escaped && quote == null) { "Unclosed quote or escape" }
        if (token.isNotEmpty()) result += token.toString()
        require(result.size <= MAX_ARGUMENTS) { "Too many command arguments" }
        return result
    }

    companion object {
        const val DEFAULT_TIMEOUT_SECONDS = 30L
        const val MAX_TIMEOUT_SECONDS = 120L
        const val MAX_OUTPUT_BYTES = 1024 * 1024
        private const val MAX_COMMAND_CHARS = 8 * 1024
        private const val MAX_ARGUMENTS = 128
        private val SHELL_METACHARACTERS = setOf(';', '|', '&', '<', '>', '$', '`', '(', ')')
        private val GIT_CONFIG_ARGUMENTS = listOf(
            "-c", "core.fsmonitor=false", "-c", "core.pager=cat",
            "-c", "pager.diff=false", "-c", "pager.log=false", "-c", "pager.status=false"
        )
        private val BLOCKED_SHELLS = setOf("sh", "bash", "dash", "zsh", "ash", "busybox", "env")
    }
}
