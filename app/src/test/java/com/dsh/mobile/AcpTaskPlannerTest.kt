package com.dsh.mobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AcpTaskPlannerTest {
    @Test
    fun parsesAndValidatesMultiAgentDag() {
        val task = AcpTaskPlanner.parsePlan(
            "Ship a tested feature",
            """{"steps":[
                {"id":"research","role":"RESEARCHER","title":"Inspect code","instruction":"Inspect relevant modules","dependencies":[]},
                {"id":"implement","role":"DEVELOPER","title":"Implement","instruction":"Implement the agreed change","dependencies":["research"]},
                {"id":"verify","role":"TESTER","title":"Verify","instruction":"Run relevant tests","dependencies":["implement"]}
            ]}"""
        )
        assertEquals(AgentTaskStatus.PLANNED, task.status)
        assertEquals(3, task.steps.size)
        assertEquals(listOf("research"), task.steps[1].dependencies)
    }

    @Test
    fun rejectsDependencyCycles() {
        val result = runCatching {
            AcpTaskPlanner.parsePlan(
                "Cycle",
                """{"steps":[
                    {"id":"a","role":"PLANNER","title":"A","instruction":"A","dependencies":["b"]},
                    {"id":"b","role":"REVIEWER","title":"B","instruction":"B","dependencies":["a"]}
                ]}"""
            )
        }
        assertTrue(result.isFailure)
    }

    @Test
    fun rejectsUnknownRolesAndOversizedPlans() {
        val invalidRole = runCatching {
            AcpTaskPlanner.parsePlan(
                "Bad role",
                """{"steps":[{"id":"a","role":"ROOT","title":"A","instruction":"A","dependencies":[]}]}"""
            )
        }
        assertTrue(invalidRole.isFailure)
        val tooMany = (1..9).joinToString(",") { index ->
            """{"id":"s$index","role":"GENERAL","title":"S$index","instruction":"Do work","dependencies":[]}"""
        }
        assertTrue(runCatching { AcpTaskPlanner.parsePlan("Many", """{"steps":[$tooMany]}""") }.isFailure)
    }
}
