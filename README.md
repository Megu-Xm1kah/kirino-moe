# Kirino

Kirino is an Android app for running local coding agents on your phone. It runs Antigravity, Claude Code, Codex and OpenCode inside a built-in Linux environment, with cross-agent MCP orchestration and a Teams workspace.

[kirino.moe](https://kirino.moe) · [GitHub](https://github.com/Megu-Xm1kah/kirino-moe)

It keeps the parts Kirino needs from the larger AntiGem project: the agent chats, the bridge, the Linux environment and the Teams workspace.

## Features

- **Multi-agent chats.** Use Antigravity, Claude Code, Codex and OpenCode from one app. Each one keeps its own models, sign-in and settings.
- **Cross-agent MCP orchestration.** Agents call each other as tools. A parent chat can start child threads, and their results come back into the conversation.
- **Teams workspace.** Work with AI members that have their own role, memory and agent, like colleagues on a project.
- **Structured agent chat.** Replies stream as chat, with tool cards, approvals and questions instead of raw terminal output.
- **Built-in Termux and Linux shell.** Run `pkg`, Python, Node, Git and Go without root. The agents use the same environment.
- **In-app CLI updater.** Check the installed agent versions and update them from the agents menu, without opening each agent's settings page.
- **Release APKs from GitHub CI.** GitHub Actions builds the APKs and publishes them to GitHub Releases.

The app runs these agent CLIs:

| Agent | CLI |
| :--- | :--- |
| Antigravity | Google's `agy` |
| Claude Code | Anthropic's `claude` |
| Codex | OpenAI's `codex` |
| OpenCode | the open-source `opencode` |

## How it works

The Android app talks to a local Go bridge in `agy_ide_bridge/`. The bridge starts and supervises the agent CLIs and relays their output to the chat.

## Download

Get the latest APK from [Releases](https://github.com/Megu-Xm1kah/kirino-moe/releases).

- The arm64 Android APK for most phones.
- The chroot APK for rooted phones that need the Ubuntu chroot bridge.
- The x86_64 APK for emulators and Intel or AMD Chromebooks.

The chroot and x86_64 variants are published only when the release includes them.

Install the APK like any other app. Android may ask you to allow installs from your browser or file manager the first time.

## Build

GitHub Actions builds the APKs in [`.github/workflows/build.yml`](.github/workflows/build.yml) and [`.github/workflows/release.yml`](.github/workflows/release.yml). The build uses Java 21, Go for the bridge, and the `termux-am` submodule.

To build locally, install JDK 21, the Android SDK and Go. The x86_64 build also needs the Android NDK.

```bash
git clone https://github.com/Megu-Xm1kah/kirino-moe.git
cd kirino-moe
git submodule update --init --depth 1 termux-am
./gradlew assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/`. `./scripts/build_all_apks.sh` copies finished APKs to `output/`, and its `--release`, `--chroot` and `--x86_64` flags choose the build.

## Project layout

- `app/`: the Android app, written in Kotlin with Jetpack Compose.
- `agy_ide_bridge/`: the Go bridge that runs the agents.
- `scripts/`: build and release helpers.
- `.github/workflows/`: the GitHub Actions builds.

## Contributing

Issues, ideas and pull requests are welcome. Read [CONTRIBUTING.md](CONTRIBUTING.md) before you open a pull request.

## Credits and license

Kirino is forked and trimmed down from [AntiGem](https://github.com/antigem/antigem), the AI coding workspace for Android. The original design and code are the AntiGem authors' work.

Kirino is licensed under the GNU General Public License v3.0. See [LICENSE](LICENSE).
