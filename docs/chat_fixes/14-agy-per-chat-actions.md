# 14 · AGY per-chat actions

**Goal:** the AGY version of [13](13-per-chat-actions.md). An AGY chat that is not on screen can still have its
approval, its question and its stall handled.

**What the mapping found:** AGY is not OpenCode with another name. The app has one screen slot, one
`TrajectoryEngine`, and one stream subscription, and the stream is opened only for the attached chat. A background
AGY chat has no frames at all, only summary rows. But the summary stream already knows what every cascade waits on:
`AttentionHub` keeps `waiting_steps` per cascade with `stepIndex`, `trajectoryId` and kind (approval or question).
So detection is global and answering is what is missing.

## 1. What is attached-only

| Thing | Where | Note |
|---|---|---|
| `_currentConversation`, `_messages`, `_isStreaming` | `AgyChatBackend.kt:62,65,103` | the screen's slot |
| `pendingApprovals` | `:94-101` | a projection of the attached feed, questions dropped |
| `trajectoryEngine` | `:81` | one engine, reset per attach |
| `activeStreamConversationId` | `:725` | the only streamed chat |
| stream-local watchdog | `:1536` | exists only while the attached chat streams, never retries a stalled turn |
| questions | none | a question lives in `_messages` as `ASK_CHOICE` + `AWAITING_CHOICE` |

## 2. What already works by id

- `hub.handleCascadeUserInteraction(cascadeId, stepIndex, trajectoryId, ...)` answers an approval or a question for any cascade.
- `hub.cancelCascadeInvocation(id)`, `hub.sendUserPrompt(id, ...)`, `hub.startCascade(id, ...)`.
- `JarvisTasks.resolveAgy(chatId, ...)` for AGY tasks, through a polled cache of the trajectory.

## 3. What breaks off screen

1. `approveAndExecuteTerminalTool`, `rejectTerminalTool`, `submitUserChoices`, `skipUserChoices` and
   `cancelUserChoices` start from `_currentConversation`, so a background chat's answer goes to the attached cascade.
2. Their optimistic update runs on the single engine, and `toChatMessages(convId)` re-tags every step with the id
   passed, so a background update would overwrite the on-screen feed with relabelled steps.
3. `pendingQuestions()` is typed `backend: ClaudeChatBackend`, so an AGY question cannot even be represented.
4. `allPending()` has no branch for a merely listed, running AGY chat.
5. Nothing removes a background approval after it is answered, and nothing re-reads the chat.

## 4. Plan, smallest first

Slice 1 is done: `AgyChatBackend.resolvePermissionOf(chatId, toolCall, allow, scope, reason)` sends the hub call to that chat, keeps the on-screen path for the chat on screen, and `chat_approve` / `chat_reject` fall back to it for an AGY chat the pending list does not scan (the waiting call is read from the chat's messages). It refuses when the call has no trajectory id yet.

Slice 3 is done: `allPending()` now adds a waiting AGY chat from `AttentionHub`'s summary rows (step index and trajectory id included) when no other source already covers it, so an approval of a merely listed chat is offered without polling its trajectory.

Slice 2 is done: `AgyChatBackend.answerChoicesOf(chatId, toolCall, messageId, responses, summary)` answers through the hub for a chat that is not on screen (the on-screen path is unchanged), and `chat_answer` uses it, so an AGY question no longer needs the chat to be open.


1. **Approvals by id**: add `AgyChatBackend.resolvePermissionOf(chatId, toolCall, allow, scope, reason)`. Hub call with
   `cascadeId = chatId`; the engine update and the screen flows only when `chatId == activeStreamConversationId`.
   Wire `ChatMcp.chat_approve` / `chat_reject` to it for AGY chats that are not on screen, finding the waiting
   `ToolCall` in `chat_messages`.
2. **Questions by id**: add `answerChoicesOf(chatId, toolCall, responses, summary)`, same guard. Generalize
   `PendingQuestion` from `backend: ClaudeChatBackend` to a chat id plus an answer closure, so
   `ChatMcp.chat_answer` needs no AGY exception.
3. **Pending list**: `allPending()` gains a branch over running AGY chats that are not on screen, reading
   `AttentionHub` instead of polling the trajectory.
4. **Watchdog**: `turnStartedAt` / `lastActivityAt` / `watchdogJobs` by chat id, fed by the summary row (running,
   step count) since there are no frames. On a quiet waiting turn, `cancelCascadeInvocation(id)`, then re-send the
   stored last prompt. This needs `lastPrompt` per chat, which nothing stores today.
5. **Cleanup**: `detach()` and conversation delete drop the id's entries.

## 5. Risks

- The optimistic guard is a correctness requirement, not display: an engine update for the wrong id corrupts the feed.
- Answering needs `(stepIndex, trajectoryId, interactionType)`; the summary carries the step and often the trajectory, otherwise the trajectory read supplies it.
- Cloud chats may be summary-only; the watchdog should treat them that way.
- `ChatSessionStore`, `PendingQuestion`, `AttentionHub` and `JarvisController` are shared: coordinate before touching.

## 6. Out of scope

Shape 2 and shape 3 ([KIRINO-ULTRA-MAX-MCP.md](../KIRINO-ULTRA-MAX-MCP.md) section 9), and the Teams work the other
session owns.
