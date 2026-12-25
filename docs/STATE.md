# Kirino working state
- Main checkout `~/projects/kirino`, branch `custom`, synced with `origin/custom` at `43e2df11` (docs updates local).
- 2026-12-25 Gemini Chan Phases 1 to 6 shipped and green on GitHub CI (run `51744847382`, APK `kirino-gemini-chan-sprites-43e2df11-arm64-release.apk`). Archived in `docs/archive/gemini-chan-phases-1-6-2026-12-25.md`.
- Active roadmap: `docs/PLAN-GEMINI-CHAN-NEXT.md` covering Milestone A (device-test polish: strip thoughts from speech cloud, hide companion chat from main sidebar/toast, match sheet input bar to chatbar blur/tint, strengthen Glass readability), Milestone B (8-frame animations + portrait), Milestone C (Phase 7 coordination + sheet info sidebar), Milestone D (Phase 8 proactivity/profiles/packs), and Milestone E (system-wide Android `SYSTEM_ALERT_WINDOW` overlay).
- Earlier 2026-12-20 audits remain open for future passes: `docs/ARCH-AUDIT-2026-12-20.md`, `docs/PERF-AUDIT-2026-12-20.md`, targetSdk migration, and wrapping `security_token` via `SecretAtRest`.
- CI: `gate.yml` (Kotlin unit tests, lint, Go tests, Rust in build) is called by build and release; every Action is SHA-pinned.
- Build loop: commit locally, batch review before push, push only via Pusher on user approval, watch Build APK, deliver APK to `/sdcard/Download/`.
