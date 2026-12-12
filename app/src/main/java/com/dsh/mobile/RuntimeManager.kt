package com.dsh.mobile

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.FileOutputStream

object RuntimeManager {
    enum class State { STOPPED, STARTING, RUNNING, ERROR }

    private val _state = MutableStateFlow(State.STOPPED)
    val state: StateFlow<State> = _state

    private var process: Process? = null
    private var watchdogJob: Job? = null
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private const val PORT = 3080
    private const val HOST = "127.0.0.1"

    fun start(context: Context) {
        if (_state.value == State.RUNNING || _state.value == State.STARTING) return
        _state.value = State.STARTING

        scope.launch {
            try {
                // 1. 动态解压 Node 到私有目录（API 24+ filesDir 保证可执行）
                val binDir = File(context.filesDir, "bin").apply { mkdirs() }
                val node = File(binDir, "node")
                if (!node.exists()) {
                    context.assets.open("node").use { input ->
                        FileOutputStream(node).use { output -> input.copyTo(output) }
                    }
                    node.setExecutable(true)
                }

                // 2. 启动 Node 进程 (强制绑定 127.0.0.1)
                val js = "require('http').createServer((q,r)=>{r.writeHead(200,{'Content-Type':'text/html;charset=utf-8'});r.end('<h1>DSH Supervisor Active</h1>')}).listen($PORT, '$HOST')"
                val pb = ProcessBuilder(node.absolutePath, "--max-old-space-size=512", "-e", js)
                    .directory(context.filesDir)
                pb.redirectOutput(ProcessBuilder.Redirect.DISCARD)
                pb.redirectError(ProcessBuilder.Redirect.DISCARD)
                
                process = pb.start()
                
                // 3. 等待端口就绪（微秒级重试）
                if (waitForPort()) {
                    _state.value = State.RUNNING
                    startWatchdog(context)
                } else {
                    _state.value = State.ERROR
                }
            } catch (e: Exception) {
                _state.value = State.ERROR
            }
        }
    }

    private suspend fun waitForPort(): Boolean = withContext(Dispatchers.IO) {
        var success = false
        val startTime = System.currentTimeMillis()
        while (!success && System.currentTimeMillis() - startTime < 5000) {
            try {
                java.net.Socket(HOST, PORT).close()
                success = true
            } catch (e: Exception) {
                delay(10)
            }
        }
        success
    }

    private fun startWatchdog(context: Context) {
        watchdogJob?.cancel()
        watchdogJob = scope.launch {
            while (isActive && _state.value == State.RUNNING) {
                if (process == null || !process!!.isAlive) {
                    _state.value = State.ERROR
                    // 延迟 1 秒后尝试重启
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
