package com.dsh.mobile

/**
 * Exact argument vectors permitted for Git inspection.
 *
 * This is a command-surface restriction, not a sandbox. Git is kept read-only here;
 * write operations remain disabled until hooks, filters and repository config have
 * a separately reviewed isolation design.
 */
internal object WorkspaceGitReadOnlyPolicy {
    private val allowedCommands = setOf(
        listOf("git", "status", "--short", "--branch"),
        listOf("git", "diff", "--no-ext-diff", "--no-textconv", "--"),
        listOf("git", "diff", "--cached", "--no-ext-diff", "--no-textconv", "--"),
        listOf("git", "branch", "--show-current"),
        listOf("git", "log", "-5", "--oneline", "--decorate")
    )

    fun requireAllowed(arguments: List<String>) {
        require(arguments in allowedCommands) {
            "Only predefined read-only Git inspection commands are available"
        }
    }

    fun buildArguments(executable: String, commandTokens: List<String>): List<String> {
        requireAllowed(commandTokens)
        return ArrayList<String>(commandTokens.size + GIT_CONFIG_ARGUMENTS.size).apply {
            add(executable)
            addAll(GIT_CONFIG_ARGUMENTS)
            addAll(commandTokens.drop(1))
        }
    }

    fun environmentVariables(): Map<String, String> = mapOf(
        "GIT_CONFIG_NOSYSTEM" to "1",
        "GIT_CONFIG_GLOBAL" to "/dev/null",
        "GIT_TERMINAL_PROMPT" to "0",
        "GIT_PAGER" to "cat",
        "PAGER" to "cat",
        "GIT_OPTIONAL_LOCKS" to "0"
    )

    private val GIT_CONFIG_ARGUMENTS = listOf(
        "-c", "core.fsmonitor=false", "-c", "core.pager=cat",
        "-c", "pager.diff=false", "-c", "pager.log=false", "-c", "pager.status=false"
    )
}
