# Mobile agent-workbench experience

This document records which interaction patterns are worth adopting from Claude Code, OpenAI Codex and Qwen Code, and how DSH Mobile should implement them without pretending to own the desktop agent runtime.

## Product principles

1. **One task, one durable thread.** Keep task/session continuity on the DSHgo workbench. Mobile should make it easy to reconnect and resume, not create a second incompatible session store.
2. **Review before risky action.** Destructive shell commands, external writes, deployments, credential changes and permission escalation must remain subject to the desktop runtime's real approval mechanism. A mobile client must never synthesize an approval or infer that a task completed.
3. **Parallel work needs clear context.** Surface the workbench's real sessions, task states and agent identities when the upstream bridge exposes them. Do not manufacture placeholder task cards.
4. **Tools should be discoverable and permission-scoped.** Skills, MCP servers and plugins should be presented with connection state and granted scopes. Never ask users to paste API secrets into a URL or ordinary text field.
5. **Recovery is a first-class flow.** Reconnect, show actionable diagnostics, preserve the current WebView history, and make recent workspaces easy to reopen.
6. **Mobile-first controls.** Put back/forward/reload/home and connectivity diagnostics within thumb reach; keep the workbench's desktop workflow accessible in the WebView.

## Patterns worth adopting

| Reference product | Proven interaction pattern | DSH Mobile adoption |
|---|---|---|
| Claude Code | Resumable sessions, skills loaded on demand, subagents, MCP, hooks, checkpoints and explicit permission modes | Keep session semantics in the real DSHgo workbench; prioritize a mobile session/task inbox, skill and MCP discovery, approval notifications and visible permission scope once the bridge exposes these typed resources |
| OpenAI Codex | Parallel agent threads, per-task context, diff review with inline comments, worktree isolation, automations and review queues | Prioritize a task inbox grouped by project, agent/task status, artifact/diff preview, PR review handoff and notification deep links; parallel work remains server-owned |
| Qwen Code | Plan mode, per-tool confirmation, sandbox/worktrees, MCP, hooks, subagents, browser/computer tools and long-running task monitoring | Prioritize plan/execute state, per-action approval, sandbox indicator, MCP health, background-task notifications and explicit stop/resume controls |

## Shipped in this client layer

- Recent workspaces are ordered by last-used time.
- Compact browser controls provide back, forward, reload and return-to-workbench actions.
- Connection diagnostics report endpoint host, HTTP status, round-trip latency, TLS protocol and cipher suite. Credentials and response bodies are not displayed.
- Existing same-origin HTTPS boundary, TLS validation, Android document picker and microphone permission checks remain in force.
- Tailscale discovery continues to use explicit online MagicDNS peers and normal platform TLS validation.

## Integration dependencies (not fabricated)

The following require additions to the actual DSHgo PC-plugin typed bridge before native mobile UI can safely ship them:

- Session/thread list, resume/fork and durable task IDs.
- Live task events, agent status, cancellation and background notifications.
- Structured approval requests with operation summary, target, risk, expiry and one-time action ID.
- Diff/checkpoint/artifact metadata and safe preview/download URLs.
- Skill, MCP and plugin inventory with permission scopes and connection health.
- Plan/execute mode and sandbox/worktree state.

When these contracts exist, the native client should render the server-provided state and invoke only typed, authenticated actions. It must not add speculative REST endpoints, execute arbitrary shell commands, or grant approval based on UI heuristics.

## Suggested rollout

1. **Mobile usability (this client):** navigation toolbar, recent workspace ordering, connection diagnostics, safe file selection and reconnect.
2. **Read-only agent cockpit (bridge v1):** session/task inbox, status timeline, agent identity, artifact and diff preview.
3. **Approval and recovery (bridge v2):** explicit approval queue, stop/resume, checkpoints, audit history and notification deep links.
4. **Extensibility (bridge v3):** skills/MCP/plugin catalogue, scoped authorization and health checks.
5. **Parallel workflows (bridge v4):** project grouping, concurrent threads and automation review queue.


## Configurable resource limits and task recovery

- Native Settings exposes the ACP step-output cap (4 Ki to 1 Mi characters) and encrypted task-payload cap (1 to 16 MiB). Defaults are 64 Ki characters and 1 MiB.
- Limits are snapshotted when a scheduler or task store is created. Running work is not resized mid-flight; new instances use saved values.
- Recovery is offered only for PLANNED/RUNNING tasks saved with a workspace path matching the currently selected canonical workspace. ACP session resume is attempted first; otherwise a fresh session is created for the unfinished step. Older records without workspace binding are not auto-resumed.
- Terminal commands remain direct allowlisted executable invocations (not a shell). Git exposes branch/recent history and staged diff/unstage; stage and commit remain explicitly approved.
