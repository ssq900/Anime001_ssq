package com.dsh.mobile

/** Git operations use the signed runtime's allowlisted git executable, never a shell. */
class WorkspaceGitService(private val commands: WorkspaceCommandExecutor) {
    fun status(): WorkspaceCommandResult = commands.execute("git status --short --branch")

    fun diff(): WorkspaceCommandResult = commands.execute("git diff --no-ext-diff --")

    fun stagedDiff(): WorkspaceCommandResult = commands.execute("git diff --cached --no-ext-diff --")

    fun stageAll(approved: Boolean): WorkspaceCommandResult {
        require(approved) { "Staging changes requires explicit approval" }
        return commands.execute("git add -A")
    }

    fun unstageAll(approved: Boolean): WorkspaceCommandResult {
        require(approved) { "Unstaging changes requires explicit approval" }
        return commands.execute("git reset HEAD -- .")
    }

    fun commit(message: String, approved: Boolean): WorkspaceCommandResult {
        require(approved) { "Creating a commit requires explicit approval" }
        require(message.isNotBlank() && message.length <= 256 && !message.contains('\n') && !message.contains('\r')) {
            "Commit message must be a single line of at most 256 characters"
        }
        val quoted = "\"" + message.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        return commands.execute("git commit -m $quoted")
    }

    fun currentBranch(): WorkspaceCommandResult = commands.execute("git branch --show-current")

    fun recentCommits(): WorkspaceCommandResult = commands.execute("git log -5 --oneline --decorate")
}
