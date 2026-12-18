package com.dsh.mobile

import org.junit.Assert.*
import org.junit.Test

class AgentApprovalExpiryTest {
    @Test fun approvalExpiresAndCannotExecuteLater() {
        val broker = AgentToolBroker()
        var executed = false
        broker.register(ToolDescriptor("workspace.delete", "Delete a file", ToolRisk.WORKSPACE_WRITE)) {
            executed = true
            "deleted"
        }
        val invocation = ToolInvocation(
            taskId = "task",
            stepId = "step",
            toolName = "workspace.delete",
            createdAtEpochMillis = System.currentTimeMillis() - 6 * 60 * 1000L
        )
        val pending = broker.invoke(invocation) as ToolExecutionResult.NeedsApproval
        val result = broker.decide(pending.approval.invocation.id, ApprovalDecision.APPROVE_ONCE)
        assertTrue(result is ToolExecutionResult.Rejected)
        assertFalse(executed)
        assertTrue(broker.pendingApprovals().isEmpty())
    }
}
