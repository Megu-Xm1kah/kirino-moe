# 12 · Chat tools: one streaming chat per backend

**Goal:** a chat keeps streaming while the user reads another one, inside the same agent backend. The chat on screen
today owns the backend's single transcript, so switching away drops its live view until it is opened again (the turn
itself keeps running on the daemon, so nothing is lost, only the live view).

**Scope:** OpenCode first (`OpenCodeChatBackend.kt`, about 1650 lines). Claude, Codex, DSH and Antigravity get the same
shape afterwards, one commit each. The MCP tools (`chat_mcp`) already work per chat through `JarvisDriver`, so nothing
there changes.

**Risk:** medium. The drawer, tasks, Jarvis, Teams and the chat tools all share this backend, and
`OpenCodeTranscript` is not thread-safe. Every touch of a transcript must stay on the backend's single `worker`.

## 1. What is single today

| Field | Line | Meaning |
|---|---|---|
| `transcript` | `OpenCodeChatBackend.kt:172` | The one `OpenCodeTranscript` |
| `attachedId` | `:173` | The chat the screen shows |
| `_messages` | `:88` | The screen's messages |
| `_isStreaming` | `:92` | The screen's streaming flag |
| `_pendingPermissions` | `:149` | Approvals of the attached chat |
| `_notice`, `_contextUsage` | `:152`, `:97` | Attached chat only |
| `turnStartedAt`, `lastActivityAt`, `watchdogJob` | `:246-248` | Attached chat only |

The event stream is already one connection for every session (`start()`, `:367-386`), and `handleEvent` already routes
by `sid` (`:1466-1532`), but it drops everything for a session that is not `attachedId` (`:1490`). That single line is
why a background chat shows nothing until it is opened again.

## 2. Step A1 (this change): transcripts keyed by chat id

1. `transcripts: ConcurrentHashMap<String, OpenCodeTranscript>`, `transcriptOf(id)` lazily creates one per chat, and
   `transcript` becomes `transcriptOf(attachedId)`; every one of the 58 uses gets its id: `transcriptOf(id)` inside
   the methods that take one, `transcriptOf(attachedId)` for the screen flows.
2. `selectConversation(id)`: keep the previous chat's transcript instead of resetting it (`:728`). The new chat's is
   created or reused, `reload(id)` fills it, and the screen flows take what it has.
3. `handleEvent`: replace the drop at `:1490` with a route: `transcriptOf(sid).apply(event)`, then `emitNow(sid)`.
4. `emitNow(id)`: writes `_messages` and `_isStreaming` only when `id == attachedId`, from that transcript's state
   (`messages`, `isTurnActive`). A chat that is not on screen emits nothing and stays live in its transcript.
5. `trimToNewest`, `loadOlder`, `requestToolDetail` and the permission and form calls keep working on the attached
   chat; their off-screen behaviour is step A2.

**Memory:** keep at most `MAX_TRANSCRIPTS = 8`, dropping the least recently active one (not the attached one), and drop
a transcript when its chat leaves `conversations` in `refreshSessions`.

**Unchanged in A1:** `sendMessage(content)` still sends into the attached chat; the agent's own chats go through
`JarvisDriver`'s private backends. Approvals, questions, notices, context usage and the watchdog stay attached-only,
so a background chat shows its stream but its prompts wait until it is opened. That is stated in the tool docs.

## 3. Later steps

- **A2:** `_pendingPermissions`, `_pendingForms`, `_notice`, `_contextUsage`, `turnStartedAt`, `lastActivityAt` keyed
  by chat id, so a background chat's approvals and questions are answerable (`chat_status.waiting` already reads
  `JarvisController.allPending()`).
- **A3:** `watchdogJob` per chat id, so a stalled turn in a background chat is retried instead of only the attached one.
- **A4:** the same shape for Claude, Codex and DSH; Antigravity already streams every cascade through the hub.

## 4. Risks and checks

- **Thread safety:** every transcript read or write stays inside `backendScope.launch(worker)`; a screen flow is only
  written in `emitNow`, which runs there too.
- **Regression:** switching chats must still show the new chat at once (kept tail first, then the load).
- **Two turns at once:** prompt A in the screen, switch to B, prompt B, switch back: both stream, both show, no
  interruption.
- **Cost:** one more prompt per test chat, kept tiny ("Reply with one word").

## 5. Out of scope

- A second window (shape 2) and a virtual display (shape 3) stay in [KIRINO-ULTRA-MAX-MCP.md](../KIRINO-ULTRA-MAX-MCP.md)
  section 9, after this.
- The live UI tools (`app_ui_*`, Phase 2) do not depend on this change.
