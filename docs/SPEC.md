# Kirino behavior spec

Status: LOCKED

## Purpose

Kirino is the Android fork of AntiGem after the rebrand to `kirino.moe`. It lets users run AI agent CLIs on a phone and work with their chats, projects, and local tools.

## Stack and UI

Cloud Desktop provides an independent, secure remote desktop window with adaptive resolution, live viewing, explicit input control and protected credentials.

The app uses Kotlin and Jetpack Compose. Its main surfaces are chat, settings, the project editor, a terminal, a WebView browser with DevTools automation, a Termux:X11 desktop, and a second virtual screen. Gradle includes `:app` and `:termux-am`. Go provides the IDE bridge and network capture engine.

## Architecture

`AntiGemApplication` initializes app services. `MainActivity` hosts onboarding and the main chat UI. `ChatViewModel` routes requests to agent backends. Those backends connect to agent runtimes through the relevant local, bridge, or remote transport. `LocalEnvironmentManager` manages the embedded Linux environment. MCP servers expose app tools to agents.

## Domain rules

- The Android application ID is `kirino.moe`. Kotlin source and the Gradle namespace use `ai.antigem`.
- Kirino uses the pixel terminal face on a dark background in the launcher and on in-app surfaces that show the app icon.
- Android updates must use the same signing key as the installed Kirino app.
- `version.json` supplies release version data. English strings come from `app/src/main/assets/i18n/en.json`. New searchable settings rows need the tags described in `AGENTS.md`.

## Boundaries

- The in-app updater check is off, and the Updates settings page has been removed. In-app chroot APK lookup is also off.
- Community language packs point to `Megu-Xm1kah/kirino-moe_languages`, which does not exist yet.
- The crash report link opens the fork's GitHub issue form.

## Workspace and chat

- The workspace picker lists `~/projects` first and its direct subfolders below the shortcut row. The default leads the shortcut row with a label and divider. Long-press can hide a folder without deleting it.
- The floating switcher shows a gear while Settings is open. Its Chat icon closes Settings using the existing unsaved-changes check.
- The chat's + menu has four tiles without descriptions: Camera, Photo, Storage, In-app Files.
- Settings → Files in other apps → Attachment pickers names the app the + menu opens, by package, with the system picker as fallback.
- The launch toast about disabled analytics is gone.
- A workspace can be set or cleared as the default for new chats. Kirino reads file-based slash commands from `~/.antigem/commands/` when opening the slash menu.
- AGY, Codex, and OpenCode have a `/` pill beside the model picker. Tapping it or typing a slash opens one command list with source tags and filters for Global and the active agent. Opening the pill preserves the draft.
- AGY and Codex show a Context pill before the first reading. Codex also has account Limits and a More menu for fork and compact. AGY's More menu holds Browser and Compact when available.
- Codex cards show supported text, image and structured tool results. Large history results load when their cards open. Review supports uncommitted changes, branch comparison, a specific commit and custom instructions. Multi-file turns show a combined change card when the server sends a diff, or a list of saved edits when reopening history.
- OpenCode can stage undo from a sent prompt, optionally restore files after showing a file list, and redo while the undo is staged. Sending a new prompt accepts the undo. A side question uses the current session and shows its answer outside the transcript.
- OpenCode settings include usage, portable chat files, and configuration sources. Codex settings include the CLI diagnostics report and configuration warnings received by the app.
- OpenCode and Codex MCP settings offer one Kirino connection per harness when it runs on the phone. The picker shows the live tool catalog, can select a section or individual tools, and offers read-only selections where the app identifies those tools. Kirino enforces the selected list both when publishing and calling tools. Separately configured servers retain their own settings.

## Teams

- A Teams chat is one merged feed over the members' native agent sessions. The shared transcript still routes work (mentions, rounds, replies), and each line keeps the full items of the turn (thinking, text, tool calls, results, media) captured from the session.
- Group, team and side chats render with the app's normal chat components under a member header; DMs remain the normal chat screen. Approvals and questions appear inline and in Needs you.
- Members share context only through the transcript and MCP tools. No agent reads another harness's database, and an agent cannot change its own model or thinking level; it can ask, and the request goes to Needs you.
