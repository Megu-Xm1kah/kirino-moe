# PLAN - Phone-independent cloud orchestration

Status: proposed, awaiting approval. Owner: Kirino Swarm.
Goal: while the phone is fully offline, a cloud orchestrator keeps the full orchestration
experience - spawn, prompt, inspect, stop cloud chats across harnesses, receive callbacks,
track children - and when the phone comes back the app shows the usual chat tree.
This is not a downgrade to a replay queue.

## What already exists (audit)

- `agy_ide_bridge/pkg/cloudmcp/` - a harness-agnostic MCP server served at the daemon's
  loopback `/mcp/cloud` endpoint (`--cloud-mcp-port`, default 8768, loopback-only) with
  `cloud_chat_list`, `cloud_chat_new`, `cloud_chat_prompt`, `cloud_chat_status`,
  `cloud_chat_messages`, `cloud_chat_model`. Its package doc already states the intent:
  "let the harnesses on this host orchestrate each other over loopback, without the
  phone relay".
- Harness adapters for `opencode`, `codex`, `dsh` (`cloudmcp.Harness`), each wrapping the
  daemon's existing harness manager (e.g. `agy_ide_bridge/pkg/opencode/cloud.go`).
- `agy_ide_bridge/cmd/dsh-bridge/` - the always-on Go daemon on the box: auth, config,
  workspace remap, uploads, the phone MCP relay (`mcp_relay.go`, allowlist `/chat`,
  `/kirino/*`), and harness managers for opencode, codex, dsh, agy, claude, fx.
- Phone side: `ChatMcp.kt` (the `kirino` MCP tools) served by `AndroidLocalBridgeServer`
  on `127.0.0.1`, reached from the box via SSH reverse tunnel or the DSH relay.
  Cloud chat summaries sync into the app from the hub (`AgyChatBackend.syncCloudConversations`).

So the orchestration core is already on the box. The phone is only the origin of the
`kirino` MCP surface, and the daemon's `/mcp/cloud` surface is not durable, not wired into
the orchestrator templates, and does not cover every harness.

## Gaps

1. No durable registry: `/mcp/cloud` is stateless; sessions are listed from each harness's
   own store, with no parent/child links (`opencode` session JSON has `parentID`, but
   `cloudmcp.Session` drops it).
2. No callback delivery: an orchestrator must poll `cloud_chat_status`; nothing pushes
   "child finished" back into the orchestrator's session.
3. Harness parity: only `opencode`, `codex`, `dsh`; `agy`, `claude`, `fx` are missing.
4. No inbox: results produced while the orchestrator is stopped/busy have nowhere to live.
5. Phone sync: the app does not know about the daemon registry; children/callbacks would
   not appear as the usual tree when the phone returns.
6. Tool naming: cloud agents are configured with the phone's `kirino` MCP (`chat_*`), so
   when the phone dies they lose everything, even though the daemon could answer.

## Architecture (one origin, many clients)

- The daemon on the box is the origin for **cloud** orchestration; the phone app is a
  client (and keeps the origin for phone-only tools: terminal, files, browser, local chats).
- Registry: daemon-owned durable store (JSON with atomic writes; no new heavy deps) of
  `ChatRecord{id, agent, workspace, parent, title, state, updated_at, model}`. Harness
  stores stay the transcript source of truth; the registry is the index and the tree.
- Inbox: durable `InboxEntry{id, chat_id, parent, kind, summary, created_at, acked}`.
  Delivery: when a target orchestrator session is idle, the daemon prompts it with the
  callback text; otherwise it waits in the inbox for polling or later delivery.
- Phone sync: on reconnect the app pulls the registry + inbox and merges into its chat
  list, restoring parent/child links and surfacing callbacks in the right chats.
- Tool naming: cloud chats get the daemon's `/mcp/cloud` in their MCP config. While the
  phone is online it can additionally get the phone's `kirino` MCP; phone-only tools fail
  fast (clear "phone offline" error) when it is not.

## Phases

- **Phase 0 - Contract (gate).** Freeze tool names, record schemas, sync protocol and
  acceptance criteria in `docs/ORCH-CONTRACT.md`. No code until approved.
- **Phase 1 - Daemon core.** Registry, inbox, callback delivery, tool surface, harness
  parity, main.go wiring, tests.
- **Phase 2 - Phone sync.** App client for the registry/inbox, merge into the chat list,
  callback rendering.
- **Phase 3 - Integration.** Orchestrator template gets `/mcp/cloud`; end-to-end
  acceptance on the box; docs and STATE.md.

## Swarm lanes (disjoint file ownership)

Each lane runs in its own worktree (`AGENTS.md` rule), gets an independent Savant reviewer
until LGTM, and does not push. Lanes in the same phase run in parallel; a lane never edits
a file owned by another lane.

| Lane | Scope | Files owned | Depends on |
|------|-------|-------------|------------|
| P0 | Contract document | `docs/ORCH-CONTRACT.md` | - |
| A | Registry store + tests | `agy_ide_bridge/pkg/cloudmcp/registry.go`, `registry_test.go` | P0 |
| B | Inbox + callback delivery + tests | `agy_ide_bridge/pkg/cloudmcp/inbox.go`, `inbox_test.go` | P0 |
| C | Tool surface: stop, children, inbox tools, parent-aware Session | `agy_ide_bridge/pkg/cloudmcp/server.go`, `tools.go`, `types.go` (+ tests) | P0 (codes against A/B interfaces) |
| D | Harness parity: agy, claude, fx adapters | `agy_ide_bridge/pkg/agy/cloud_orch.go`, `agy_ide_bridge/pkg/claude/cloud_orch.go`, `agy_ide_bridge/pkg/fx/cloud_orch.go` (+ tests) | P0 |
| E | Phone sync client + merge | `app/src/main/java/ai/antigem/data/remote/CloudOrchRegistryClient.kt` (new), small edit in `AgyChatBackend.kt` | P0 |
| F | Integration: daemon wiring, launch config, e2e test | `agy_ide_bridge/cmd/dsh-bridge/main.go`, `agy_ide_bridge/cmd/dsh-bridge/cloud_mcp_test.go` | A-D merged |
| G | Docs/STATE update after Phase 3 | `docs/STATE.md`, this plan's status line | F |

Parallelism: P0 first (single worker). Then A, B, D, E in parallel; C can join them by
coding against the P0 contract. F last, G after F.

### Fast path (maximum speed, user's choice)

- P0 is a short contract, not a long design doc: tool names, record schemas, sync
  protocol. One worker, then freeze.
- Dispatch A, B, C, D, E together, one worktree each, reviewers running in parallel.
- Merge all Go lanes into one branch and one integration commit (F), then run one build
  for the whole phase instead of one per lane. Same for the Kotlin side: one build after
  E merges.
- Accept a bigger blast radius per build: on red, fix in the same branch and rebuild
  once. Expected total: ~3 builds (Go phase, Kotlin phase, integration) instead of 6-10.

## Acceptance criteria

1. With the phone process dead, an orchestrator session on the box can: create a child
   chat on each supported harness, prompt it, read its status/messages, stop it, and
   receive a callback when it finishes.
2. The registry survives a daemon restart and lists children under their parent.
3. Reopening Kirino shows those chats (and their callbacks) in the usual tree, with no
   duplicate entries.
4. Phone-only tools return a clear "phone offline" error instead of hanging.
5. `go test ./...` in `agy_ide_bridge` and the Kotlin gate stay green.

## Risks

- Two registries (app + daemon) can diverge: the merge in lane E must be idempotent and
  keyed by chat id.
- Callback injection into a busy session could interleave with user prompts: deliver only
  when idle, otherwise queue.
- Harness adapters differ in what they expose (AGY hub vs opencode HTTP): lane D may
  discover missing primitives; keep each adapter optional and degrade per harness.
