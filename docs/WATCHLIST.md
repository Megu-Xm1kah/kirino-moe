# Kirino watchlist

Things to check on the next build, in order. Mark each one when it passes.

## 2.0.8 rebuild (first start)

- [ ] Launch: no "analytics disabled" toast.
- [ ] New chat: the workspace picker does not force itself; the chip reads `~/projects` or the starred folder, not `bin`.
- [ ] Select Workspace: only `~/projects` and its folders, names start with `~/`. Long-press removes one from the list (the folder stays on disk). The star sets where new chats start.
- [ ] Settings → Files in other apps: the Attachment pickers card; set a package, then Photo opens that app, and a wrong package falls back to the system picker.
- [ ] `+`: 2 by 2 sheet, Camera, Photo, Storage, In-app Files, no descriptions.
- [ ] Type `/`: the 13 commands show. Edit `~/.antigem/commands/school.md` in the terminal, reopen `/`, the description changes without a restart.
- [ ] `~/.antigem/commands` holds one `.md` per command after the first start.

## Known bug in the 2.0.8 build

- The first 2.0.8 build never initialized the file commands, because the preferences were already seeded
  and `CustomSlashCommands.init` returned before creating the folder. Fixed in the next commit: both run on every start.
  The folder was written by hand on 2026-12-08, so a fresh install of the next build finds it already there.

## Later

- [ ] Icon: still the AntiGem icon.
- [ ] Fresh home and projects backups from this environment.
- [ ] Remove the old `ai.antigem` app after the backups.
- [ ] `docs/MAP.md` is regenerated after structural changes.
