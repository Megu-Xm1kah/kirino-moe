# 15 · Shape 2: the agent window

**Goal:** a second rendered chat the agent owns, visible at the same time as the user's main chat, without moving
the main window. The floating chat is the host.

**What it is not:** a second app (that is shape 3, a virtual display). It is one more chat surface in the same
process.

## 1. What the floating window is today

- A translucent `ComponentActivity` (`FloatingChatActivity.kt:40`) that shows the same `ChatScreen` with
  `isInFloatingWindow = true`, as a 92%-height card with a scrim to dismiss it.
- It uses the **same** `ChatViewModelHolder` instance as MainActivity (`FloatingChatActivity.kt:42`,
  `MainActivity.kt:64`), so the same `ChatSessionStore`, the same six backends, the same current chat.
- It has its own page mode (`FloatingChatActivity.kt:128`), drawer, and a fallback `SettingsWindow`
  (`SettingsWindow.kt:12-18`), but selecting a chat in either window moves both.
- Manifest: `singleInstance`, `noHistory`, `taskAffinity=""`, no `onNewIntent`
  (`AndroidManifest.xml:287-297`). So it dies when the user leaves it, and a new launch intent while it exists is
  dropped.

## 2. Why a plain second window is not enough

`ChatViewModel` is process-global, so two windows share one input, one attachments list, one selected model, one
draft map, and one attached chat per backend. Concretely:

- Drafts: both inputs read the same map and write it back (`ChatScreen.kt:1056-1099`); last writer wins.
- One streaming player: `byAgent` follows the single `currentConversation` (`ChatViewModel.kt:97-99`, `248`).
- One request slot: `requestedViewMode` and `requestedBack` are consumed only by MainActivity
  (`MainActivity.kt:268-332`), while `requestedSettingsSection` is consumed by **every** composed `ChatScreen`
  (`ChatScreen.kt:654-660`), so a request can open two windows or lose the race.
- One foreground: `AppUiState.foreground` goes false as soon as the floating window covers MainActivity
  (`MainActivity.kt:1445-1448`), which turns off the live UI tools even though a chat is visible.
- Globals set once in `ChatViewModel.init` (`:106-111`, `:2049-2062`): `ToolDetailRequests.handler`,
  `CrashBreadcrumbs.chatAgent`, `ChatTails.init`, every backend start and the network callback. A second view model
  would take some of them over.

## 3. Plan, smallest first

**W1 · Address a surface, not the app.** Done: `ChatViewModel.Surface` (`MAIN`, `FLOATING`) and a second slot for
each request (`requestedViewModeFloating`, `requestedBackFloating`, `requestedSettingsSectionFloating`). MainActivity
consumes the main slots, the floating window consumes its own, `ChatScreen` takes the `surface` it belongs to, and
the page tools take `surface` (`main` by default). The floating window publishes its page in
`AppUiState.floatingPage`, so `app_navigate` can wait for it. This fixes the races on its own and is worth shipping
even if shape 2 stops here.

**W2 · A chat id for the window.** Done: `FloatingChatActivity.intent(context, chatId)`, a `chat_id` extra read in
`onCreate`, `onNewIntent` selecting the new chat, and `noHistory` set to false so an agent's window is not finished
when the user switches apps. It still shows the chat through the shared store, so both windows follow it until W4.

**W3 · `chat_open_window(id)` in `chat_mcp`.** Done: it starts the floating activity with the id and reports
`launched`. A background launch can be refused by Android; the tool then says so instead of pretending. A
`PendingIntent` path like `AntiGemService.kt:263-266` is the fallback if that happens.

**W2b · Draggable card.** The floating card has a small handle at its top center: dragging it moves the card, and at least 96 px stays on screen. It is still an activity card, not an overlay bubble.

**W2e · Minimize to a bubble.** Minimizing (the header button or Back) shows a round Kirino logo over other apps and closes the window; tapping the bubble summons the window back. It is a plain overlay window (`FloatingChatBubble`, like the pet's outside windows, no service), draggable with a snap driven by the pet's own `Spring1` (fling speed carried in), and its place is kept in `floating_chat` prefs. It needs the overlay permission; without it, minimize just closes the window. It lives as long as the app process. It is the first user of `ui/overlay/Overlay.kt`, the shared window helper (params, permission, screen area, add/update/remove); the pet and Jarvis adopt it one at a time after a build.

**W2d · Header shortcut.** Every chat's header shows a floating-window icon between the workspace pill and the chat shortcuts; it opens the current chat in the window. It is hidden inside the window itself and when the chat has no id yet. The pill moves left by the icon's width on its own.

**W2c · Resizable card.** Tapping the drag handle toggles resize mode: four corner grips then resize the card (220 dp minimum), the grabbed corner follows the finger, and the keyboard shrinking the space shrinks the card. The grips are hidden outside that mode so they never sit over the chat's buttons. Size and place are saved in `floating_chat` prefs and restored on the next window, clamped to the current screen.

**W4 · Separate state.** Two designs:

| | A. A second ChatViewModel | B. One VM, per-window sessions |
|---|---|---|
| How | a second `ViewModelStore` in `ChatViewModelHolder` (`get(app, "floating")`) | a session object per window (drafts, attachments view, request inbox, target chat) plus backends multiplexed by chat id |
| Cost | duplicate `init` side effects, duplicate bridge and hub connections, two `AgyChatBackend`s | copy `OpenCodeChatBackend`'s `transcripts` + `attachedId` to every backend, and thread a `CompositionLocal` session through `ChatScreen` |
| Risk | globals stolen, double network callbacks | large, touches every backend |

W4-A is written: `ChatViewModelHolder.getFloating` keeps a second `ChatViewModel` in its own `ViewModelStore`,
`FloatingChatActivity` uses it, the app tools resolve the floating view model for `surface: "floating"`, and
`ToolDetailRequests.handler` is taken only by the first view model so the second cannot steal it. `app_screen` and
`app_state` take `surface` too, so each window's page and chat can be read and compared. Still duplicated:
the network callback, the crash breadcrumb and `ChatTails.init` run twice; that is the cost of A, to verify on a
running window. B is the end state if that cost shows.

## 4. Traps to check

- `ToolCallExpansionCache` has one `activeChatId`; a second window on another chat clears the first's open cards.
- `selectedModelId` is per backend, not per window, so both windows show the same model.
- `JarvisController.screen` has one writer, MainActivity, so `chat_open`'s `opened` check can time out while only
  the floating window is alive (`ChatMcp.kt:344-346`).
- TalkBack: each window announces from its own seen-state; two visible windows can repeat.
- Focus and IME: one focused activity at a time; the floating window takes focus when it launches.

## 5. Tests

1. Open the floating window while the main chat streams, and confirm the main chat keeps its live view.
2. `app_navigate` with `surface: "main"` while the floating window is up, and the reverse.
3. Two different chats visible at once, each with its own draft and attachments (only after W4).
4. Close the floating window, and the main window is unchanged.

## 6. Out of scope

Shape 3 (virtual display) and the remaining shape 1 work ([14](14-agy-per-chat-actions.md),
[13](13-per-chat-actions.md)).
