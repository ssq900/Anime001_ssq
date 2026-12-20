package com.dsh.mobile

import org.junit.Assert.*
import org.junit.Test

class AgentOrchestrationTest {
    @Test fun activeExecutionLeaseCannotBeStolen() {
        assertFalse(AgentExecutionLeasePolicy.canAcquire("owner-a", 20_000L, "owner-b", 10_000L))
    }

    @Test fun expiredExecutionLeaseCanBeReclaimed() {
        assertTrue(AgentExecutionLeasePolicy.canAcquire("owner-a", 9_999L, "owner-b", 10_000L))
    }

    @Test fun currentOwnerCanReacquireItsLease() {
        assertTrue(AgentExecutionLeasePolicy.canAcquire("owner-a", 20_000L, "owner-a", 10_000L))
    }

    @Test fun missingExecutionLeaseCanBeClaimed() {
        assertTrue(AgentExecutionLeasePolicy.canAcquire(null, null, "owner-a", 10_000L))
    }


    @Test fun interruptedRunningStepBecomesOutcomeUnknownAndIsNotAutomaticallyResumable() {
        val step = AgentStep(id = "write", role = AgentRole.DEVELOPER, title = "Write", instruction = "Modify files")
        var task = AgentTaskReducer.plan(
            AgentTask(goal = "Recover safely", workspacePath = java.io.File(".").canonicalPath),
            listOf(step)
        )
        task = AgentTaskReducer.start(task, "write")
        val executionId = task.steps.single().executionId
        assertNotNull(executionId)
        task = AgentTaskReducer.markOutcomeUnknown(task)
        assertEquals(AgentStepStatus.OUTCOME_UNKNOWN, task.steps.single().status)
        assertEquals(executionId, task.steps.single().executionId)
        assertFalse(AgentTaskRecoveryPolicy.canResume(task, java.io.File(".").canonicalFile))
    }

    @Test fun ambiguousStepRequiresExplicitAcknowledgementBeforeRetry() {
        var task = AgentTaskReducer.plan(
            AgentTask(goal = "Avoid duplicate writes"),
            listOf(AgentStep(id = "write", role = AgentRole.DEVELOPER, title = "Write", instruction = "Modify files"))
        )
        task = AgentTaskReducer.start(task, "write")
        task = AgentTaskReducer.markOutcomeUnknown(task)
        assertTrue(runCatching { AgentTaskReducer.retryUnknown(task, "write", false) }.isFailure)
        task = AgentTaskReducer.retryUnknown(task, "write", true)
        assertEquals(AgentStepStatus.PENDING, task.steps.single().status)
        task = AgentTaskReducer.start(task, "write")
        assertNotEquals(task.steps.single().executionId, null)
    }

    @Test fun verifiedAmbiguousStepCanBeResolvedWithoutReexecution() {
        var task = AgentTaskReducer.plan(
            AgentTask(goal = "Verify completed change"),
            listOf(AgentStep(id = "write", role = AgentRole.DEVELOPER, title = "Write", instruction = "Modify files"))
        )
        task = AgentTaskReducer.start(task, "write")
        task = AgentTaskReducer.markOutcomeUnknown(task)
        task = AgentTaskReducer.resolveUnknownAsSucceeded(task, "write", "Verified expected file contents")
        assertEquals(AgentTaskStatus.SUCCEEDED, task.status)
        assertEquals(AgentStepStatus.SUCCEEDED, task.steps.single().status)
    }

    @Test fun qualityGateRoundCannotBeNegative() {
        assertTrue(runCatching {
            AgentStep(
                id = "invalid-round", role = AgentRole.TESTER,
                title = "Invalid", instruction = "Invalid quality gate",
                qualityGateRound = -1
            )
        }.isFailure)
    }

    @Test fun testerVerdictMustMatchStructuredContract() {
        val verdict = AgentQualityVerdictParser.parse(AgentRole.TESTER, """{"verdict":"FAIL","summary":"Tests failed","findings":["Empty input is not handled"]}""")
        assertEquals(AgentQualityVerdictType.FAIL, verdict.type)
        assertFalse(verdict.accepted)
        assertTrue(runCatching { AgentQualityVerdictParser.parse(AgentRole.TESTER, """{"verdict":"APPROVE","summary":"ok"}""") }.isFailure)
    }

    @Test fun rejectedQualityGateSchedulesDeveloperReworkAndRewiresDownstream() {
        val dev = AgentStep(id = "dev", role = AgentRole.DEVELOPER, title = "Implement", instruction = "Implement feature")
        val review = AgentStep(id = "review", role = AgentRole.REVIEWER, title = "Review", instruction = "Review changes", dependencies = listOf("dev"))
        val release = AgentStep(id = "release", role = AgentRole.GENERAL, title = "Release", instruction = "Summarize", dependencies = listOf("review"))
        var task = AgentTaskReducer.plan(AgentTask(goal = "Ship feature"), listOf(dev, review, release))
        task = AgentTaskReducer.start(task, "dev"); task = AgentTaskReducer.complete(task, "dev", "Implemented")
        task = AgentTaskReducer.start(task, "review"); task = AgentTaskReducer.complete(task, "review", "review output")
        val updated = AgentTaskReducer.scheduleQualityRework(task, "review", AgentQualityVerdict(AgentQualityVerdictType.REQUEST_CHANGES, "Fix edge case", listOf("Handle empty input")))
        val rework = updated.steps.first { it.role == AgentRole.DEVELOPER && it.id != "dev" }
        val nextReview = updated.steps.first { it.role == AgentRole.REVIEWER && it.id != "review" }
        assertEquals(listOf("review"), rework.dependencies)
        assertEquals(listOf(rework.id), nextReview.dependencies)
        assertEquals(listOf(nextReview.id), updated.steps.first { it.id == "release" }.dependencies)
        assertEquals(1, nextReview.qualityGateRound)
    }


    @Test fun reworkAfterReviewerRejectionRerunsTesterAndReviewer() {
        val dev = AgentStep(id = "dev", role = AgentRole.DEVELOPER, title = "Implement", instruction = "Implement")
        val tester = AgentStep(id = "test", role = AgentRole.TESTER, title = "Test", instruction = "Run tests", dependencies = listOf("dev"))
        val reviewer = AgentStep(id = "review", role = AgentRole.REVIEWER, title = "Review", instruction = "Review", dependencies = listOf("test"))
        val release = AgentStep(id = "release", role = AgentRole.GENERAL, title = "Release", instruction = "Release", dependencies = listOf("review"))
        var task = AgentTaskReducer.plan(AgentTask(goal = "Ship"), listOf(dev, tester, reviewer, release))
        task = AgentTaskReducer.start(task, "dev"); task = AgentTaskReducer.complete(task, "dev", "implemented")
        task = AgentTaskReducer.start(task, "test"); task = AgentTaskReducer.complete(task, "test", "passed")
        task = AgentTaskReducer.start(task, "review"); task = AgentTaskReducer.complete(task, "review", "changes requested")
        val updated = AgentTaskReducer.scheduleQualityRework(task, "review",
            AgentQualityVerdict(AgentQualityVerdictType.REQUEST_CHANGES, "Fix issue", listOf("Correct boundary case")))
        assertEquals(AgentStepStatus.SKIPPED, updated.steps.first { it.id == "test" }.status)
        val rework = updated.steps.first { it.role == AgentRole.DEVELOPER && it.id != "dev" }
        val newTester = updated.steps.first { it.role == AgentRole.TESTER && it.qualityGateRound == 1 }
        val newReviewer = updated.steps.first { it.role == AgentRole.REVIEWER && it.qualityGateRound == 1 }
        assertEquals(listOf(rework.id), newTester.dependencies)
        assertEquals(listOf(newTester.id), newReviewer.dependencies)
        assertEquals(listOf(newReviewer.id), updated.steps.first { it.id == "release" }.dependencies)
    }

    @Test fun qualityReworkStopsAfterConfiguredRoundLimit() {
        val dev = AgentStep(id = "dev", role = AgentRole.DEVELOPER, title = "Implement", instruction = "Implement")
        val gate = AgentStep(id = "test", role = AgentRole.TESTER, title = "Test", instruction = "Test", dependencies = listOf("dev"))
        var task = AgentTaskReducer.plan(AgentTask(goal = "Verify"), listOf(dev, gate))
        task = AgentTaskReducer.start(task, "dev"); task = AgentTaskReducer.complete(task, "dev", "done")
        task = AgentTaskReducer.start(task, "test"); task = AgentTaskReducer.complete(task, "test", "evidence")
        task = AgentTaskReducer.scheduleQualityRework(task, "test", AgentQualityVerdict(AgentQualityVerdictType.FAIL, "Still failing", emptyList()), 0)
        assertEquals(AgentTaskStatus.FAILED, task.status)
        assertEquals(AgentStepStatus.FAILED, task.steps.first { it.id == "test" }.status)
    }
    @Test fun dependencyGraphMustBeAcyclicAndDependenciesRunFirst() {
        val a = AgentStep(id = "a", role = AgentRole.PLANNER, title = "Plan", instruction = "Create plan")
        val b = AgentStep(id = "b", role = AgentRole.DEVELOPER, title = "Build", instruction = "Implement", dependencies = listOf("a"))
        val task = AgentTask(goal = "Build feature")
        val planned = AgentTaskReducer.plan(task, listOf(a, b))
        try {
            AgentTaskReducer.start(planned, "b")
            fail("Dependency should block execution")
        } catch (_: IllegalArgumentException) { }
        val startedA = AgentTaskReducer.start(planned, "a")
        val doneA = AgentTaskReducer.complete(startedA, "a", "Plan ready")
        val startedB = AgentTaskReducer.start(doneA, "b")
        val doneB = AgentTaskReducer.complete(startedB, "b", "Feature implemented")
        assertEquals(AgentTaskStatus.SUCCEEDED, doneB.status)
    }

    @Test fun planRejectsDuplicateDependenciesAndInvalidIds() {
        val duplicateDependencies = AgentStep(
            id = "b", role = AgentRole.DEVELOPER, title = "Build",
            instruction = "Implement", dependencies = listOf("a", "a")
        )
        val prerequisite = AgentStep(
            id = "a", role = AgentRole.PLANNER, title = "Plan", instruction = "Plan"
        )
        assertTrue(runCatching {
            AgentTaskReducer.plan(AgentTask(goal = "Duplicate edge"), listOf(prerequisite, duplicateDependencies))
        }.isFailure)
        assertTrue(runCatching {
            AgentTaskReducer.plan(
                AgentTask(goal = "Blank id"),
                listOf(AgentStep(id = " ", role = AgentRole.GENERAL, title = "Step", instruction = "Do it"))
            )
        }.isFailure)
    }

    @Test fun cyclicPlansAreRejected() {
        val a = AgentStep(id = "a", role = AgentRole.PLANNER, title = "A", instruction = "A", dependencies = listOf("b"))
        val b = AgentStep(id = "b", role = AgentRole.TESTER, title = "B", instruction = "B", dependencies = listOf("a"))
        try {
            AgentTaskReducer.plan(AgentTask(goal = "Cycle"), listOf(a, b))
            fail("Cycle should be rejected")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun failedStepCanRetryButTaskStopsAfterAttemptLimit() {
        val step = AgentStep(id = "test", role = AgentRole.TESTER, title = "Test", instruction = "Run tests")
        var task = AgentTaskReducer.plan(AgentTask(goal = "Test project"), listOf(step))
        task = AgentTaskReducer.start(task, "test")
        task = AgentTaskReducer.fail(task, "test", "First failure", maxAttempts = 2)
        assertEquals(AgentTaskStatus.PLANNED, task.status)
        task = AgentTaskReducer.start(task, "test")
        task = AgentTaskReducer.fail(task, "test", "Second failure", maxAttempts = 2)
        assertEquals(AgentTaskStatus.FAILED, task.status)
    }

    @Test fun failedAttemptClearsStaleSessionBeforeRetry() {
        val step = AgentStep(
            id = "work", role = AgentRole.DEVELOPER, title = "Work",
            instruction = "Make the change", acpSessionId = "stale-session"
        )
        var task = AgentTaskReducer.plan(AgentTask(goal = "Recover safely"), listOf(step))
        task = AgentTaskReducer.start(task, "work")
        task = AgentTaskReducer.fail(task, "work", "Saved session is unavailable", maxAttempts = 2)
        val failed = task.steps.single()
        assertEquals(AgentStepStatus.FAILED, failed.status)
        assertEquals(null, failed.acpSessionId)
        task = AgentTaskReducer.start(task, "work")
        assertEquals(2, task.steps.single().attempts)
    }

    @Test fun riskyToolNeedsInvocationBoundOneShotApproval() {
        val broker = AgentToolBroker()
        var executions = 0
        broker.register(ToolDescriptor("workspace.write", "Write a workspace file", ToolRisk.WORKSPACE_WRITE)) {
            executions++
            it["path"] ?: "missing"
        }
        val call = ToolInvocation(taskId = "task", stepId = "step", toolName = "workspace.write", arguments = mapOf("path" to "README.md"))
        val pending = broker.invoke(call) as ToolExecutionResult.NeedsApproval
        assertEquals(0, executions)
        val approved = broker.decide(pending.approval.invocation.id, ApprovalDecision.APPROVE_ONCE)
        assertEquals(ToolExecutionResult.Completed("README.md"), approved)
        assertEquals(1, executions)
        assertTrue(broker.decide(pending.approval.invocation.id, ApprovalDecision.APPROVE_ONCE) is ToolExecutionResult.Rejected)
        assertTrue(broker.invoke(call) is ToolExecutionResult.Rejected)
    }

    @Test fun unknownToolsAreRejectedAndReadOnlyToolsDoNotNeedApproval() {
        val broker = AgentToolBroker()
        assertTrue(broker.invoke(ToolInvocation(taskId = "t", stepId = "s", toolName = "shell.exec")) is ToolExecutionResult.Rejected)
        broker.register(ToolDescriptor("workspace.read", "Read workspace metadata", ToolRisk.READ_ONLY, false)) { "ok" }
        assertEquals(ToolExecutionResult.Completed("ok"), broker.invoke(ToolInvocation(taskId = "t", stepId = "s", toolName = "workspace.read")))
    }
}
