<div align="center">

<img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher_round.png" width="112" alt="Kirino logo" />

# Kirino

**Run local coding agents on Android inside a built-in Linux environment.**

[![Build APK](https://github.com/Megu-Xm1kah/kirino-moe/actions/workflows/build.yml/badge.svg?branch=custom)](https://github.com/Megu-Xm1kah/kirino-moe/actions/workflows/build.yml)
[![Latest Release](https://img.shields.io/github/v/release/Megu-Xm1kah/kirino-moe?label=release)](https://github.com/Megu-Xm1kah/kirino-moe/releases)
[![License: GPL v3](https://img.shields.io/badge/license-GPLv3-blue.svg)](LICENSE)
[![Platform: Android](https://img.shields.io/badge/platform-Android-3DDC84.svg)](#download)

[Download](#download) · [Features](#features) · [Build](#build) · [Contributing](#contributing)

</div>

---

Kirino is a trimmed, focused fork of [AntiGem](https://github.com/antigem/antigem) for running **Antigravity**, **Claude Code**, **Codex**, and **OpenCode** on your phone. It keeps the core workspace: agent chats, cross-agent MCP orchestration, Teams, X11, Ubuntu chroot, and the built-in Termux Linux shell.

## ✨ Features

- 🤖 **Multi-agent chats:** Run Antigravity, Claude Code, Codex, and OpenCode from one app, each with its own models, sign-in, and settings.
- 🔗 **Cross-agent MCP orchestration:** Agents call each other as tools. A parent chat can spawn child chats and receive callbacks when they settle.
- 👥 **Teams workspace:** Work with persistent AI members that have their own roles, memory, and assigned harness.
- 💬 **Structured agent UI:** Stream replies with tool cards, diff previews, approvals, and interactive question cards instead of raw terminal text.
- 🐧 **Built-in Termux, X11 & Chroot:** Run `pkg`, Python, Node, Git, and Go without root, plus optional X11 desktop apps and Ubuntu chroot support.
- 🔄 **In-app CLI updater:** Check installed agent CLI versions and update them directly from the agents menu.
- 📦 **GitHub CI releases:** Automated APK builds via GitHub Actions.

### Supported agents

| Agent | CLI |
| :--- | :--- |
| **Antigravity** | `agy` |
| **Claude Code** | `claude` |
| **Codex** | `codex` |
| **OpenCode** | `opencode` |

## 🏗️ How it works

The Android app (`app/`) talks to a local Go bridge (`agy_ide_bridge/`) that starts, supervises, and streams output from each agent CLI back into the chat UI.

## 📥 Download

Grab the latest APK from [GitHub Releases](https://github.com/Megu-Xm1kah/kirino-moe/releases):

- **arm64:** Standard Android APK for most phones.
- **chroot:** For rooted phones using the Ubuntu chroot bridge.
- **x86_64:** For emulators and Intel or AMD Chromebooks.

> Chroot and x86_64 variants are included when published with a release. Android may prompt you to allow installs from your browser or file manager the first time.

## 🛠️ Build

GitHub Actions builds APKs in [`.github/workflows/build.yml`](.github/workflows/build.yml) and [`.github/workflows/release.yml`](.github/workflows/release.yml) using JDK 21, Go, and the `termux-am` submodule.

To build locally, install **JDK 21**, the **Android SDK**, and **Go** (plus the Android NDK for `x86_64`):

```bash
git clone https://github.com/Megu-Xm1kah/kirino-moe.git
cd kirino-moe
git submodule update --init --depth 1 termux-am
./gradlew assembleDebug
```

Debug APKs are written to `app/build/outputs/apk/debug/`. `./scripts/build_all_apks.sh` copies finished APKs to `output/` and supports `--release`, `--chroot`, and `--x86_64`.

## 📂 Project layout

```text
kirino-moe/
├── app/                # Android app (Kotlin + Jetpack Compose)
├── agy_ide_bridge/     # Local Go bridge supervising agent CLIs
├── scripts/            # Build and release helpers
└── .github/workflows/  # GitHub Actions CI and releases
```

## 🤝 Contributing

Issues, ideas, and pull requests are welcome. Read [CONTRIBUTING.md](CONTRIBUTING.md) before opening a PR.

## 📜 Credits & License

Kirino is forked and trimmed down from [AntiGem](https://github.com/antigem/antigem). The original design and codebase are the work of the AntiGem authors.

Licensed under the **GNU General Public License v3.0**. See [LICENSE](LICENSE).
