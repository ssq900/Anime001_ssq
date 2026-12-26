package com.dsh.mobile

import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceGitReadOnlyPolicyTest {
    @Test
    fun allowsOnlyExactReadOnlyGitCommands() {
        val allowed = listOf(
            listOf("git", "status", "--short", "--branch"),
            listOf("git", "diff", "--no-ext-diff", "--no-textconv", "--"),
            listOf("git", "diff", "--cached", "--no-ext-diff", "--no-textconv", "--"),
            listOf("git", "branch", "--show-current"),
            listOf("git", "log", "-5", "--oneline", "--decorate")
        )
        allowed.forEach { WorkspaceGitReadOnlyPolicy.requireAllowed(it) }
    }

    @Test
    fun rejectsGitWriteCommandsAndConfigInjection() {
        val rejected = listOf(
            listOf("git", "add", "-A"),
            listOf("git", "reset", "HEAD", "--", "."),
            listOf("git", "commit", "-m", "message"),
            listOf("git", "-c", "core.hooksPath=/tmp/hooks", "status", "--short", "--branch"),
            listOf("git", "diff", "--ext-diff", "--")
        )
        rejected.forEach { command ->
            assertTrue("Expected rejection for: $command",
                runCatching { WorkspaceGitReadOnlyPolicy.requireAllowed(command) }.isFailure)
        }
    }
}
