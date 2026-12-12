# Kirino working state

- Main checkout `~/projects/kirino`, branch `custom`; the last pushed build is `fa03dbee` (Build APK run `48453819584`).
- Docs: `docs/MAP.md` (read first), `docs/SPEC.md` (LOCKED), this file (rewrite each session).

## Recent changes

- app_mcp (kirino MCP, `/kirino/opencode`): the page-moving tools now wait for the UI and report `shown` / `opened` / `waited_ms` instead of claiming success. New `app_back` (same step as Back, through the Settings dialog's `SettingsBackGuard`) and `app_wait` (a page, a Settings page, or both). `app_screen` and `app_state` gained `foreground`, `overview_open` and `settings_section`, `app_state` also `settings_open`, published by the new `data/app/AppUiState.kt` from MainActivity and from `SettingsDialog` (`currentSection`).
- Teams drawer: group rows only expand and highlight like an active chat, one "Group chat history" row per group opens the chat, member DM topics load only when expanded, child lines use a drawn 90 degree arrow, and the history row long press renames the chat (blank title shows "Untitled group").
- Teams room: the 3-dot menu anchors to its button, and a member's final words are drawn when the turn items stop at thinking.
- Release crash fixed: the minified `ChatScreen` call overflowed the 8-bit invoke range count (256 wraps to 0, ART VerifyError). Six drawer values became one `DrawerFilters`; the build now uploads the R8 mapping for retracing.
- Drawer filter pills: reorder (up/down arrows, All movable) and wrap to lines from ⋮ → Filter tabs; both persist in AuthPreferences.

## Validation pending

- `app_toast` (a short line inside the app) and `app_command` (`new_chat`, `new_chat_agent`): the first closes the visible half of the app tools, the second is Phase 1's command registry; both report whether they applied.
- chat_mcp lifecycle (tested live on 2026-12-10): `chat_delete`, `chat_rename` and `chat_archive` work by id; `chat_search` finds chats; `chat_model` switches a chat's model and back without the screen moving; `chat_approve` on a chat with nothing waiting says so. A chat started with no prompt (an empty `chat_new`) is not in the list yet, so the lifecycle tools cannot resolve it until its first turn.
- Delete recovery (2026-12-10): deleting a chat left the page on "Unable to Load Chat · Session not found" when the app was pointing at it (the user tapped the deleted row, or the selection lagged). `chat_delete` now starts a new chat of that agent when the app still points at the deleted id; `app_command(new_chat)` recovered the page at the time.
- `chat_model(id, model)` (chat_mcp): changes one chat's model by id, with no default to the chat on screen, and reports whether a running turn survived the switch (`busy_before`, `turn_kept`), so the question is answered by a measurement instead of a guess. On 2026-12-10 `app_command(model)` was removed after it switched the model of whichever chat was on screen (another session's) and interrupted that chat's step.
- Live UI 2C (`app_ui_find`, `app_ui_click_ref`, `app_ui_set_text_ref`): element refs from the app's accessibility tree, the element's own click or a tap in its middle, `ACTION_SET_TEXT` for fields. Written blind: CI compiles it, the phone has not proven the tree.
- Live UI 2B (`app_ui_type`, `app_ui_click`, `app_ui_wait`): paste through the clipboard and Ctrl+V, a click that reports whether the page changed, and a wait for a page change or for the picture to change.
- Live UI 2A (`app_ui_snapshot`, `app_ui_tap`, `app_ui_swipe`, `app_ui_key`): the picture comes from `PixelCopy` at up to 1000 px wide, taps and swipes use its pixels and are dispatched on the main thread, and the tools say why when the app is not in front or has no window.
- One streaming chat per OpenCode backend (A1): `OpenCodeChatBackend` keeps a transcript per chat (`transcripts`, at most 8), `handleEvent` routes every session's events to its own transcript instead of dropping them, and only the attached chat's reach the screen. `detach()` no longer wipes the transcript, so a chat left for another agent keeps its turn. Approvals, questions, notices and the watchdog stay attached-only (A2).
- MCP picker: `KirinoUltraMaxHero` first on OpenCode, Codex, DSH and AGY, and the free tool picker on DSH and AGY, so Ultra Max reaches every agent. Profiles `dsh` and `agy` are in `KirinoMcpAccess.Profile`. `McpServerRow` now draws all four agents, AGY included (its URL, headers, cwd, error and tools accordion are the details slot); the picker shows colored tags per tool and per group with counts (Access: Reads or Writes; Surface: App, Chats or Screen; Private), `x/y` instead of a sentence, a chevron instead of Show/Hide tools, and one-line tool descriptions. `app_ui_scroll(ref, direction)` scrolls with the element's own action and drops the refs, and nodes say `scrollable`. The picker keeps four controls on one scrolling line, groups have an icon and a chevron, no per-group select buttons, and a tool description shows up to three lines.
- chat_mcp reads and answers: `chat_list` rows carry `parent` for a subagent chat, `chat_messages` can include the thinking text (`include_thoughts`), and `chat_answer` answers the question a chat waits on (option text or id, or a written answer; a background chat needs a live backend, AGY only on screen).
- `chat_open` and `chat_fork` (chat_mcp): show a chat or a copy of it; both move the page, and the empty-chat gap is closed by a registry of chats `chat_new` started (`chat_open` refuses one with no session). Catalog and recipes: `docs/KIRINO-TOOLS.md`.
- `chat_mcp` (new group in the kirino endpoint, `/chat`): `chat_list`, `chat_status`, `chat_messages`, `chat_prompt`, `chat_stop`, `chat_new`. Prompts and new chats go through `JarvisDriver` (a private backend per chat), so the page does not move; `JarvisDriver.create` adds the headless start.
- The Settings page reporting is committed locally, not pushed. The first app_mcp pass (`6b097a49`) was installed and tested on 2026-12-10: navigate and back land in about 50 ms, and the replies were honest.
- `app_back` cannot pop the Settings dialog when the floating chat window shows it (no `SettingsBackGuard` there), though `app_screen` now names its page.

## For the Teams session

- The DS member's team token is written into its persona text on this device (`company.json.globalTools = {"DSH": "allowed"}`), and `team_message` now redacts secrets like `team_note` did. Moving the token out of the prompt is theirs to pick up.

## Next

0c. Floating window: a drag handle at the top center moves the card (96 px always kept on screen); tapping the handle toggles resize mode with four corner grips (220 dp minimum, smooth). Size and place persist in `floating_chat` prefs and are clamped to the screen on restore. A floating-window icon in every chat header (between the workspace pill and the shortcuts) opens the current chat in the window without an agent. Next: the minimize button (currently does nothing) becomes an overlay bubble, then the bubble summons the window (plan A, then B).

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
