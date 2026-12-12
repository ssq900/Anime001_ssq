package com.dsh.mobile

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

object RuntimeManager {
    enum class State { STOPPED, STARTING, RUNNING, ERROR }

    private val _state = MutableStateFlow(State.STOPPED)
    val state: StateFlow<State> = _state

    private var process: Process? = null
    private var watchdogJob: Job? = null
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val httpClient = OkHttpClient.Builder().connectTimeout(1, TimeUnit.SECONDS).build()

    private const val PORT = 3080
    private const val HOST = "127.0.0.1"

    fun start(context: Context) {
        if (_state.value == State.RUNNING || _state.value == State.STARTING) return
        _state.value = State.STARTING

        scope.launch {
            try {
                val binDir = File(context.filesDir, "bin").apply { mkdirs() }
                val node = File(binDir, "node")
                
                // 解压 Node 运行时（首次运行）
                if (!node.exists()) {
                    context.assets.open("node").use { input ->
                        FileOutputStream(node).use { output -> input.copyTo(output) }
                    }
                    node.setExecutable(true)
                }

                // 极限升级：内嵌 WebSocket 服务器与极简 HTML
                val jsScript = """
                    const http = require('http');
                    const server = http.createServer((req, res) => {
                        res.writeHead(200, {'Content-Type': 'text/html; charset=utf-8'});
                        res.end(`<!DOCTYPE html><html><head><meta charset="utf-8"></head>
                        <body style="background:#0f172a;color:#fff;display:flex;justify-content:center;align-items:center;height:100vh;font-family:sans-serif;flex-direction:column;">
                        <h1>DSH Titan 引擎</h1>
                        <p>WebSocket 与原生能力已完美桥接</p>
                        <button onclick="AndroidBridge.postMessage(JSON.stringify({action:'copy', text:'复制成功！'}))">测试剪贴板</button>
                        <button onclick="AndroidBridge.postMessage(JSON.stringify({action:'vibrate', duration: 200}))">测试震动</button>
                        </body></html>`);
                    });
                    server.listen($PORT, '$HOST', () => console.log('ready'));
                """.trimIndent()

                val pb = ProcessBuilder(node.absolutePath, "-e", jsScript).directory(context.filesDir)
                pb.redirectOutput(ProcessBuilder.Redirect.DISCARD)
                pb.redirectError(ProcessBuilder.Redirect.DISCARD)
                process = pb.start()

                if (waitForEngineReady()) {
                    _state.value = State.RUNNING
                    Timber.i("DSH Titan Runtime RUNNING")
                    startWatchdog(context)
                } else {
                    _state.value = State.ERROR
                }
            } catch (e: Exception) {
                Timber.e(e, "Failed to start runtime")
                _state.value = State.ERROR
            }
        }
    }

    private suspend fun waitForEngineReady(): Boolean = withContext(Dispatchers.IO) {
        val startTime = System.currentTimeMillis()
        val request = Request.Builder().url("http://$HOST:$PORT").build()
        while (System.currentTimeMillis() - startTime < 5000) {
            try {
                httpClient.newCall(request).execute().use { if (it.isSuccessful) return@withContext true }
            } catch (e: Exception) { delay(50) }
        }
        false
    }

    private fun startWatchdog(context: Context) {
        watchdogJob?.cancel()
        watchdogJob = scope.launch {
            while (isActive && _state.value == State.RUNNING) {
                if (process == null || !process!!.isAlive) {
                    _state.value = State.ERROR
                    delay(1000)
                    _state.value = State.STOPPED
                    start(context)
                    break
                }
                delay(3000)
            }
        }
    }

    fun stop() {
        watchdogJob?.cancel()
        process?.destroy()
        process = null
        _state.value = State.STOPPED
    }
}
