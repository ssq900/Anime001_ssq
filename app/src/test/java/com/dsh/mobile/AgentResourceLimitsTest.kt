package com.dsh.mobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AgentResourceLimitsTest {
    @Test fun defaultsAreSafe() {
        val limits = AgentResourceLimits()
        assertEquals(64 * 1024, limits.maxStepOutputChars)
        assertEquals(1024 * 1024, limits.maxTaskPayloadBytes)
    }
    @Test fun rejectsOutOfRangeValues() {
        assertTrue(runCatching { AgentResourceLimits(maxStepOutputChars = 1024) }.isFailure)
        assertTrue(runCatching { AgentResourceLimits(maxStepOutputChars = 2 * 1024 * 1024) }.isFailure)
        assertTrue(runCatching { AgentResourceLimits(maxTaskPayloadBytes = 512 * 1024) }.isFailure)
        assertTrue(runCatching { AgentResourceLimits(maxTaskPayloadBytes = 32 * 1024 * 1024) }.isFailure)
    }
    @Test fun recoveryRequiresSameWorkspaceAndRunnableSteps() {
        val workspace = createTempDir(prefix = "dsh-workspace-")
        try {
            val task = AgentTask(goal = "continue", status = AgentTaskStatus.RUNNING,
                workspacePath = workspace.canonicalPath,
                steps = listOf(AgentStep(role = AgentRole.DEVELOPER, title = "unfinished",
                    instruction = "continue", status = AgentStepStatus.RUNNING, attempts = 1)))
            // A RUNNING step may have completed external side effects before process death.
            // It must be reconciled, not blindly resumed.
            assertFalse(AgentTaskRecoveryPolicy.canResume(task, workspace))
            assertFalse(AgentTaskRecoveryPolicy.canResume(task, File(workspace.parentFile, "other")))
            val safelyPending = task.copy(steps = task.steps.map { it.copy(status = AgentStepStatus.PENDING) })
            assertTrue(AgentTaskRecoveryPolicy.canResume(safelyPending, workspace))
            assertFalse(AgentTaskRecoveryPolicy.canResume(task.copy(workspacePath = null), workspace))
            assertFalse(AgentTaskRecoveryPolicy.canResume(task.copy(status = AgentTaskStatus.SUCCEEDED), workspace))
        } finally { workspace.deleteRecursively() }
    }
}
