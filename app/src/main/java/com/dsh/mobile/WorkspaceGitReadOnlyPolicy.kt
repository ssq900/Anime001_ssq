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
}
