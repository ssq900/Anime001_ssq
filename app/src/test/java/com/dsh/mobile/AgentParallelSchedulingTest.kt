package com.dsh.mobile

import org.junit.Assert.assertEquals
import org.junit.Test

class AgentParallelSchedulingTest {
    @Test
    fun independentStepsCanBeStartedInSameRunningTask() {
        val first = AgentStep(id = "research", role = AgentRole.RESEARCHER, title = "Research", instruction = "Research the change")
        val second = AgentStep(id = "inspect", role = AgentRole.REVIEWER, title = "Inspect", instruction = "Inspect the current implementation")
        val dependent = AgentStep(id = "implement", role = AgentRole.DEVELOPER, title = "Implement", instruction = "Implement the change", dependencies = listOf("research", "inspect"))

        var task = AgentTaskReducer.plan(AgentTask(goal = "Implement and verify a feature"), listOf(first, second, dependent))
        task = AgentTaskReducer.start(task, "research")
        task = AgentTaskReducer.start(task, "inspect")

        assertEquals(AgentTaskStatus.RUNNING, task.status)
        assertEquals(
            listOf(AgentStepStatus.RUNNING, AgentStepStatus.RUNNING, AgentStepStatus.PENDING),
            task.steps.map { it.status }
        )

        task = AgentTaskReducer.complete(task, "research", "Research complete")
        task = AgentTaskReducer.complete(task, "inspect", "Inspection complete")
        task = AgentTaskReducer.start(task, "implement")
        assertEquals(AgentStepStatus.RUNNING, task.steps.first { it.id == "implement" }.status)
    }

    @Test
    fun dependentStepCannotStartUntilEveryDependencySucceeds() {
        val first = AgentStep(id = "a", role = AgentRole.RESEARCHER, title = "A", instruction = "A")
        val second = AgentStep(id = "b", role = AgentRole.DEVELOPER, title = "B", instruction = "B", dependencies = listOf("a"))
        val planned = AgentTaskReducer.plan(AgentTask(goal = "DAG"), listOf(first, second))
        val running = AgentTaskReducer.start(planned, "a")
        assertEquals(true, runCatching { AgentTaskReducer.start(running, "b") }.isFailure)
    }
}
