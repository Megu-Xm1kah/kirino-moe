# Kirino working state

- Main checkout `~/projects/kirino`, branch `custom`, at `09375437` (merge of the tested release fixes).
- Release worktree `~/projects/kirino-fix-release`, branch `fix/release-settings-capture`, at `c327589e` (Kirino MCP catalog fix, local only).
- Docs: `docs/MAP.md` (read first), `docs/SPEC.md` (LOCKED), this file (rewrite each session).

## Recent changes

- Landed the tested release fixes on `custom` (revert of `b4e8927b` + merge of `fix/release-settings-capture`). CI run 48199356145 succeeded and its APK was checked on the phone.
- Kirino MCP catalog fix: a disabled Flow extension no longer hides every tool in the picker (`c327589e`).
- New launcher logo (cat terminal, navy backdrop) across the adaptive icon, legacy mipmaps and the in-app icon. Source kept in `docs/resources/kirino-logo-source.jpg`.
- Teams redesign, in progress on `custom` as uncommitted edits: rich feed items beside the routing lines.
  - Phase 0: spec locked (`docs/SPEC.md` Teams rules, `docs/teams/03-conversations.md`, `08-ui.md`).
  - Phase 1: `messages` table, schema v7, `ChatItem`, `TeamsDb` queries, `TeamCore.items`.
  - Phase 2: turns store their items (`TurnRunner.newMessages`, `chatItemsOf`), with `TeamsFeedTest`.
  - Phase 3: team chats render items with `MessageBubble`, the text line as fallback.
  - Phase 4: running turns stream into the feed (`TeamCore.liveItems`); no fake-engine test yet.
  - Phase 5: approvals and questions render inline in their chat (`TeamNeeds.forChat` + the existing `NeedRow`).

## Validation pending

- Build and run the Teams changes: migration v6 to v7, tool cards in a group chat, live streaming, and an old chat's fallback.
- Validate the settings cards and per-tool Kirino MCP profiles on a build.

## Next

1. Phase 6: one turn runner shared with Jarvis.
2. Push the Teams branch and let CI build the signed APK for a phone check.

## Rules
- Same keystore for updates, `applicationId` stays `kirino.moe`.
- Never build release locally, never commit or push without being asked.
- Keep `verify/*` and `bisect-*` diagnostic branches separate; never force-push.
