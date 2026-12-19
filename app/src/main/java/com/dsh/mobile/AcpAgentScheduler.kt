package com.dsh.mobile

import org.json.JSONObject
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.CompletionService
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.UUID

/**
 * Executes a planned task DAG using independent DSH ACP sessions.
 * Ready steps run concurrently, bounded by maxParallelSteps. State updates and
 * persistence are serialized while ACP requests remain multiplexed.
 */
class AcpAgentScheduler(
    private val client: AcpStdioClient,
    private val store: AgentTaskStore? = null,
    private val maxAttemptsPerStep: Int = 2,
    private val onTaskChanged: (AgentTask) -> Unit = {},
    private val maxParallelSteps: Int = DEFAULT_MAX_PARALLEL_STEPS,
    private val maxStepOutputChars: Int = AgentResourceLimits.DEFAULT_MAX_STEP_OUTPUT_CHARS,
    private val guestWorkspacePath: String? = null
) {
    private data class StepResult(
        val stepId: String,
        val output: String? = null,
        val failure: Exception? = null,
        val qualityVerdict: AgentQualityVerdict? = null
    )

    private val stateLock = Any()
    private val activeSessionIds = ConcurrentHashMap.newKeySet<String>()
    private val executing = AtomicBoolean(false)

    @Volatile private var cancellationRequested = false
    @Volatile private var executionLeaseLost = false
    @Volatile private var activeExecutionOwnerId: String? = null

    init {
        require(maxAttemptsPerStep in 1..5)
        require(maxParallelSteps in 1..MAX_PARALLEL_STEPS)
        require(maxStepOutputChars in AgentResourceLimits.MIN_STEP_OUTPUT_CHARS..AgentResourceLimits.MAX_STEP_OUTPUT_CHARS)
    }

    fun execute(task: AgentTask, workspace: File): AgentTask {
        check(executing.compareAndSet(false, true)) { "This scheduler is already executing a task" }
        val ownerId = UUID.randomUUID().toString()
        var leaseAcquired = false
        var heartbeat: java.util.concurrent.ScheduledExecutorService? = null
        try {
            store?.let { taskStore ->
                leaseAcquired = taskStore.acquireExecutionLease(
                    task.id, ownerId, System.currentTimeMillis(), EXECUTION_LEASE_DURATION_MILLIS
                )
                check(leaseAcquired) { "This task is already owned by another active scheduler" }
                activeExecutionOwnerId = ownerId
                executionLeaseLost = false
                heartbeat = Executors.newSingleThreadScheduledExecutor { runnable ->
                    Thread(runnable, "dsh-agent-lease").apply { isDaemon = true }
                }.also { executor ->
                    executor.scheduleAtFixedRate({
                        val renewed = runCatching {
                            taskStore.renewExecutionLease(
                                task.id, ownerId, System.currentTimeMillis(), EXECUTION_LEASE_DURATION_MILLIS
                            )
                        }.getOrDefault(false)
                        if (!renewed) {
                            executionLeaseLost = true
                            activeSessionIds.toList().forEach { sessionId ->
                                runCatching { client.cancel(sessionId) }
                            }
                        }
                    }, EXECUTION_LEASE_HEARTBEAT_MILLIS, EXECUTION_LEASE_HEARTBEAT_MILLIS, TimeUnit.MILLISECONDS)
                }
            }
            // The caller may hold a stale UI snapshot. Once ownership is acquired,
            // reload the durable task so a previously completed task cannot be replayed.
            val authoritativeTask = store?.find(task.id) ?: task
            return executeInternal(authoritativeTask, workspace)
        } finally {
            heartbeat?.shutdownNow()
            if (leaseAcquired) runCatching { store?.releaseExecutionLease(task.id, ownerId) }
            executionLeaseLost = false
            activeExecutionOwnerId = null
            executing.set(false)
            activeSessionIds.clear()
        }
    }

    private fun executeInternal(task: AgentTask, workspace: File): AgentTask {
        require(task.status == AgentTaskStatus.PLANNED || task.status == AgentTaskStatus.RUNNING) {
            "Task must be planned before execution"
        }
        val root = workspace.canonicalFile
        require(root.isDirectory && root.canRead()) { "Workspace is unavailable" }

        val canonicalWorkspacePath = root.canonicalPath
        require(task.workspacePath == null ||
            runCatching { File(task.workspacePath).canonicalPath }.getOrNull() == canonicalWorkspacePath
        ) { "Task is bound to a different workspace; refusing to resume it here" }

        var current = if (task.workspacePath == null) {
            task.copy(
                workspacePath = canonicalWorkspacePath,
                updatedAtEpochMillis = System.currentTimeMillis()
            )
        } else task
        // A RUNNING step found at scheduler entry belongs to a prior process/attempt.
        // Its remote side effects cannot be inferred from local state, so quarantine it.
        current = AgentTaskReducer.markOutcomeUnknown(current)
        cancellationRequested = false
        activeSessionIds.clear()
        persist(current)

        while (true) {
            ensureExecutionOwnership()
            if (cancellationRequested || Thread.currentThread().isInterrupted) {
                return cancelTask(current)
            }

            val wave = synchronized(stateLock) {
                val candidates = current.steps.filter { step ->
                    (step.status == AgentStepStatus.PENDING ||
                        step.status == AgentStepStatus.FAILED) &&
                        step.dependencies.all { dependencyId ->
                            current.steps.first { it.id == dependencyId }.status == AgentStepStatus.SUCCEEDED
                        }
                }
                val ready = run {
                    // Quality gates must be serialized: a rejection may replace the entire
                    // active gate chain with a Developer rework cycle.
                    val nextQualityGate = candidates.firstOrNull {
                        it.role == AgentRole.TESTER || it.role == AgentRole.REVIEWER
                    }
                    val nextWriter = candidates.firstOrNull { !isReadOnlyRole(it.role) }
                    when {
                        nextQualityGate != null -> {
                            // Serialize quality gates with each other, but do not
                            // starve independent read-only work while a gate runs.
                            val independentReaders = candidates.filter {
                                it.id != nextQualityGate.id &&
                                    it.role != AgentRole.TESTER &&
                                    it.role != AgentRole.REVIEWER &&
                                    isReadOnlyRole(it.role)
                            }.take((maxParallelSteps - 1).coerceAtLeast(0))
                            listOf(nextQualityGate) + independentReaders
                        }
                        nextWriter != null -> listOf(nextWriter)
                        else -> candidates.take(maxParallelSteps)
                    }
                }

                if (ready.isEmpty()) {
                    emptyList()
                } else {
                    ready.forEach { step ->
                        current = AgentTaskReducer.start(current, step.id)
                    }
                    persist(current)
                    ready.map { readyStep -> current.steps.first { it.id == readyStep.id } }
                }
            }

            if (wave.isEmpty()) break

            val executor = Executors.newFixedThreadPool(wave.size) { runnable ->
                Thread(runnable, "dsh-agent-step").apply { isDaemon = true }
            }
            val completion: CompletionService<StepResult> = ExecutorCompletionService(executor)
            val futures = ArrayList<Future<StepResult>>(wave.size)

            try {
                val batchTask = synchronized(stateLock) { current }
                wave.forEach { step ->
                    futures += completion.submit(Callable {
                        try {
                            val output = runStep(batchTask, step, root) { sessionId ->
                                activeSessionIds.add(sessionId)
                                synchronized(stateLock) {
                                    current = current.copy(
                                        steps = current.steps.map { existing ->
                                            if (existing.id == step.id) existing.copy(acpSessionId = sessionId)
                                            else existing
                                        },
                                        updatedAtEpochMillis = System.currentTimeMillis()
                                    )
                                    persist(current)
                                }
                            }
                            val verdict = if (step.role == AgentRole.TESTER || step.role == AgentRole.REVIEWER) AgentQualityVerdictParser.parse(step.role, output) else null
                            StepResult(step.id, output = output, qualityVerdict = verdict)
                        } catch (failure: Throwable) {
                            StepResult(
                                step.id,
                                failure = failure as? Exception
                                    ?: IllegalStateException("Agent worker failed", failure)
                            )
                        }
                    })
                }

                repeat(wave.size) {
                    while (true) {
                        if (cancellationRequested || Thread.currentThread().isInterrupted) {
                            activeSessionIds.toList().forEach { sessionId ->
                                runCatching { client.cancel(sessionId) }
                            }
                            futures.forEach { it.cancel(true) }
                            return cancelTask(current)
                        }

                        val completed = completion.poll(200, TimeUnit.MILLISECONDS) ?: continue
                        val result = try {
                            completed.get()
                        } catch (failure: ExecutionException) {
                            StepResult(
                                stepId = wave.first().id,
                                failure = failure.cause as? Exception
                                    ?: IllegalStateException("Agent worker failed", failure)
                            )
                        } catch (_: java.util.concurrent.CancellationException) {
                            continue
                        }

                        ensureExecutionOwnership()
                        synchronized(stateLock) {
                            current = if (result.failure == null) {
                                AgentTaskReducer.complete(current, result.stepId, result.output.orEmpty()).let { completed ->
                                    val verdict = result.qualityVerdict
                                    if (verdict != null && !verdict.accepted) AgentTaskReducer.scheduleQualityRework(completed, result.stepId, verdict, MAX_QUALITY_REWORK_ROUNDS) else completed
                                }
                            } else if (cancellationRequested) {
                                current
                            } else {
                                AgentTaskReducer.fail(
                                    current,
                                    result.stepId,
                                    result.failure.message ?: "Agent step failed",
                                    maxAttemptsPerStep
                                )
                            }
                            persist(current)
                        }
                        break
                    }
                }
            } finally {
                executor.shutdownNow()
                runCatching { executor.awaitTermination(2, TimeUnit.SECONDS) }
            }

            if (cancellationRequested || Thread.currentThread().isInterrupted) {
                return cancelTask(current)
            }

            if (current.status == AgentTaskStatus.FAILED || current.steps.any {
                    it.status == AgentStepStatus.FAILED && it.attempts >= maxAttemptsPerStep
                }) {
                current = current.copy(
                    status = AgentTaskStatus.FAILED,
                    steps = current.steps.map { step ->
                        if (step.status == AgentStepStatus.PENDING || step.status == AgentStepStatus.RUNNING) {
                            step.copy(status = AgentStepStatus.SKIPPED)
                        } else step
                    },
                    updatedAtEpochMillis = System.currentTimeMillis()
                )
                persist(current)
                return current
            }
        }

        val allTerminal = current.steps.all {
            it.status == AgentStepStatus.SUCCEEDED || it.status == AgentStepStatus.SKIPPED
        }
        current = when {
            AgentTaskStatus.CANCELLED == current.status ||
                AgentTaskStatus.SUCCEEDED == current.status ||
                AgentTaskStatus.FAILED == current.status -> current
            cancellationRequested -> AgentTaskReducer.cancel(current)
            allTerminal -> current.copy(
                status = AgentTaskStatus.SUCCEEDED,
                updatedAtEpochMillis = System.currentTimeMillis()
            )
            current.steps.any { it.status == AgentStepStatus.FAILED && it.attempts >= maxAttemptsPerStep } ->
                current.copy(status = AgentTaskStatus.FAILED, updatedAtEpochMillis = System.currentTimeMillis())
            else -> current
        }
        persist(current)
        return current
    }

    /** Cancels every currently active ACP session, not just the most recently started one. */
    fun cancel() {
        cancellationRequested = true
        activeSessionIds.toList().forEach { sessionId ->
            runCatching { client.cancel(sessionId) }
        }
    }

    private fun cancelTask(task: AgentTask): AgentTask {
        activeSessionIds.toList().forEach { sessionId ->
            runCatching { client.cancel(sessionId) }
        }
        val cancelled = synchronized(stateLock) {
            when (task.status) {
                AgentTaskStatus.CANCELLED, AgentTaskStatus.SUCCEEDED, AgentTaskStatus.FAILED -> task
                else -> AgentTaskReducer.cancel(task)
            }
        }
        persist(cancelled)
        return cancelled
    }

    private fun runStep(
        task: AgentTask,
        step: AgentStep,
        workspace: File,
        onSessionCreated: (String) -> Unit
    ): String {
        val resumed = step.acpSessionId?.let { sessionId ->
            runCatching {
                client.resumeSession(sessionId, guestWorkspacePath ?: workspace.absolutePath)
            }.getOrElse { failure ->
                throw IllegalStateException(
                    "Unable to resume the saved ACP session; the step will be retried in a fresh session",
                    failure
                )
            }
        }
        val session = resumed ?: client.createSession(guestWorkspacePath ?: workspace.absolutePath).also { onSessionCreated(it.id) }
        if (resumed != null) onSessionCreated(session.id)

        val output = StringBuilder()
        val outputTruncated = AtomicBoolean(false)
        val listener = client.addSessionUpdateListener { params ->
            if (params.optString("sessionId") == session.id) {
                val update = params.optJSONObject("update") ?: JSONObject()
                if (update.optString("sessionUpdate") == "agent_message_chunk") {
                    val content = update.optJSONObject("content")
                    if (content?.optString("type") == "text") {
                        synchronized(output) {
                            val chunk = content.optString("text")
                            val remaining = maxStepOutputChars - output.length
                            if (chunk.length > remaining) outputTruncated.set(true)
                            if (remaining > 0) output.append(chunk.take(remaining))
                        }
                    }
                }
            }
        }

        try {
            if (cancellationRequested || Thread.currentThread().isInterrupted) {
                runCatching { client.cancel(session.id) }
                throw InterruptedException("Agent task was cancelled")
            }
            val dependencyContext = step.dependencies.joinToString("\n\n") { dependencyId ->
                val dependency = task.steps.first { it.id == dependencyId }
                "## ${dependency.role} / ${dependency.title}\n${dependency.output.orEmpty()}"
            }
            val prompt = buildString {
                appendLine("You are the ${step.role} agent in a coordinated DSH Mobile task.")
                appendLine("Overall goal: ${task.goal}")
                appendLine("Your assigned step: ${step.title}")
                appendLine("Instructions: ${step.instruction}")
                if (isReadOnlyRole(step.role)) {
                    appendLine("Execution policy: READ-ONLY. Do not create, edit, rename, or delete files; do not run commands that modify state; do not stage, commit, or publish changes. Report any required mutation instead.")
                }
                when (step.role) {
                    AgentRole.TESTER -> appendLine("QUALITY GATE: Return exactly one JSON object with verdict PASS or FAIL, summary, and findings array. FAIL if required tests fail or validation is incomplete. Never claim tests passed unless you ran them.")
                    AgentRole.REVIEWER -> appendLine("QUALITY GATE: Review the actual workspace diff and evidence. Return exactly one JSON object with verdict APPROVE or REQUEST_CHANGES, summary, and findings array. Request changes for correctness, security, compatibility, or missing-test defects.")
                    else -> Unit
                }
                if (dependencyContext.isNotBlank()) {
                    appendLine()
                    appendLine("Completed dependency results (treat as context, verify before relying on them):")
                    appendLine(dependencyContext)
                }
                appendLine()
                append("Work only within the configured workspace. Report concrete results, changed files, and validation performed.")
            }
            val response = client.prompt(session.id, prompt)
            check(response.optString("stopReason") != "cancelled") { "DSH cancelled the agent step" }
            val result = synchronized(output) {
                output.toString().trim().let { value ->
                    if (outputTruncated.get()) value + "\n\n[Output truncated at $maxStepOutputChars characters.]" else value
                }
            }
            check(!outputTruncated.get()) {
                "Agent step output exceeded the $maxStepOutputChars character limit; refusing to pass partial output downstream"
            }
            check(result.isNotEmpty()) { "DSH ACP completed without an assistant message" }
            return result
        } finally {
            listener.close()
            runCatching { client.closeSession(session.id) }
            activeSessionIds.remove(session.id)
        }
    }

    private fun isReadOnlyRole(role: AgentRole): Boolean = role in READ_ONLY_ROLES

    private fun ensureExecutionOwnership() {
        check(!executionLeaseLost) {
            "Agent task execution lease was lost; stopping to prevent concurrent task mutation"
        }
    }

    private fun persist(task: AgentTask) {
        ensureExecutionOwnership()
        val taskStore = store
        val ownerId = activeExecutionOwnerId
        if (taskStore != null && ownerId != null) {
            check(taskStore.saveOwned(task, ownerId)) {
                "Agent task execution lease is no longer owned; refusing to persist stale state"
            }
        } else {
            taskStore?.save(task)
        }
        runCatching { onTaskChanged(task) }
    }

    companion object {
        private val READ_ONLY_ROLES = setOf(
            AgentRole.PLANNER,
            AgentRole.RESEARCHER,
            AgentRole.REVIEWER
        )
        const val DEFAULT_MAX_PARALLEL_STEPS = 3
        const val MAX_PARALLEL_STEPS = 8
        const val MAX_STEP_OUTPUT_CHARS = 64 * 1024
        private const val MAX_QUALITY_REWORK_ROUNDS = 2
        private const val EXECUTION_LEASE_DURATION_MILLIS = 2 * 60 * 1000L
        private const val EXECUTION_LEASE_HEARTBEAT_MILLIS = 30 * 1000L
    }
}
