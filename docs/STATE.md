# Kirino working state

- Repo `~/projects/kirino`, branch `custom`. Agent parity changes are local and awaiting validation.
- Docs: `docs/MAP.md` (read first), `docs/SPEC.md` (DRAFT), this file (rewrite each session).

## Done (2026-12-08)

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

1. Run CI after push is authorized. The parity changes have not been compiled or run on a phone.
2. On a build: check Codex live and reopened tool cards, review and diagnostics. Test OpenCode undo/redo with and without files, side questions, transfer, usage and `/context`.
3. Settings window: preferred direction (gear next to the chat handle when there is room), then
   remove the old `ai.antigem` app and refresh backups.
## Rules

- Same keystore for updates, `applicationId` stays `kirino.moe`.
- No builds on this phone; CI builds releases from `custom`.
- Never build release locally, never commit or push without being asked.
