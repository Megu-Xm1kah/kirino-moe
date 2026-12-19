# Contributing to Kirino

Kirino is a fork of AntiGem for running AI agent CLIs (Antigravity, Claude Code, Codex, OpenCode, DeepSeek Harness) on an Android phone. The repository is [Megu-Xm1kah/kirino-moe](https://github.com/Megu-Xm1kah/kirino-moe), and the active branch is `custom`.

## Ways to help

- **Report a bug or a crash:** [open an issue](https://github.com/Megu-Xm1kah/kirino-moe/issues) with your phone, Android version, app version, steps, and logs. Security problems go to the repository's **Security** tab → **Report a vulnerability**, not a public issue.
- **Send a change:** branch from `custom` and open a pull request against `custom`.
- **Use AI freely:** you are still the author. Read every line you submit and be ready to explain it.

## Before you write code

1. **Find or open an issue.** Describe the bug or the change, and say what you plan to touch.
2. **Keep one issue per pull request.** Small and focused. Don't mix unrelated fixes, renames or formatting.
3. **Wait for a maintainer's go-ahead** for anything bigger than a small fix; a clear bug fix can start right after you open the issue.

## Making the change

- **Follow the code around you.** The app is Kotlin with Jetpack Compose (`app/`); the bridge is Go (`agy_ide_bridge/`); the native core is Rust (`rust/kirino-core/`). Use the same style, names and patterns as the existing code.
- **Read `AGENTS.md`** before touching settings, chat, or build configuration. It lists the rules for every agent and contributor: settings search tags, i18n keys, git rules, build rules.
- **Every text on screen must be translatable.** Add it to `app/src/main/assets/i18n/en.json` and use it through `L` (`scripts/i18n/add_text.py` does both). Never hard-code UI text.
- **New settings rows need search tags.** See `AGENTS.md` and `ui/settings/search/SettingsSearchApi.kt`.
- **Never commit secrets,** API keys, personal data, signing keys or build outputs.
- **Agree on new dependencies and permissions in the issue first.**

## Test it

- **Builds run on GitHub Actions.** `build.yml` assembles the signed arm64 release APK from `custom`; `release.yml` publishes releases from `version.json`.
- **For local checks:** `./gradlew assembleDebug` builds the debug APK in `app/build/outputs/apk/debug/` (it installs as **Kirino Dev** with application ID `kirino.moe`, next to the release app). The Rust core tests run with `cargo test --manifest-path rust/kirino-core/Cargo.toml`.
- **Bridge changes:** also run `go vet ./...` and `go test ./...` in `agy_ide_bridge/`.
- **Test on a real device** with the screen or feature you changed, and say in the pull request which phone and Android version you used and what you tried.
- **Screen changes:** add before and after screenshots.

## What gets rejected

- **Low code quality:** hard to read, copied code instead of reusing what exists, missing error handling, or leftovers.
- **Security not handled properly:** unchecked input, secrets in logs, new ways in for other apps, websites or untrusted content, or permissions the app doesn't need.
- **A cost for people who don't use it:** making the app slower, heavier, or worse to use for everyone.
- **No real test** on a device, unless the change is a few lines whose effect is clear from reading it.

## Opening the pull request

- **Title:** a short sentence that says what it does.
- **Description:** what changed and why, how you tested it, and anything risky a reviewer should look at.
- **Keep it up to date** with `custom`, and answer review comments.

## License

By contributing, you agree that your contribution is licensed under the [GNU General Public License v3.0 or later](LICENSE), like the rest of Kirino. Only submit work you wrote yourself, or that you may share under that license.
