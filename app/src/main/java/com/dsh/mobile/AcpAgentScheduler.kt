package com.dsh.mobile

import org.json.JSONObject
import java.io.File

/**
 * Executes a planned task DAG as independent DSH ACP sessions.
 *
 * Each step receives only its declared dependency outputs. This keeps role prompts and
 * session histories isolated while using the exact model catalog configured by DSH.
 */
class AcpAgentScheduler(
    private val client: AcpStdioClient,
    private val store: AgentTaskStore? = null,
    private val maxAttemptsPerStep: Int = 2,
    private val onTaskChanged: (AgentTask) -> Unit = {}
) {
    @Volatile private var activeSessionId: String? = null
    @Volatile private var cancellationRequested = false
    init { require(maxAttemptsPerStep in 1..5) }

    fun execute(task: AgentTask, workspace: File): AgentTask {
        require(task.status == AgentTaskStatus.PLANNED || task.status == AgentTaskStatus.RUNNING) {
            "Task must be planned before execution"
        }
        val root = workspace.canonicalFile
        require(root.isDirectory && root.canRead()) { "Workspace is unavailable" }
        var current = task
        cancellationRequested = false
        persist(current)

        while (current.steps.any { it.status == AgentStepStatus.PENDING || it.status == AgentStepStatus.FAILED || it.status == AgentStepStatus.RUNNING }) {
            if (cancellationRequested || Thread.currentThread().isInterrupted) {
                current = AgentTaskReducer.cancel(current)
                persist(current)
                return current
            }
            val ready = current.steps.firstOrNull { step ->
                (step.status == AgentStepStatus.PENDING || step.status == AgentStepStatus.FAILED || step.status == AgentStepStatus.RUNNING) &&
                    step.dependencies.all { dependency ->
                        current.steps.first { it.id == dependency }.status == AgentStepStatus.SUCCEEDED
                    }
            } ?: break

            if (ready.status != AgentStepStatus.RUNNING) {
                current = AgentTaskReducer.start(current, ready.id)
                persist(current)
            }
            try {
                val output = runStep(current, ready, root) { sessionId ->
                    current = current.copy(
                        steps = current.steps.map { step ->
                            if (step.id == ready.id) step.copy(acpSessionId = sessionId) else step
                        },
                        updatedAtEpochMillis = System.currentTimeMillis()
                    )
                    persist(current)
                }
                current = AgentTaskReducer.complete(current, ready.id, output)
            } catch (failure: Exception) {
                if (cancellationRequested || Thread.currentThread().isInterrupted) {
                    current = AgentTaskReducer.cancel(current)
                    persist(current)
                    return current
                }
                current = AgentTaskReducer.fail(
                    current,
                    ready.id,
                    failure.message ?: "Agent step failed",
                    maxAttemptsPerStep
                )
            }
            persist(current)
            if (current.status == AgentTaskStatus.FAILED) return current
        }

        val allTerminal = current.steps.all {
            it.status == AgentStepStatus.SUCCEEDED || it.status == AgentStepStatus.SKIPPED
        }
        if (allTerminal) {
            current = current.copy(status = AgentTaskStatus.SUCCEEDED, updatedAtEpochMillis = System.currentTimeMillis())
        } else if (current.steps.any { it.status == AgentStepStatus.FAILED && it.attempts >= maxAttemptsPerStep }) {
            current = current.copy(status = AgentTaskStatus.FAILED, updatedAtEpochMillis = System.currentTimeMillis())
        }
        persist(current)
        return current
    }

    fun cancel() {
        cancellationRequested = true
        activeSessionId?.let { sessionId -> runCatching { client.cancel(sessionId) } }
    }

    private fun runStep(
        task: AgentTask,
        step: AgentStep,
        workspace: File,
        onSessionCreated: (String) -> Unit
    ): String {
        val resumed = step.acpSessionId?.let { runCatching { client.resumeSession(it, workspace.absolutePath) }.getOrNull() }
        val session = resumed ?: client.createSession(workspace.absolutePath).also { onSessionCreated(it.id) }
        activeSessionId = session.id
        val output = StringBuilder()
        val listener = client.addSessionUpdateListener { params ->
            if (params.optString("sessionId") == session.id) {
                val update = params.optJSONObject("update") ?: JSONObject()
                if (update.optString("sessionUpdate") == "agent_message_chunk") {
                    val content = update.optJSONObject("content")
                    if (content?.optString("type") == "text") {
                        output.append(content.optString("text"))
                    }
                }
            }
        }
        try {
            val dependencyContext = step.dependencies.joinToString("\n\n") { dependencyId ->
                val dependency = task.steps.first { it.id == dependencyId }
                "## ${dependency.role} / ${dependency.title}\n${dependency.output.orEmpty()}"
            }
            val prompt = buildString {
                appendLine("You are the ${step.role} agent in a coordinated DSH Mobile task.")
                appendLine("Overall goal: ${task.goal}")
                appendLine("Your assigned step: ${step.title}")
                appendLine("Instructions: ${step.instruction}")
                if (dependencyContext.isNotBlank()) {
                    appendLine()
                    appendLine("Completed dependency results (treat as context, verify before relying on them):")
                    appendLine(dependencyContext)
                }
                appendLine()
                append("Work only within the configured workspace. Report concrete results, changed files, and validation performed.")
            }
            val response = client.prompt(session.id, prompt)
            val stopReason = response.optString("stopReason")
            check(stopReason != "cancelled") { "DSH cancelled the agent step" }
            val result = output.toString().trim()
            check(result.isNotEmpty()) { "DSH ACP completed without an assistant message" }
            return result
        } finally {
            listener.close()
            runCatching { client.closeSession(session.id) }
            if (activeSessionId == session.id) activeSessionId = null
        }
    }

    private fun persist(task: AgentTask) {
        store?.save(task)
        runCatching { onTaskChanged(task) }
    }
}
