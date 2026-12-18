package com.dsh.mobile

import java.io.Closeable
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

interface ManagedRuntimeProcess : Closeable {
    val isAlive: Boolean
}

enum class RuntimeLifecycleState {
    STOPPED, STARTING, RUNNING, RESTARTING, STOPPING, FAILED
}

/**
 * Owns the lifetime of one local DSH process.
 *
 * It detects unexpected exits, retries with bounded exponential backoff, and makes
 * explicit stop terminal (no restart loop). The factory must create a fresh process
 * from a verified runtime manifest on every attempt.
 */
class RuntimeLifecycleSupervisor(
    private val processFactory: () -> ManagedRuntimeProcess,
    private val onStateChanged: (RuntimeLifecycleState, String?) -> Unit = { _, _ -> },
    private val scheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "dsh-runtime-supervisor").apply { isDaemon = true }
    },
    private val healthIntervalMillis: Long = DEFAULT_HEALTH_INTERVAL_MILLIS,
    private val maxRestartAttempts: Int = DEFAULT_MAX_RESTART_ATTEMPTS
) : Closeable {
    @Volatile private var state = RuntimeLifecycleState.STOPPED
    @Volatile private var process: ManagedRuntimeProcess? = null
    @Volatile private var explicitlyStopped = true
    @Volatile private var restartAttempts = 0

    init {
        require(healthIntervalMillis in 250..60_000)
        require(maxRestartAttempts in 0..10)
    }

    @Synchronized
    fun start() {
        check(!scheduler.isShutdown) { "Runtime supervisor has been closed" }
        check(state == RuntimeLifecycleState.STOPPED || state == RuntimeLifecycleState.FAILED) {
            "Runtime is already active"
        }
        explicitlyStopped = false
        restartAttempts = 0
        launch(restarting = false)
    }

    @Synchronized
    fun stop() {
        explicitlyStopped = true
        transition(RuntimeLifecycleState.STOPPING)
        runCatching { process?.close() }
        process = null
        transition(RuntimeLifecycleState.STOPPED)
    }

    fun currentState(): RuntimeLifecycleState = state

    @Synchronized
    private fun launch(restarting: Boolean) {
        if (explicitlyStopped || scheduler.isShutdown) return
        transition(if (restarting) RuntimeLifecycleState.RESTARTING else RuntimeLifecycleState.STARTING)
        try {
            val child = processFactory()
            check(child.isAlive) { "Runtime process exited immediately after launch" }
            process = child
            transition(RuntimeLifecycleState.RUNNING)
            scheduleHealthCheck()
        } catch (failure: Throwable) {
            handleUnexpectedExit(failure.message ?: "Runtime process failed to start")
        }
    }

    private fun scheduleHealthCheck() {
        if (scheduler.isShutdown || explicitlyStopped) return
        scheduler.schedule({
            val child = process
            if (explicitlyStopped) return@schedule
            if (child == null || !runCatching { child.isAlive }.getOrDefault(false)) {
                handleUnexpectedExit("Runtime process is no longer alive")
            } else {
                scheduleHealthCheck()
            }
        }, healthIntervalMillis, TimeUnit.MILLISECONDS)
    }

    @Synchronized
    private fun handleUnexpectedExit(reason: String) {
        if (explicitlyStopped || scheduler.isShutdown) return
        runCatching { process?.close() }
        process = null
        if (restartAttempts >= maxRestartAttempts) {
            transition(RuntimeLifecycleState.FAILED, reason)
            return
        }
        val attempt = ++restartAttempts
        val delay = (BASE_RESTART_DELAY_MILLIS shl (attempt - 1)).coerceAtMost(MAX_RESTART_DELAY_MILLIS)
        transition(RuntimeLifecycleState.RESTARTING, "$reason; retry $attempt/$maxRestartAttempts in ${delay}ms")
        scheduler.schedule({ launch(restarting = true) }, delay, TimeUnit.MILLISECONDS)
    }

    private fun transition(next: RuntimeLifecycleState, detail: String? = null) {
        state = next
        runCatching { onStateChanged(next, detail) }
    }

    override fun close() {
        stop()
        scheduler.shutdownNow()
    }

    companion object {
        const val DEFAULT_HEALTH_INTERVAL_MILLIS = 2_000L
        const val DEFAULT_MAX_RESTART_ATTEMPTS = 3
        private const val BASE_RESTART_DELAY_MILLIS = 1_000L
        private const val MAX_RESTART_DELAY_MILLIS = 30_000L
    }
}
