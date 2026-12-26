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
    fun buildsGitArgumentsWithSafetyOverridesBeforeSubcommandArguments() {
        val command = listOf("git", "diff", "--no-ext-diff", "--no-textconv", "--")
        assertTrue(
            WorkspaceGitReadOnlyPolicy.buildArguments("/runtime/usr/bin/git", command) ==
                listOf(
                    "/runtime/usr/bin/git",
                    "-c", "core.fsmonitor=false",
                    "-c", "core.pager=cat",
                    "-c", "pager.diff=false",
                    "-c", "pager.log=false",
                    "-c", "pager.status=false",
                    "diff", "--no-ext-diff", "--no-textconv", "--"
                )
        )
    }

    @Test
    fun providesClosedGitEnvironmentOverrides() {
        assertTrue(
            WorkspaceGitReadOnlyPolicy.environmentVariables() == mapOf(
                "GIT_CONFIG_NOSYSTEM" to "1",
                "GIT_CONFIG_GLOBAL" to "/dev/null",
                "GIT_TERMINAL_PROMPT" to "0",
                "GIT_PAGER" to "cat",
                "PAGER" to "cat",
                "GIT_OPTIONAL_LOCKS" to "0"
            )
        )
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
