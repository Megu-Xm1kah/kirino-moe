# ORCH-CONTRACT - cloud orchestration (Phase 0, frozen 2026-12-21)

Phase 0 of [PLAN-CLOUD-ORCH-2026-12-21.md](PLAN-CLOUD-ORCH-2026-12-21.md). This file and
`agy_ide_bridge/pkg/cloudmcp/orch_types.go` are the frozen interface between the swarm lanes: only the
orchestrator changes them. Base: `origin/custom`. Every lane works in its own worktree and does not push.

## 1. MCP tool surface (`/mcp/cloud`)

Existing tools keep their names and shapes: `cloud_chat_list`, `cloud_chat_new`, `cloud_chat_prompt`,
`cloud_chat_status`, `cloud_chat_messages`, `cloud_chat_model`.

New tools (lane C):

| Tool | Arguments | Result |
|------|-----------|--------|
| `cloud_chat_stop` | `id`, `agent` | `{"id","agent","stopped":bool,"state"?, "note"?}` - `stopped:false` plus a note when the harness has no stop |
| `cloud_chat_children` | `id`, `agent`? | `{"children":[ChatRecord...]}` newest first, from the registry |
| `cloud_inbox_list` | `parent`?, `include_acked`? | `{"entries":[InboxEntry...]}` newest first |
| `cloud_inbox_read` | `id` | one `InboxEntry` (marks nothing) |
| `cloud_inbox_ack` | `ids` (array of string) | `{"acked":<int>}` |

`Session` is parent-aware: `Session.Parent` (JSON `parent,omitempty`) is the parent chat id when the
harness knows it. `NewParams.Parent` carries `cloud_chat_new`'s new optional `parent` argument; the server
records it in the registry, the harness adapter uses it when it can.

`Harness.Stop` is **not** added to the interface: `Stopper` (below) is optional, so existing adapters keep
compiling and a harness without it degrades with an explicit message.

## 2. Records (wire format = Go JSON)

`ChatRecord` - one orchestrated chat in the daemon registry:

```json
{"id":"ses_abc","agent":"opencode","workspace":"/data/workspace/x","parent":"ses_parent",
 "title":"Fix tests","state":"running","updated_at":1766000000000,"model":"gpt-5"}
```

`state` is one of `running`, `waiting`, `idle`, `error` (empty = unknown). `updated_at` is unix ms.

`InboxEntry` - one callback waiting for an orchestrator chat:

```json
{"id":"cb_1","chat_id":"ses_child","parent":"ses_parent","kind":"finished",
 "summary":"reply done: 2 files changed","created_at":1766000000000,"acked":false}
```

`kind` is one of `finished`, `waiting`, `error`.

## 3. Shared Go types

`agy_ide_bridge/pkg/cloudmcp/orch_types.go` (lane P0) holds `ChatRecord`, `InboxEntry`, `ChatIndex`,
`MessageInbox`, `Stopper`, `HarnessLookup`. Lanes implement against it; nobody edits it.

## 4. Lane interfaces

- **A** `registry.go`: `func OpenRegistry(path string) (*Registry, error)`; `*Registry` implements
  `ChatIndex`. Missing file = empty registry; every write is atomic (temp file + rename) and survives a
  reopen. `Children` returns direct children only, newest `updated_at` first.
- **B** `inbox.go`: `func OpenInbox(path string) (*Inbox, error)`; `*Inbox` implements `MessageInbox`.
  `Add` fills `ID` (`cb_<n>` counter or random) and `CreatedAt`. Plus callback delivery:
  `func RunCallbacks(ctx context.Context, index ChatIndex, inbox MessageInbox, lookup HarnessLookup, every time.Duration)`
  and `func TrackStates(ctx context.Context, index ChatIndex, inbox MessageInbox, lookup HarnessLookup, every time.Duration)`.
  `TrackStates` polls registry chats in `running`/`waiting`, updates their state, and on settling to
  `idle`/`error` queues one `finished`/`error` entry for the parent. `RunCallbacks` prompts a parent session
  only while it is idle, then acks the entry; a busy or unknown parent is retried later. Callback text, the
  same structure the phone writes and parses: `[from <agent> chat <chat_id>] [callback] settled: <title>\nchat: <chat_id>\nstatus: <state>\n[waiting: <waiting_on>\n]Details: chat_status with id <chat_id>; continue: chat_prompt with id <chat_id>.`.
- **C** `server.go`, `tools.go`, `types.go`: `func (s *Server) SetOrchestration(index ChatIndex, inbox MessageInbox)`
  before serving; also upserts records on `cloud_chat_new` and refreshes state on status/prompt; `cloud_chat_list`
  merges the harness parents it sees into the registry (fills only a missing parent, never overwrites one). `Session.Parent`.
- **D** `pkg/agy/cloud_orch.go`, `pkg/claude/cloud_orch.go`, `pkg/fx/cloud_orch.go`: harness adapters
  (`NewOrchCloud(manager)` + `Name/List/New/Prompt/Status/Messages/Model` and `Stop` when possible),
  `var _ cloudmcp.Harness` / `var _ cloudmcp.Stopper`. Keep each adapter optional: a missing primitive
  returns a clear error instead of failing the daemon.
- **E** `app/src/main/java/ai/antigem/data/remote/CloudOrchRegistryClient.kt` (new) + a small merge hook in
  `AgyChatBackend.kt`: pull the snapshot, merge idempotently by chat id, never duplicate a conversation.
- **F** `cmd/dsh-bridge/main.go`, `cmd/dsh-bridge/cloud_mcp_test.go`: wire registry + inbox + callbacks +
  `/api/cloud-orch/`, then one `go test ./...` and `go vet ./...`.

## 5. Daemon <-> app sync

Served by dsh-bridge (lane F wires it), authenticated like every `/api/*` route with the daemon token:

- `GET /api/cloud-orch/snapshot` -> `{"now":<ms>,"registry":[ChatRecord...],"inbox":[InboxEntry...]}`
  (all records; unacked inbox entries). The app merges idempotently by `id`.
- `POST /api/cloud-orch/ack` body `{"ids":["cb_1"]}` -> `{"acked":1}`; unknown ids are ignored.

Errors are JSON `{"error":"<code>: <detail>"}` with 400/401/500.

## 6. Error semantics (fail fast, never queue)

- Phone-only tools: the daemon relay keeps answering `503` with `phone_mcp_relay_offline` (existing
  `mcp_relay.go`); a tool that needs the phone returns `phone_offline: <what>` as its error text. No call
  waits for the phone to come back.
- Harness feature missing: `unsupported: <agent> cannot <what>`.
- Unknown chat: `not_found: <id>`; unknown agent: `unknown agent: <name>`.
- Store failure: `registry: <err>` / `inbox: <err>`.
- MCP protocol errors stay `-32602` for malformed arguments; execution failures are tool results with
  `isError: true`.

## 7. Lane acceptance

- A: `go test ./pkg/cloudmcp -run Registry`; atomic write + reopen covered.
- B: `go test ./pkg/cloudmcp -run 'Inbox|Callback'`; delivery only to idle parents, ack after prompt.
- C: `go test ./pkg/cloudmcp` (its own tests: tool schemas, dispatch, no-store errors).
- D: `go test ./pkg/agy ./pkg/claude ./pkg/fx` (+ compile of the whole bridge).
- E: `:app:compileDebugKotlin -PskipRust=true` (unit tests run by the orchestrator).
- F: `go test ./...` and `go vet ./...` in `agy_ide_bridge`, green once.
