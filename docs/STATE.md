# Kirino working state

- Main checkout `~/projects/kirino`, branch `custom`; the last pushed build is `fa03dbee` (Build APK run `48453819584`).
- Docs: `docs/MAP.md` (read first), `docs/SPEC.md` (LOCKED), this file (rewrite each session).

## Recent changes

- app_mcp (kirino MCP, `/kirino/opencode`): the page-moving tools now wait for the UI and report `shown` / `opened` / `waited_ms` instead of claiming success. New `app_back` (same step as Back, through the Settings dialog's `SettingsBackGuard`) and `app_wait`. `app_screen` and `app_state` gained `foreground` and `overview_open`, `app_state` also `settings_open`, published by the new `data/app/AppUiState.kt` from MainActivity's `onResume`, `onPause`, and the page overview.
- Teams drawer: group rows only expand and highlight like an active chat, one "Group chat history" row per group opens the chat, member DM topics load only when expanded, child lines use a drawn 90 degree arrow, and the history row long press renames the chat (blank title shows "Untitled group").
- Teams room: the 3-dot menu anchors to its button, and a member's final words are drawn when the turn items stop at thinking.
- Release crash fixed: the minified `ChatScreen` call overflowed the 8-bit invoke range count (256 wraps to 0, ART VerifyError). Six drawer values became one `DrawerFilters`; the build now uploads the R8 mapping for retracing.
- Drawer filter pills: reorder (up/down arrows, All movable) and wrap to lines from ⋮ → Filter tabs; both persist in AuthPreferences.

## Validation pending

- The app_mcp change is committed locally, not pushed. No local build (user: CI is the compiler). Once pushed: watch Build APK, then install and try `app_back`, `app_wait`, and the `shown` fields.
- `app_back` cannot reach the Settings dialog when it is shown by the floating chat window (no `SettingsBackGuard` there).

## Next

1. app_mcp Phase 2: live UI (snapshot, refs, click, type, scroll, input lock). Then the command registry.
2. Teams sidebar extraction: shared top bar, then the drawer host, then hoist it to MainActivity.
3. Member model strictness: member model first, backups as fallback, manual override still allowed.

## Rules
- Same keystore for updates, `applicationId` stays `kirino.moe`.
- Build loop (user, 2026-12-10): CI is the compiler. Commit, push, watch the Build APK run, fix and push again until green, then hand the user the APK.
