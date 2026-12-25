package com.dsh.mobile

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * ACP v1 client for a DSH process whose stdin/stdout are dedicated to NDJSON.
 *
 * The process must be started from a verified runtime manifest. Never merge stderr
 * into stdout: a single log line would corrupt the JSON-RPC stream.
 */
class AcpStdioClient(
    private val process: Process,
    private val onSessionUpdate: (JSONObject) -> Unit = {},
    private val onPermissionRequest: (JSONObject) -> String = { "reject-once" },
    private val onStderr: (String) -> Unit = {},
    private val onClosed: (Int?) -> Unit = {}
) : ManagedRuntimeProcess, AcpGateway {
    data class Session(val id: String, val configOptions: JSONArray)

    private val ids = AtomicLong(1)
    private val pending = ConcurrentHashMap<Long, CompletableFuture<JSONObject>>()
    private val writeLock = Any()
    private val output = BufferedOutputStream(process.outputStream)
    @Volatile private var closed = false
    @Volatile private var terminalFailure: Throwable? = null
    private val sessionUpdateListeners = CopyOnWriteArrayList<(JSONObject) -> Unit>().apply { add(onSessionUpdate) }
    private val permissionExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "dsh-acp-permissions").apply { isDaemon = true }
    }
    @Volatile private var permissionRequestHandler: (JSONObject) -> String = onPermissionRequest

    override val isAlive: Boolean get() = !closed && process.isAlive

    private val stdoutThread = Thread({ readProtocol(process.inputStream) }, "dsh-acp-stdout").apply {
        isDaemon = true
        start()
    }
    private val stderrThread = Thread({ drainStderr(process.errorStream) }, "dsh-acp-stderr").apply {
        isDaemon = true
        start()
    }
    private val exitThread = Thread({
        val exit = runCatching { process.waitFor() }.getOrNull()
        failAll(IllegalStateException("DSH ACP process exited (code=$exit)"))
        runCatching { onClosed(exit) }
    }, "dsh-acp-exit").apply {
        isDaemon = true
        start()
    }

    @Synchronized
    fun initialize(clientName: String = "dsh-mobile", clientVersion: String = "1.0"): JSONObject =
        request("initialize", JSONObject()
            .put("protocolVersion", 1)
            .put("clientInfo", JSONObject().put("name", clientName).put("version", clientVersion))
            .put("clientCapabilities", JSONObject()))

    overridefun createSession(absoluteWorkspace: String, timeout: Long = DEFAULT_REQUEST_TIMEOUT_SECONDS): Session {
        require(absoluteWorkspace.startsWith("/")) { "ACP workspace must be an absolute path" }
        val result = request("session/new", JSONObject()
            .put("cwd", absoluteWorkspace)
            .put("mcpServers", JSONArray()), timeout)
        val sessionId = result.optString("sessionId")
        require(sessionId.isNotBlank()) { "DSH ACP returned an empty session id" }
        return Session(sessionId, result.optJSONArray("configOptions") ?: JSONArray())
    }

    overridefun resumeSession(
        sessionId: String,
        absoluteWorkspace: String,
        timeout: Long = DEFAULT_REQUEST_TIMEOUT_SECONDS
    ): Session {
        require(sessionId.isNotBlank() && absoluteWorkspace.startsWith("/"))
        val result = request("session/resume", JSONObject()
            .put("sessionId", sessionId)
            .put("cwd", absoluteWorkspace)
            .put("mcpServers", JSONArray()), timeout)
        return Session(sessionId, result.optJSONArray("configOptions") ?: JSONArray())
    }

    fun listSessions(
        cursor: String? = null,
        absoluteWorkspace: String? = null,
        timeout: Long = DEFAULT_REQUEST_TIMEOUT_SECONDS
    ): JSONObject {
        val params = JSONObject()
        if (cursor != null) params.put("cursor", cursor)
        if (absoluteWorkspace != null) {
            require(absoluteWorkspace.startsWith("/"))
            params.put("cwd", absoluteWorkspace)
        }
        return request("session/list", params, timeout)
    }

    overridefun prompt(
        sessionId: String,
        text: String,
        timeout: Long = DEFAULT_PROMPT_TIMEOUT_SECONDS
    ): JSONObject {
        require(sessionId.isNotBlank() && text.isNotBlank())
        val content = JSONArray().put(JSONObject().put("type", "text").put("text", text))
        return request("session/prompt", JSONObject()
            .put("sessionId", sessionId)
            .put("prompt", content), timeout)
    }

    overridefun cancel(sessionId: String) {
        require(sessionId.isNotBlank())
        notify("session/cancel", JSONObject().put("sessionId", sessionId))
    }

    overridefun setConfigOption(sessionId: String, configId: String, value: String): JSONObject {
        require(sessionId.isNotBlank() && configId.isNotBlank())
        require(value.isNotEmpty() || configId == "reasoning_effort") {
            "Only reasoning_effort may use the empty provider-default value"
        }
        return request("session/set_config_option", JSONObject()
            .put("sessionId", sessionId)
            .put("configId", configId)
            .put("value", value))
    }

    overridefun closeSession(sessionId: String): JSONObject {
        require(sessionId.isNotBlank())
        return request("session/close", JSONObject().put("sessionId", sessionId))
    }

    fun request(
        method: String,
        params: JSONObject = JSONObject(),
        timeoutSeconds: Long = DEFAULT_REQUEST_TIMEOUT_SECONDS
    ): JSONObject {
        check(!closed) { "ACP transport is closed" }
        require(method.isNotBlank() && method.length <= 256)
        require(timeoutSeconds in 1..MAX_REQUEST_TIMEOUT_SECONDS)
        val id = ids.getAndIncrement()
        val future = CompletableFuture<JSONObject>()
        check(pending.putIfAbsent(id, future) == null)
        try {
            writeFrame(JSONObject()
                .put("jsonrpc", "2.0")
                .put("id", id)
                .put("method", method)
                .put("params", params))
            return future.get(timeoutSeconds, TimeUnit.SECONDS)
        } catch (failure: TimeoutException) {
            throw IllegalStateException("ACP request timed out: $method", failure)
        } catch (failure: ExecutionException) {
            throw IllegalStateException("ACP request failed: $method", failure.cause ?: failure)
        } finally {
            pending.remove(id)
        }
    }

    fun notify(method: String, params: JSONObject = JSONObject()) {
        check(!closed) { "ACP transport is closed" }
        require(method.isNotBlank() && method.length <= 256)
        writeFrame(JSONObject().put("jsonrpc", "2.0").put("method", method).put("params", params))
    }

    private fun writeFrame(frame: JSONObject) {
        val bytes = (frame.toString() + "\n").toByteArray(StandardCharsets.UTF_8)
        require(bytes.size <= MAX_FRAME_BYTES) { "ACP frame exceeds the size limit" }
        synchronized(writeLock) {
            check(!closed) { "ACP transport is closed" }
            output.write(bytes)
            output.flush()
        }
    }

    private fun readProtocol(input: InputStream) {
        try {
            while (!closed) {
                val line = readBoundedLine(input) ?: break
                if (line.isBlank()) continue
                val message = AcpJsonRpcCodec.decode(line)
                when (message) {
                    is AcpInboundMessage.Response -> {
                        val numericId = (message.id as? Number)?.toLong()
                        if (numericId != null) {
                            val future = pending[numericId] ?: continue
                            if (message.error != null) {
                                future.completeExceptionally(IllegalStateException(
                                    "ACP ${message.error.code}: ${message.error.message}"))
                            } else {
                                future.complete(message.result ?: JSONObject())
                            }
                        }
                    }
                    is AcpInboundMessage.Notification -> dispatchNotification(message.method, message.params)
                    is AcpInboundMessage.Request -> permissionExecutor.execute {
                        runCatching { dispatchRequest(message.id, message.method, message.params) }
                    }
                }
            }
            if (!closed) failAll(IllegalStateException("DSH ACP stdout closed"))
        } catch (failure: Throwable) {
            if (!closed) failAll(failure)
        }
    }

    overridefun addSessionUpdateListener(listener: (JSONObject) -> Unit): Closeable {
        sessionUpdateListeners.add(listener)
        return Closeable { sessionUpdateListeners.remove(listener) }
    }

    fun setPermissionRequestHandler(handler: (JSONObject) -> String) {
        permissionRequestHandler = handler
    }

    private fun dispatchNotification(method: String, params: JSONObject) {
        when (method) {
            "session/update" -> sessionUpdateListeners.forEach { listener -> runCatching { listener(params) } }
            else -> Unit // Unknown extension notifications are intentionally ignored.
        }
    }

    private fun dispatchRequest(id: Any, method: String, params: JSONObject) {
        val response = JSONObject().put("jsonrpc", "2.0").put("id", id)
        try {
            when (method) {
                "session/request_permission" -> {
                    val selected = runCatching { permissionRequestHandler(params) }.getOrDefault("reject-once")
                    val allowed = params.optJSONArray("options") ?: JSONArray()
                    val optionExists = (0 until allowed.length()).any {
                        allowed.optJSONObject(it)?.optString("optionId") == selected
                    }
                    val outcome = if (optionExists) {
                        JSONObject().put("outcome", "selected").put("optionId", selected)
                    } else {
                        JSONObject().put("outcome", "selected").put("optionId", "reject-once")
                    }
                    response.put("result", JSONObject().put("outcome", outcome))
                }
                else -> response.put("error", JSONObject()
                    .put("code", -32601)
                    .put("message", "Method not supported by DSH Mobile"))
            }
        } catch (failure: Throwable) {
            response.put("error", JSONObject().put("code", -32603)
                .put("message", failure.message ?: "Permission handler failed"))
        }
        writeFrame(response)
    }

    private fun drainStderr(input: InputStream) {
        runCatching {
            input.bufferedReader(StandardCharsets.UTF_8).useLines { lines ->
                lines.forEach { line -> runCatching { onStderr(line.take(MAX_LOG_LINE_CHARS)) } }
            }
        }
    }

    private fun readBoundedLine(input: InputStream): String? {
        val bytes = java.io.ByteArrayOutputStream()
        while (true) {
            val value = input.read()
            if (value < 0) return if (bytes.size() == 0) null else
                bytes.toString(StandardCharsets.UTF_8.name())
            if (value == 10) return bytes.toString(StandardCharsets.UTF_8.name()).removeSuffix("\r")
            require(bytes.size() < MAX_FRAME_BYTES) { "ACP frame exceeds the size limit" }
            bytes.write(value)
        }
    }

    private fun failAll(failure: Throwable) {
        terminalFailure = failure
        closed = true
        pending.values.forEach { it.completeExceptionally(failure) }
        pending.clear()
        runCatching { output.close() }
        permissionExecutor.shutdownNow()
        if (process.isAlive) {
            process.destroy()
            Thread({
                runCatching {
                    if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly()
                }
            }, "dsh-acp-reaper").apply { isDaemon = true; start() }
        }
    }

    override fun close() {
        val wasClosed = closed
        closed = true
        runCatching { output.close() }
        permissionExecutor.shutdownNow()
        if (process.isAlive) {
            process.destroy()
            if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly()
        }
        if (!wasClosed) {
            val failure = terminalFailure ?: IllegalStateException("ACP transport closed")
            pending.values.forEach { it.completeExceptionally(failure) }
            pending.clear()
        }
    }

    companion object {
        const val DEFAULT_REQUEST_TIMEOUT_SECONDS = 30L
        const val DEFAULT_PROMPT_TIMEOUT_SECONDS = 30L * 60L
        const val MAX_REQUEST_TIMEOUT_SECONDS = 60L * 60L
        const val MAX_FRAME_BYTES = 1024 * 1024
        private const val MAX_LOG_LINE_CHARS = 8 * 1024
    }
}
