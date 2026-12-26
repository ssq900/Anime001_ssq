# DSH Mobile — Architecture Refactor Backlog

> Scope: incremental refactoring of the existing Android DSH Mobile application.
> Working branch: `feature/official-dsh-runtime-clean`
> Rule: preserve working behavior; one bounded change per commit; merge only after required CI checks pass.

## Verified baseline

- `MainActivity.kt` is approximately 40.8 KB. It owns the remote WebView workspace UI, endpoint selection, HTTPS navigation policy, retry behavior, downloads, file chooser, and microphone permission flow.
- `NativeWorkbenchActivity.kt` is approximately 84 KB. It owns tab construction and currently coordinates chat/session, task scheduling, terminal, files, Git, approvals, Runtime installation/startup, model settings, and UI rendering.
- `ChatViewModel.kt` and `ChatViewModelTest.kt` exist. The ViewModel currently owns chat status, active session/workspace identity, sending state, transcript, and assistant message index.
- `ChatMessageRenderer.kt` already separates chat bubble rendering.
- `ChatSessionManager.kt` remains the persistence/session facade. `ChatSessionCoordinator.kt` now groups create/open/listen operations, but intentionally remains an application-layer seam rather than a domain abstraction.
- `ExecutionHost.kt` currently models Local/Remote host identity and mode compatibility. It is not yet an executable host interface or a completed Hybrid router.
- `RuntimeLifecycleSupervisor.kt` owns a local process and restart policy. It is not yet a complete authenticated DSH health/readiness protocol.
- The ACP implementation is still exposed through concrete types in parts of the session/application path. Full protocol/transport decoupling belongs to the Runtime Host stage, not an opportunistic Activity refactor.

## Non-goals / architectural guardrails

1. Do not replace the official DSH/Cordis Agent Runtime with a mobile-side imitation.
2. Do not claim PRoot is a kernel security sandbox.
3. Do not introduce Flutter or a new DI/database framework as part of Phase 1.
4. Do not add placeholder Remote/SSH/Relay implementations merely to satisfy an interface.
5. Do not move persistence ownership out of `ChatSessionManager` while extracting UI orchestration.
6. Do not combine large file moves, behavior changes, and dependency upgrades in one commit.
7. Preserve API 24+ Standard and API 26+ Tailscale build/test gates.

---

## Phase 1 — Stabilize presentation and lifecycle boundaries

### P1-01 — Establish state ownership for chat
- Status: substantially implemented.
- Files: `ChatViewModel.kt`, `ChatViewModelTest.kt`, `NativeWorkbenchActivity.kt`.
- Current contract: `ChatUiState` owns transcript, active session ID, workspace path, sending state, status text, and assistant message index.
- Remaining work:
  - Add tests for rapid session switching and stale callback rejection.
  - Ensure all transcript mutations go through ViewModel methods.
  - Keep rendering objects and ACP/SQLite objects out of the ViewModel.
- Acceptance:
  - Activity has no duplicate mutable source of truth for fields represented in `ChatUiState`.
  - Old-generation callbacks cannot mutate the newly selected conversation.
  - Unit tests cover state transitions and invalid message indexes.

### P1-02 — Keep message rendering out of Activity
- Status: implemented baseline.
- Files: `ChatMessageRenderer.kt`, `NativeWorkbenchActivity.kt`.
- Remaining work:
  - Add focused renderer tests only if rendering behavior can be tested without Android UI instrumentation.
  - Keep clipboard and view construction details inside the renderer or a small UI helper.
- Acceptance:
  - Activity delegates message bubble construction and layout parameters.
  - No session, Runtime, or persistence logic is introduced into the renderer.

### P1-03 — Make session acquisition and subscription cleanup atomic
- Status: implemented; Standard and Tailscale CI passed at ca69dcb. Real-device validation pending.
- Files: `ChatSessionCoordinator.kt`, `ChatSessionManager.kt`, `NativeWorkbenchActivity.kt`.
- Current interface: coordinator exposes connect/restore, create, and resume operations returning a conversation plus its update subscription.
- Remaining work:
  - Add unit tests for subscription close when listener registration or activation fails.
  - Define ownership transfer: coordinator owns subscription until caller accepts it; caller closes it on stale generation/destroy.
  - Avoid closing a session that was resumed and belongs to persisted history.
- Acceptance:
  - Every successful listener registration has exactly one clear owner.
  - Failure and stale-generation paths close the listener.
  - Existing history persistence and session semantics remain unchanged.

### P1-04 — Extract Runtime connection orchestration from Activity
- Status: in progress. `WorkbenchGeneration` now owns atomic generation tracking; connection state transitions and lifecycle orchestration remain in Activity. Tests added; current commit CI pending.
- Files: `NativeWorkbenchActivity.kt`, `WorkbenchGeneration.kt`, `WorkbenchGenerationTest.kt`, `RuntimeServiceRegistry.kt`, `RuntimeLifecycleSupervisor.kt`; future `WorkbenchConnectionCoordinator.kt`.
- Target responsibility:
  - Observe Runtime client availability/lifecycle.
  - Coordinate connect, disconnect, reconnect, and generation changes.
  - Produce typed connection state/events for the ViewModel.
  - Keep Android Activity references and view rendering out of the coordinator.
- Suggested state model:
  - `Disconnected`, `Starting`, `Connecting`, `Ready(hostId, sessionId)`, `Recovering(reason)`, `Failed(reason)`.
- Acceptance:
  - Activity no longer decides Runtime connection transitions inline.
  - Stale Runtime callbacks are ignored by generation/connection identity.
  - Tests cover start failure, unexpected process exit, reconnect, and Activity recreation.

### P1-05 — Split Workbench UI construction by feature
- Status: not started.
- Files: `NativeWorkbenchActivity.kt`; new small UI builders under `ui/workbench/`.
- Extraction order:
  1. Chat screen and transcript container.
  2. Task screen.
  3. Approvals screen.
  4. Files/Git/Terminal panels.
  5. Settings and Runtime controls.
- Rule: extract view construction first; do not simultaneously move business operations.
- Acceptance:
  - Activity becomes a navigation/lifecycle composition root.
  - Each extracted builder receives explicit callbacks/state and does not reach into Activity private fields.
  - No builder owns a Runtime process, database, or session subscription.

### P1-06 — Extract task UI orchestration without rewriting the scheduler
- Status: not started.
- Files: `NativeWorkbenchActivity.kt`, `AcpAgentScheduler.kt`, existing task persistence classes; new `TaskViewModel.kt` only after task state contract is understood.
- First inspect current scheduler lifecycle, persistence, and recovery tests.
- Separate UI intents (start/resume/cancel/show details) from scheduler execution.
- Acceptance:
  - Scheduler remains the execution owner.
  - UI does not construct or directly mutate task persistence records.
  - Tests cover Activity recreation while a task is active and stale task events.

### P1-07 — Define lifecycle and executor ownership
- Status: not started.
- Files: `NativeWorkbenchActivity.kt`, `MainActivity.kt`, Runtime service/supervisor, session manager/coordinator.
- Inventory every Executor, Handler, callback, listener, WebView, OkHttp Call, and process owner.
- Assign explicit owner and close/cancel point; distinguish Activity-scoped UI work from service-scoped Runtime work.
- Acceptance:
  - No Activity is captured by a long-lived Runtime/service callback.
  - All listeners and calls have deterministic cancellation/close paths.
  - Tests cover destroy/recreate and disconnect during in-flight work.

### P1-08 — Introduce typed error mapping and structured diagnostics
- Status: not started.
- Files: ACP, Runtime, session, task boundaries; new small error/diagnostic types.
- Map transport, protocol, permission, Runtime, persistence, and cancellation failures to typed categories.
- Do not log credentials, authorization headers, private prompt content, or file contents.
- Acceptance:
  - UI receives safe user-facing messages.
  - Diagnostics retain correlation IDs and failure categories without secrets.
  - Tests verify redaction and error mapping.

### P1-09 — Architecture regression tests and CI gates
- Status: partial; existing unit tests and two build variants are present.
- Files: `app/src/test`, Gradle workflow configuration.
- Add tests for state ownership, coordinator subscription cleanup, stale callbacks, and lifecycle cancellation.
- Keep Standard API 24+ and Tailscale API 26+ jobs required.
- Add static architecture checks only when they can enforce a real boundary (avoid brittle filename-only rules).
- Acceptance:
  - Both variants build.
  - Unit tests pass.
  - No merge to `main` before required checks pass.

---

## Later phases (do not implement during Phase 1)

### Phase 2 — Unified Runtime Host
- Introduce a transport-neutral `RuntimeHost` contract and typed host identity/capabilities.
- Adapt the existing local ACP runtime behind the contract first.
- Add remote host adapters only against documented, supported DSH interfaces.
- Implement explicit host routing and ownership; never silently move a workspace/task between hosts.
- Replace business-layer concrete `AcpStdioClient` dependencies incrementally.
- Contract tests must run against Local and each real Remote adapter.

### Phase 3 — Capability Providers
- Define capability descriptors and provider contracts for files, terminal, Git, network, persistence, and notifications.
- Adapt existing services before creating new implementations.
- Enforce permissions at provider/tool boundaries, not by Agent role prompt.
- Terminal PTY is a separate feature and must not weaken Safe Command restrictions.

### Phase 4 — Agent execution reliability
- Inspect actual DSH event and ACP semantics before designing cancellation/idempotency.
- Add step execution IDs, attempt IDs, explicit unknown-outcome state, and reconciliation for side-effecting operations.
- Do not automatically retry non-idempotent writes after transport ambiguity.
- Preserve the existing DAG scheduler unless tests demonstrate a concrete limitation.

### Phase 5 — Official plugin management
- Read Profile/Bundle/plugin state from the official DSH runtime.
- Delegate install/uninstall/dependency resolution to official Harness mechanisms.
- Mobile app provides management UI and permission confirmation; it does not implement a parallel Cordis plugin host.
- Verify upstream license and compatibility before adopting code.

### Phase 6 — Mobile control plane and product experience
- Centralize approvals, audit timeline, multi-host scheduling, task notifications, and native workspace navigation.
- Add diff/checkpoint review only when the underlying host/provider can provide trustworthy change data.
- Keep Web UI and native UI on the same official session/event model.

---

## Execution protocol

For every task:
1. Fetch the latest target-branch file and blob SHA before editing.
2. Make one bounded change and one commit.
3. Add/adjust tests in the same logical change.
4. Inspect the exact commit's CI checks; distinguish queued, in-progress, failed, and successful.
5. If CI fails, inspect logs and fix the cause before continuing.
6. Do not merge PR #4 until the user explicitly requests it and required checks are green.
7. Record real-device validation separately; CI success is not device validation.

## Immediate next task

Verify the P1-04 generation gate CI, then extract typed connection state transitions incrementally. Do not start UI builder extraction until connection state ownership is testable.
