package com.dsh.mobile

/** Git operations are intentionally read-only until repository execution hooks are isolated. */
class WorkspaceGitService(private val commands: WorkspaceCommandRunner) {
    fun status(): WorkspaceCommandResult = commands.execute("git status --short --branch")

    fun diff(): WorkspaceCommandResult = commands.execute("git diff --no-ext-diff --no-textconv --")

    fun stagedDiff(): WorkspaceCommandResult =
        commands.execute("git diff --cached --no-ext-diff --no-textconv --")

    fun currentBranch(): WorkspaceCommandResult = commands.execute("git branch --show-current")

    fun recentCommits(): WorkspaceCommandResult = commands.execute("git log -5 --oneline --decorate")
}
