# Kirino working state
- Main checkout `~/projects/kirino`, branch `custom`. `origin/custom` is at `2f1b76ff`; local commits after it are not pushed yet.
- 2026-12-20 defect pass (`docs/AUDIT-2026-12-19.md`): 14 commits from 6 parallel Savants plus a DeepSeek reviewer (3 rounds, final LGTM). CI gate, lint baseline (`app/lint-baseline.xml`) and the signed arm64 build are green (run `50597119999`). The fresh APK is in `/sdcard/Download/kirino-release.apk`.
- 2026-12-20 architecture and performance audits: `docs/ARCH-AUDIT-2026-12-20.md` and `docs/PERF-AUDIT-2026-12-20.md`, from 10 parallel Savant workers. Same root cause in every slice: no single owner for a concept, god objects, `data` importing `ui`.
- Now: a mixed perf + arch fix batch (5 workers: UI hot paths, terminal main-thread, page snapshots, nav3/JSON-helper cleanup, lifecycle pollers + callback grace), then a reviewer pass.
- Open items: targetSdk 28 -> 33/34/37 migration (staged, device-tested); wrap `security_token` (needs `FxPreferences.kt:104` and `AntiGemDocumentsProvider.kt:830` through `SecretAtRest` first); the L-sized first refactors from the architecture audit.
- CI: `gate.yml` (Kotlin unit tests, lint, Go tests, Rust in build) is called by build and release; every Action is SHA-pinned.
- Build loop: commit locally, push only on the user's approval, watch Build APK, fix until green.
