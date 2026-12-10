# Kirino working state

- Main checkout `~/projects/kirino`, branch `custom`, pushed at `fa03dbee`; Build APK run `48453819584` verifies it.
- Docs: `docs/MAP.md` (read first), `docs/SPEC.md` (LOCKED), this file (rewrite each session).

## Recent changes

- Teams drawer: group rows only expand and highlight like an active chat, one "Group chat history" row per group opens the chat, member DM topics load only when expanded, child lines use a drawn 90 degree arrow, and the history row long press renames the chat (blank title shows "Untitled group").
- Teams room: the 3-dot menu anchors to its button, and a member's final words are drawn when the turn items stop at thinking.
- Release crash fixed: the minified `ChatScreen` call overflowed the 8-bit invoke range count (256 wraps to 0, ART VerifyError). Six drawer values became one `DrawerFilters`; the build now uploads the R8 mapping for retracing.
- Drawer filter pills: reorder (up/down arrows, All movable) and wrap to lines from ⋮ → Filter tabs; both persist in AuthPreferences.
- Teams navigation: one pending `TeamsLink` carries its origin (outside replaces the stack, inside pushes), Back at the root closes the page, Needs links show the Needs sheet.

## Validation pending

- CI build of `fa03dbee`; then the user installs the APK and checks the filter sheet, Teams rows, rename, and the answer rendering.

## Next

1. Teams sidebar extraction: shared top bar, then the drawer host, then hoist it to MainActivity.
2. Keep Teams sessions out of the All list (a future setting or default).
3. Member model strictness: member model first, backups as fallback, manual override still allowed.

## Rules
- Same keystore for updates, `applicationId` stays `kirino.moe`.
- Build loop (user, 2026-12-10): CI is the compiler. Commit, push, watch the Build APK run, fix and push again until green, then hand the user the APK.
