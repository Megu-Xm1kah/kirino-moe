# Kirino working state
- Main checkout `~/projects/kirino`, branch `custom`; the last pushed build is `fa03dbee` (Build APK run `48453819584`).
- 2026-12-18 fx through `73439b47` on custom. InstaBox compiled the Android changes and passed 43 focused tests. Astra cleared the last disconnect finding. No push or phone UI test yet.
- Before cloud chat use, deploy the updated dsh-bridge. Both machines need fx and fx-ds. Cloud Teams tools stay disabled to keep phone credentials local. Test both targets in the signed app.

## Cloud Desktop, 2026-12-14

- Local through a62af485 on custom. No push or Android build. One combined review, implementation fixes for all six findings.
- Settings → X11 Desktop → Cloud Desktop opens a separate window. Enter the machine name and a fresh InstaBox key with machines:read and machines:write. Start the remote desktop first. Keep credentials out of chat.
- Chromium simulation passed Watch, Trackpad, F12, rotation, unsupported resize and navigation to the Disconnect handler. The earlier live prototype tested InstaBox separately.
- Pending GitHub CI and device checks include key storage, machine resume, cancelling startup, Disconnect, 30 minute expiry, keyboard, rotation, backgrounding, Recents and process isolation.

- Earlier handoff including automation, chat tools, Teams, live UI and open validation items is preserved at 74ffd1db:docs/STATE.md.

## For the Teams session

- The DS member's team token is written into its persona text on this device (`company.json.globalTools = {"DSH": "allowed"}`), and `team_message` now redacts secrets like `team_note` did. Moving the token out of the prompt is theirs to pick up.

## Next
0c. Floating window: a drag handle at the top center moves the card (96 px always kept on screen); tapping the handle toggles resize mode with four corner grips (220 dp minimum, smooth). Size and place persist in `floating_chat` prefs and are clamped to the screen on restore. A floating-window icon in every chat header (between the workspace pill and the shortcuts) opens the current chat in the window without an agent. Minimize now leaves a round Kirino bubble over other apps (`FloatingChatBubble`, a plain overlay window like the pet's, draggable with a snap from the pet's `Spring1`, place kept in prefs); tapping it summons the window back, and opening the window hides it. It is the first user of the shared `ui/overlay/Overlay.kt` helper (window params, overlay permission, inset-aware screen area, add/update/remove); the pet, Jarvis, voice and netcap adopt it one at a time after a build. Next: verify the bubble live, then plan B (the chat itself in an overlay window).
0a. MCP grants refresh (2026-12-11): saving the Ultra Max picker on OpenCode toggles the `kirino` server off and on so the running connection lists the new grants, except while a turn is active (then they apply at the next chat start) or when the server is off (they are kept for when it is turned on). DSH keeps a server's `disabled` flag when the picker saves it. `chat_open_window` was checked live: `launched: true` and the main window's chat did not move, so W4-A holds while the floating window is in front (`foreground` goes false, as documented).
0b. Shape 2: W1 is in (`docs/chat_fixes/15-agent-window.md`): the page, back and Settings requests have a main and a floating slot, the floating window consumes its own and publishes `AppUiState.floatingPage`, `ChatScreen` takes its `surface`, and the app tools take `surface`. W2 and W3 are written too: the window takes a `chat_id`, handles `onNewIntent`, drops `noHistory`, and `chat_open_window(id)` launches it. Next W4 (split the state), which lets the two windows show different chats: W4-A is written, a second `ChatViewModel` for the floating window in its own `ViewModelStore`, with the app tools resolving it for `surface: floating` and the global tool-detail handler taken only by the first. Its cost is duplicated init side effects (network callback, crash breadcrumb, ChatTails), to check on a running window; W4-B (per-window sessions, multiplexed backends) is the end state.
0. AGY per-chat actions: plan in `docs/chat_fixes/14-agy-per-chat-actions.md`. Slices 1 to 3 are written (approvals by id through `resolvePermissionOf` in `chat_approve`/`chat_reject`, questions by id through `answerChoicesOf` in `chat_answer`, and `allPending` adding waiting AGY chats from `AttentionHub`); next the watchdog, which needs a stored last prompt per chat. AGY differs from OpenCode: no per-chat stream, the summary stream already knows every cascade's waiting steps, and the single engine makes any off-screen optimistic update a correctness bug.
1. app_mcp Phase 2 live UI: 2A, 2B and 2C are in (`app_ui_snapshot` with `nodes`, `app_ui_tap`, `app_ui_swipe`, `app_ui_key`, `app_ui_type`, `app_ui_click`, `app_ui_wait`, `app_ui_find`, `app_ui_click_ref`, `app_ui_set_text_ref`; plan in `docs/live-ui-mcp.md`). 2C needs the accessibility service, and the cursor fix still waits for an install. Next the lock.
2. Per-chat actions (A2): plan in `docs/chat_fixes/13-per-chat-actions.md`. OpenCode is done (watchdog and clocks per chat id, permissions and forms answered in whichever transcript holds them); left: the same for Claude, Codex and DSH, and `chat_approve` for a background chat since `allPending()` does not scan the driver's backends. A1 is in (`docs/chat_fixes/12-per-chat-state.md`; OpenCode keeps one transcript per chat and routes every session's events), then A2 (approvals and questions per chat) and shape 2.
3. Teams sidebar extraction: shared top bar, then the drawer host, then hoist it to MainActivity.
4. Member model strictness: member model first, backups as fallback, manual override still allowed.
## Rules
- Same keystore for updates, `applicationId` stays `kirino.moe`.
- Build loop (user, 2026-12-10): CI is the compiler. Commit, push, watch the Build APK run, fix and push again until green, then hand the user the APK.
