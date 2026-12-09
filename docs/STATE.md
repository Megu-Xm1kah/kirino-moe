# Kirino working state

- Main checkout `~/projects/kirino`, branch `custom`, at the merge of `fix/release-settings-capture`; CI builds it from the push.
- Release worktree `~/projects/kirino-fix-release`, branch `fix/release-settings-capture`, at `968821a5`, pushed.
- Docs: `docs/MAP.md` (read first), `docs/SPEC.md` (LOCKED), this file (rewrite each session).

## Recent changes

- Kirino MCP fix merged into `custom`: a disabled or missing Flow extension no longer hides every tool in the picker (`c327589e`).
- New launcher logo (cat terminal, navy backdrop): the adaptive icon is padded for masks, and the splash uses it on both Android 12+ and the window background. Source in `docs/resources/kirino-logo-source.jpg`.
- Member faces are the harness mark, or a photo picked through the chat's photo app. The new-chat agent picker and the account avatars use `AgentMark` too.
- Members now live in Settings → Members, a plain page over the existing editor (full-screen dialog). The drawer's filter row has a Teams chip that opens the Teams page.
- Teams rich feed (Phases 1 to 5): items stored per line, live turns, inline approvals, drawn with the normal chat components.
- The Teams database was wiped on 2026-12-09 (every table empty). Restart the app to see the fresh start.

## Validation pending

- Check the CI build of this merge: the Kirino MCP picker, the Teams feed and faces, and the splash.
- Validate the settings cards and per-tool Kirino MCP profiles on a build.

## Next

1. Hide the Teams home and decide where the drawer's Teams chip and the floating switcher go (Members? Tasks?).
2. Track A1: converge `JarvisTasks` onto the shared `TurnRunner`.
3. Finish the shell pass (composer, Teams home).

## Rules
- Same keystore for updates, `applicationId` stays `kirino.moe`.
- Never build release locally, never commit or push without being asked.
- Keep `verify/*` and `bisect-*` diagnostic branches separate; never force-push.
