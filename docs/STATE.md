# Kirino working state

- Main checkout `~/projects/kirino`, branch `custom`, clean after the Teams navigation commit (ready to push).
- Docs: `docs/MAP.md` (read first), `docs/SPEC.md` (LOCKED), this file (rewrite each session).

## Recent changes

- Teams navigation: `TeamsNav` hands one pending link to the Teams page, and the link carries whether it came from outside (replace the stack) or inside (push), so Back behaves. The page seeds its stack with it (no Tasks flash), Back at the root closes the page, Needs links show the Needs sheet, and the drawer closes on Teams rows.
- Drawer Teams tree restyled to the subagent language: animated expand/collapse, rotating chevron, count pill, expansion kept across drawer closes. Members expand to New chat plus their DM history; long press opens the member page.
- app_mcp follow-ups: `callMcpInProcess` refuses APP for mini apps too, and `app_navigate` drops a pending Settings page.
- Member faces are the harness mark, or a photo picked through the chat's photo app.
- Kirino MCP fix merged: a disabled or missing Flow extension no longer hides every tool.

## Validation pending

- No build run for the Teams navigation and drawer changes; check group to chat (no Tasks flash), Back from a room, member expansion, and the drawer closing.

## Next

1. Interactive circle crop for the avatar photo.
2. Jarvis: converge `JarvisTasks` onto `TurnRunner`.
3. Decide whether ORCHESTRATOR.md or Jarvis' mission brief owns a manager chat's instructions.
4. Optional: per-member skill isolation.

## Rules
- Same keystore for updates, `applicationId` stays `kirino.moe`.
