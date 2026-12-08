# Kirino working state

- Repo `~/projects/kirino`, branch `custom`, HEAD `5adf8dde`, all work uncommitted.
- Docs: `docs/MAP.md` (read first), `docs/SPEC.md` (DRAFT), this file (rewrite each session).

## Done

- Rebrand to Kirino, updater off, crash link, Updates page removed, Kirino Beta label kept.
- Slash commands: 13 in prefs, 8 recovered from the old app, `/school` paths fixed.
- Workspace list: Go bridge lists only `~/projects` and its folders, `~/...` names, hide endpoint and long-press.
- Attachment sheet: 2x2, no subtitles, Camera, Photo, Storage, In-app Files.
- Attachment pickers: package setting per photo and file, system picker as fallback.
- Launch toast about disabled analytics removed.

## Next

1. Verify the star in Select Workspace and the new-chat default on a build.
2. Verify the file-driven slash commands (`~/.antigem/commands/`) on a build.
3. Icon, fresh backups, remove the old `ai.antigem` app.
4. Commit the rebrand when asked.

## Rules

- Same keystore for updates, `applicationId` stays `kirino.moe`.
- No builds on this phone; CI builds releases from `custom`.

## Next: Settings as its own switcher window (agreed 2026-12-08)

- Settings is a full-screen dialog inside the chat today, so the floating switcher cannot see it as a window.
- Plan: give it its own `AppViewMode` entry, a gear handle in the switcher, back returns to the chat, and a
  preferred direction setting (the gear sits next to the chat handle when there is room, else above or below).
- Touch points: `MainActivity` (switcher items and view mode), `ChatScreen` (`showSettingsDialog`), `SettingsDialog`
  (the dialog becomes a screen), `FloatingSwitcherWidget` (the gear item).
