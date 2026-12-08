# Kirino working state

- Repo `~/projects/kirino`, branch `custom`.
- Docs: `docs/MAP.md` (read first), `docs/SPEC.md` (DRAFT), this file (rewrite each session).

## Recent changes

- Kirino uses the pink terminal icon. Round and square launcher assets share the supplied artwork.
- AGY, Codex, and OpenCode have a `/` pill. The typed and tapped menus share one list with Global and agent tags.
- Codex cards display returned tool content and handoff links. The Review chip supports branch and commit targets.
- OpenCode has reversible undo, side questions, usage, chat transfer, and configuration-source settings.
- OpenCode Usage, Chat files and Diagnostics use settings cards. OpenCode and Codex share a Kirino MCP picker for the phone's existing tool groups. Codex Diagnostics also shows its CLI report and configuration warnings.
- OpenCode context view: `Context N%` chip above the input, a dialog with used/limit, the compaction
  point, OpenCode's buckets, and `/context`.
- Settings shows a gear on the collapsed switcher. The Chat icon closes Settings through its normal unsaved-changes check.
- Workspace picker: the default leads the shortcut row with a label and divider. The list below starts at `~/projects`, followed by its direct subfolders.
- Build rule unchanged: no builds on the phone; CI builds the signed arm64 release from `custom`
  (`.github/workflows/build.yml`, artifact `kirino-arm64-release`).

## In the tree, uncommitted

- Another session's work: OpenCode Usage / Chat files / Diagnostics cards, `ui/settings/KirinoMcpPicker.kt`, and the
  Codex and OpenCode MCP pages that use it. Leave it alone unless asked to finish or commit it.

## Next

1. The previous signed build passed. The switcher and workspace fixes need a new build when push is authorized.
2. On a build: check the slash picker with both entry points, then test Codex cards and review, and OpenCode undo/redo, side questions, transfer, usage and `/context`.
3. Settings window: preferred direction (gear next to the chat handle when there is room), then
   remove the old `ai.antigem` app and refresh backups.
## Rules

- Same keystore for updates, `applicationId` stays `kirino.moe`.
- No builds on this phone; CI builds releases from `custom`.
- Never build release locally, never commit or push without being asked.
