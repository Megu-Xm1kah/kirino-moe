# 13 · Per-chat actions: approvals, questions, watchdog

**Goal:** finish shape 1. After A1 a chat keeps its transcript, but everything the backend *does* on a turn still
belongs to the attached chat: approving a tool, answering a question, retrying a stall. A background chat can be
read, prompted through its own backend, but not helped when it waits.

**Scope:** OpenCode first, the same four steps for Claude, Codex and DSH afterwards. `chat_mcp` does not change.

## 1. What is attached-only today

| Field or function | Line | Why it matters |
|---|---|---|
| `_pendingPermissions` | `OpenCodeChatBackend.kt:149` | the screen's approvals; the data is already per transcript |
| `_notice` | `:152` | display only |
| `_contextUsage` | `:97` | display only |
| `turnStartedAt`, `lastActivityAt` | `:246-247` | one pair, for the attached chat |
| `watchdogJob` | `:248` | one watchdog, for the attached chat |
| `replyPermission` | `:1251` | reads `transcript.pendingPermissions[requestId]`, so only the attached chat's |
| `submitChoices` / `cancelChoices` | `:1293`, `:1333` | find the form in the attached transcript only |
| `fail` | `:1040` | uses `attachedId` |

Good news: `OpenCodeTranscript` already holds each chat's `pendingPermissions` and `pendingForms`, so the data is
there. What is missing is finding and acting on it by chat id, and a watchdog per chat.

## 2. Design

| Piece | Change |
|---|---|
| Permission lookup | `transcriptOf(requestId)`: search every transcript's `pendingPermissions` for the request id; answer through the client with that chat's session id |
| Form lookup | search every transcript's `pendingForms` for the form whose tool id matches the `ToolCall`; submit for that chat |
| Watchdog | `watchdogJobs: Map<String, Job>`, `turnStartedAt` and `lastActivityAt` as maps by chat id; `startWatchdog(id)` cancels only its own, `stopWatchdog(id)` on turn end |
| `fail` | `fail(title, e, id)`; the attached chat still reports to the screen flows |
| Screen flows | unchanged: `emitNow()` writes only the attached chat's `_pendingPermissions`, `_notice` and `_isStreaming` |
| Cleanup | a transcript removed by `publishConversations` also drops its watchdog and its turn times |

`_notice` and `_contextUsage` stay attached-only on purpose: they are display, and opening the chat reloads them.
That is stated in the tool docs rather than faked.

## 3. Steps

Done for OpenCode in the first pass: A2.1 (turn clocks and watchdog per chat id), A2.2 (a permission is answered in
whichever transcript holds it), A2.3 (a form likewise, so `chat_answer` needs no private backend). A2.4 needed no
change: `fail` already runs for the attached chat of the backend that sent. Still open: A2.5 for Claude, Codex and
DSH, and `chat_approve` / `chat_reject` for a background chat, because `JarvisController.allPending()` does not scan
`JarvisDriver`'s private backends yet.

1. A2.1: maps for `turnStartedAt`, `lastActivityAt`, `watchdogJob`; `startWatchdog(id)`, `stopWatchdog(id)`; events update the id's entry.
2. A2.2: `replyPermission` by request id across transcripts; the MCP `chat_approve` / `chat_reject` path then works on a background chat.
3. A2.3: `submitChoices` and `cancelChoices` by tool id across transcripts; `chat_answer` then needs no private backend first.
4. A2.4: `fail` takes the id; its error goes to that chat's transcript.
5. A2.5: the same four steps for Claude, Codex and DSH.

## 4. Risks and checks

- **Thread safety:** every map touches on `worker` only, like the transcripts; the watchdog jobs are launched on `backendScope`.
- **No double actions:** after a permission is answered, its entry leaves its transcript; a second answer returns "already answered".
- **Regression:** the attached chat behaves as before; `emitNow` is the only writer of the screen flows.
- **Test:** in a background chat, make it wait on an approval (a command with "ask"), then `chat_approve` from the MCP and read that it continued. Repeat with a question and `chat_answer`. Stall a turn on purpose and see the watchdog retry it without touching the screen.

## 5. Out of scope

Shape 2 (the agent window) and shape 3 (the virtual display), which come after this in
[KIRINO-ULTRA-MAX-MCP.md](../KIRINO-ULTRA-MAX-MCP.md) section 9. `chat_reject` needs a staged approval to be tested,
which touches the permission settings for one test.
