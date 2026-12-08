# Kirino working state

- Repo `~/projects/kirino`, branch `custom`.
- Docs: `docs/MAP.md` (read first), `docs/SPEC.md` (DRAFT), this file (rewrite each session).

## Recent changes

- Kirino uses the pixel terminal face icon. Codex and AGY now have Context and More pills, and Codex has Limits.
- AGY, Codex, and OpenCode have a `/` pill. The typed and tapped menus share one list with Global and agent tags.
- Codex cards display returned tool content and handoff links. The Review chip supports branch and commit targets.
- OpenCode has reversible undo, side questions, usage, chat transfer, and configuration-source settings.
- OpenCode Usage, Chat files and Diagnostics use settings cards. Codex Diagnostics shows its CLI report and configuration warnings.
- OpenCode has a `Context N%` chip and a context breakdown behind `/context`.
- Settings shows a gear on the collapsed switcher. The Chat icon closes Settings through its normal unsaved-changes check.
- Workspace picker: the default leads the shortcut row with a label and divider. The list below starts at `~/projects`, followed by its direct subfolders.
- CI builds the signed `kirino-arm64-release` artifact from `custom`.

## Validation pending

- Validate the settings cards and per-tool Kirino MCP profiles on a build, including discovery, allow/deny, and saving access from both harness pages.

## Next

1. The previous signed build passed. The switcher and workspace fixes need a new build when push is authorized.
2. On a build: check the slash picker with both entry points, then test Codex cards and review, and OpenCode undo/redo, side questions, transfer, usage and `/context`.
3. Still pending: switcher gear placement, old AntiGem removal and backup refresh.
## Rules
- Same keystore for updates, `applicationId` stays `kirino.moe`.
- No builds on this phone; CI builds releases from `custom`.
- Never build release locally, never commit or push without being asked.
