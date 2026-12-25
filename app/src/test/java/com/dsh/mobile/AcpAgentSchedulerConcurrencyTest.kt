package com.dsh.mobile

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class AcpAgentSchedulerConcurrencyTest {
    @Test
    fun independentDagStepsIssueOverlappingAcpPrompts() {
        val process = FakeAcpProcess()
        val client = AcpStdioClient(process)
        val workspace = Files.createTempDirectory("dsh-agent-parallel").toFile()
        try {
            val steps = listOf(
                AgentStep(id = "research", role = AgentRole.RESEARCHER, title = "Research", instruction = "Research the task"),
                AgentStep(id = "inspect", role = AgentRole.RESEARCHER, title = "Inspect", instruction = "Inspect the workspace"),
                AgentStep(id = "implement", role = AgentRole.DEVELOPER, title = "Implement", instruction = "Implement after both prerequisites", dependencies = listOf("research", "inspect"))
            )
            val task = AgentTaskReducer.plan(AgentTask(goal = "Exercise concurrent scheduling"), steps)

            val result = AcpAgentScheduler(client, maxParallelSteps = 2).execute(task, workspace)

            assertEquals("Task did not complete: ${result.steps.joinToString { "${it.id}=${it.status} (${it.error})" }}", AgentTaskStatus.SUCCEEDED, result.status)
            assertEquals(workspace.canonicalPath, result.workspacePath)
            assertEquals(2, process.maxConcurrentPrompts.get())
            assertEquals(AgentStepStatus.SUCCEEDED, result.steps.first { it.id == "implement" }.status)
        } finally {
            client.close()
            workspace.deleteRecursively()
        }
    }

    @Test
    fun refusesToResumeTaskInDifferentWorkspace() {
        val process = FakeAcpProcess()
        val client = AcpStdioClient(process)
        val workspace = Files.createTempDirectory("dsh-agent-workspace-binding").toFile()
        try {
            val task = AgentTaskReducer.plan(
                AgentTask(goal = "Do not cross workspace boundaries", workspacePath = workspace.canonicalPath + "-other"),
                listOf(AgentStep(role = AgentRole.GENERAL, title = "Inspect", instruction = "Inspect"))
            )
            val result = runCatching {
                AcpAgentScheduler(client).execute(task, workspace)
            }
            assertEquals(true, result.isFailure)
            assertEquals(0, process.maxConcurrentPrompts.get())
        } finally {
            client.close()
            workspace.deleteRecursively()
        }
    }

    private class FakeAcpProcess : Process() {
        private data class Prompt(val id: Long, val sessionId: String)

        private val appToServer = PipedOutputStream()
        private val serverInput = PipedInputStream(appToServer, 64 * 1024)
        private val serverToApp = PipedOutputStream()
        private val appInput = PipedInputStream(serverToApp, 64 * 1024)
        private val alive = AtomicBoolean(true)
        private val terminated = CountDownLatch(1)
        private val sessionCounter = AtomicInteger()
        private val activePrompts = AtomicInteger()
        val maxConcurrentPrompts = AtomicInteger()
        private val promptLock = Any()
        private val prompts = CopyOnWriteArrayList<Prompt>()
        private val answered = HashSet<Long>()

        init {
            Thread({
                try {
                    val reader = serverInput.bufferedReader(Charsets.UTF_8)
                    while (alive.get()) {
                        val line = reader.readLine() ?: break
                        handle(JSONObject(line))
                    }
                } catch (_: Exception) {
                    // Closing the fake process ends the protocol reader.
                }
            }, "fake-acp-server").apply { isDaemon = true; start() }
        }

        override fun getOutputStream() = appToServer
        override fun getInputStream() = appInput
        override fun getErrorStream() = ByteArrayInputStream(ByteArray(0))

        private fun handle(message: JSONObject) {
            val method = message.optString("method")
            val id = message.opt("id") as? Number
            val params = message.optJSONObject("params") ?: JSONObject()
            when (method) {
                "session/new" -> {
                    val sessionId = "session-${sessionCounter.incrementAndGet()}"
                    send(JSONObject().put("jsonrpc", "2.0").put("id", id).put(
                        "result", JSONObject().put("sessionId", sessionId).put("configOptions", org.json.JSONArray())
                    ))
                }
                "session/prompt" -> {
                    val sessionId = params.optString("sessionId")
                    val requestId = id?.toLong() ?: return
                    val active = activePrompts.incrementAndGet()
                    maxConcurrentPrompts.updateAndGet { previous -> maxOf(previous, active) }
                    prompts += Prompt(requestId, sessionId)
                    synchronized(promptLock) {
                        if (prompts.size >= 2) respondToPendingPrompts()
                    }
                    if (prompts.size == 1) {
                        Thread({
                            try { Thread.sleep(1200) } catch (_: InterruptedException) { }
                            synchronized(promptLock) { respondToPendingPrompts() }
                        }, "fake-acp-prompt-timeout").apply { isDaemon = true; start() }
                    }
                }
                "session/close" -> send(JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", JSONObject()))
                "session/cancel" -> Unit
                else -> if (id != null) send(JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", JSONObject()))
            }
        }

        private fun respondToPendingPrompts() {
            prompts.forEach { prompt ->
                if (answered.add(prompt.id)) {
                    send(JSONObject()
                        .put("jsonrpc", "2.0")
                        .put("method", "session/update")
                        .put("params", JSONObject()
                            .put("sessionId", prompt.sessionId)
                            .put("update", JSONObject()
                                .put("sessionUpdate", "agent_message_chunk")
                                .put("content", JSONObject().put("type", "text").put("text", "completed-${prompt.sessionId}")))))
                    send(JSONObject()
                        .put("jsonrpc", "2.0")
                        .put("id", prompt.id)
                        .put("result", JSONObject().put("stopReason", "end_turn")))
                    activePrompts.decrementAndGet()
                }
            }
        }

        private fun send(message: JSONObject) {
            synchronized(serverToApp) {
                serverToApp.write((message.toString() + "\n").toByteArray(Charsets.UTF_8))
                serverToApp.flush()
            }
        }

        override fun waitFor(): Int {
            terminated.await()
            return 0
        }

        override fun exitValue(): Int {
            if (alive.get()) throw IllegalThreadStateException("Process is still running")
            return 0
        }

        override fun destroy() {
            if (alive.compareAndSet(true, false)) {
                terminated.countDown()
                runCatching { appToServer.close() }
                runCatching { serverInput.close() }
                runCatching { serverToApp.close() }
                runCatching { appInput.close() }
            }
        }

        override fun destroyForcibly(): Process {
            destroy()
            return this
        }
    }
}
