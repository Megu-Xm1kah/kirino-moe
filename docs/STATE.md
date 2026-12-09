# Kirino working state

- Main checkout `~/projects/kirino`, branch `custom`, pushed at `94a55421`; the drawer filter and Teams sidebar work is uncommitted.
- Docs: `docs/MAP.md` (read first), `docs/SPEC.md` (LOCKED), this file (rewrite each session).

## Recent changes

- Teams sidebar: group rows only expand and highlight like an active chat, one "Group chat history" row per group opens the chat, member DM topics load only when expanded, child rows use the 90 degree corner arrow, and the Teams page fades and rises in instead of snapping. Uncommitted, no build run (no adev, java or SDK in this session).
- Drawer filter pills: reorder (up/down arrows, All movable) and wrap to lines from ⋮ → Filter tabs; the order and the wrap flag persist in AuthPreferences. Uncommitted.
- Teams navigation: `TeamsNav` hands one pending link to the Teams page, and the link carries whether it came from outside (replace the stack) or inside (push), so Back behaves. The page seeds its stack with it, Back at the root closes the page, Needs links show the Needs sheet, and the drawer closes on Teams rows. Committed in `94a55421`.
- app_mcp follow-ups: `callMcpInProcess` refuses APP for mini apps too, and `app_navigate` drops a pending Settings page.
- Member faces are the harness mark, or a photo picked through the chat's photo app.

## Validation pending

- Compile and check the filter sheet and the Teams sidebar on a device; no build toolchain in this session.

## Next

1. Commit and build the drawer filter and Teams sidebar work.
2. Interactive circle crop for the avatar photo.
3. Jarvis: converge `JarvisTasks` onto `TurnRunner`.

## Rules
- Same keystore for updates, `applicationId` stays `kirino.moe`.
