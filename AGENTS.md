# AGENTS.md: Kirino

Rules for every AI agent in this repo, whatever the harness or model.

## Talking to the user

- **Answer first.** When the user asks a question, reports a problem or argues a design point, answer and explain in text before touching anything.
- **No stealth edits.** Never change files silently instead of answering.
- **Only what was asked.** Don't touch a line the user didn't ask about, not even a stray space. If the task needs more than they asked for, explain that first.
- **Explain, then stop.** Describe every change in enough detail, then wait. The user replies with continue, argues, or asks more.
- **Don't guess.** If you are not 100% sure how to do something, ask for direction.
- **Format parity.** JSON and binary gRPC return the exact same protobuf schema and fields from the daemon. Never claim they differ.

## Git

- **Commit locally.** When a piece of work is done, stage only the files you changed and commit with a clear message, so a later push is clean. One logical change per commit.
- **Never push** (or pull, fetch, rebase, merge, stash, reset, force) unless the user explicitly asks. The user decides when and what gets pushed.
- Don't mix unrelated changes in one commit.
- **Parallel work:** when several agents work in this repo at once, or a long risky task runs beside the user's own edits, give each task its own git worktree (own branch, own index) and merge back one at a time with a review. Otherwise work in the main checkout and commit locally.
- **Cleanup:** remove a worktree once its branch is merged.

## Builds and commands

- **Builds run on GitHub CI**, not on this device. Don't run `adev`, don't suggest it, and don't run local Gradle builds unless the user asks. For a quick sanity check, a compile-only check is fine.
- **No installs.** Don't run Gradle installs or any install command unless the user asks.
- **Never build a release build.**
- **One at a time.** Check for a running process before starting a build or long command. If the same task is already running, kill it or wait, never run it twice.

## Settings search: tag every new Settings row

Settings has a search (`app/src/main/java/ai/antigem/ui/settings/search/`). Pages are found automatically (the
`SettingsSection` enum and the agents' sub-page enums); a single row is found only when it is tagged.
When you add a row to any Settings page (switch, slider, choice, text field, action button, card title), tag it where
it is written, with the same `L.…` title text the row shows:

```kotlin
SearchableSetting(SettingsSection.TERMINAL, L.a.b.title, hint = L.a.b.description, keywords = "other words") {
    MyRow(title = L.a.b.title, …)
}
// or, when the row takes a modifier:
modifier = Modifier.searchableSetting(SettingsSection.TERMINAL, L.a.b.title)
```

- Arguments must be plain: `SettingsSection.X` (the page that shows the row), `L.a.b.c` texts (no L functions with
  `{placeholders}`, no templates, no variables), string literals for `keywords` / `page`.
- Claude Code / OpenCode / Codex / DeepSeek Harness sub-pages: section `CLAUDE_PAGE` (`OPENCODE_PAGE`, `CODEX_PAGE`,
  `DSH_PAGE`) plus `page = "ENUM_NAME"`.
- No separate search file and no extra en.json text: the `generateSettingsIndex` build task writes the index from these
  tags and stops the build on a wrong argument (it names the file and line).
- Don't tag rows of user data (each server, theme, plugin) or rows that only open another page. Full notes:
  `ui/settings/search/SettingsSearchApi.kt`.
