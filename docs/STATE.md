# Kirino working state

- Repo `~/projects/kirino`, branch `custom`.
- Docs: `docs/MAP.md` (read first), `docs/SPEC.md` (DRAFT), this file (rewrite each session).

## Recent changes

- Kirino uses the pink terminal icon. Round and square launcher assets share the supplied artwork.
- AGY, Codex, and OpenCode have a `/` pill. The typed and tapped menus share one list with Global and agent tags.
- Codex cards display returned tool content and handoff links. The Review chip supports branch and commit targets.
- OpenCode has reversible undo, side questions, usage, chat transfer, and configuration-source settings.
- Codex diagnostics runs the CLI's redacted report. Configuration warnings also appear on that page.
- OpenCode context view: `Context N%` chip above the input, a dialog with used/limit, the compaction
  point, OpenCode's buckets, and `/context`.
- Settings as its own switcher window: the state lives in `SettingsWindow` and is passed from
  `MainActivity`, the switcher's gear follows it, and opening the chat clears it.
- Workspace picker: a workspace's default can be cleared for new chats.
- Build rule unchanged: no builds on the phone; CI builds the signed arm64 release from `custom`
  (`.github/workflows/build.yml`, artifact `kirino-arm64-release`).

## Next

1. Check the Build APK workflow on `custom`. Install the signed artifact when available.
2. On a build: check the slash picker with both entry points, then test Codex cards and review, and OpenCode undo/redo, side questions, transfer, usage and `/context`.
3. Settings window: preferred direction (gear next to the chat handle when there is room), then
   remove the old `ai.antigem` app and refresh backups.
## Rules

- Same keystore for updates, `applicationId` stays `kirino.moe`.
- No builds on this phone; CI builds releases from `custom`.
- Never build release locally, never commit or push without being asked.
