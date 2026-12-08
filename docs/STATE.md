# Kirino working state

- Repo `~/projects/kirino`, branch `custom`, all work committed this session.
- Docs: `docs/MAP.md` (read first), `docs/SPEC.md` (DRAFT), this file (rewrite each session).

## Done (2026-12-08)

- OpenCode context view: `Context N%` chip above the input, a dialog with used/limit, the compaction
  point and OpenCode's buckets, and `/context` in the slash menu and typed. The backend reads
  `GET /experimental/session/{id}/context/usage` on chat open, turn end, model switch and dialog open;
  an OpenCode without the route hides the chip.
- Settings as its own switcher window: the state lives in `SettingsWindow` and is passed from
  `MainActivity`, the switcher's gear follows it, and opening the chat clears it.
- Workspace picker: a workspace's default can be cleared for new chats.
- Build rule unchanged: no builds on the phone; CI builds the signed arm64 release from `custom`
  (`.github/workflows/build.yml`, artifact `kirino-arm64-release`).

## Next

1. Push `custom`; read the Actions log for compile errors in the OpenCode context changes.
2. On a build: check the chip, the dialog buckets, `/context`, and a mid-chat model switch (the
   window limit changes with the model).
3. Settings window: preferred direction (gear next to the chat handle when there is room), then
   remove the old `ai.antigem` app and refresh backups.
4. Commit and push only when asked.

## Rules

- Same keystore for updates, `applicationId` stays `kirino.moe`.
- No builds on this phone; CI builds releases from `custom`.
- Never build release locally, never commit or push without being asked.
