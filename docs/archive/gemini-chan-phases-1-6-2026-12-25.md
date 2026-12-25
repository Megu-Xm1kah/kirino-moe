# Archive: Gemini Chan & Kirino Appearance Rollout (Phases 1 to 6)

Date: 2026-12-25
Branch: `custom`
Final verified HEAD: `43e2df11` (CI run `51744847382`, green)

## Summary of Shipped Milestones

### 1. Appearance & Theme Engine Expansion (`41eed335..2c3fbce2`)
- **CI run:** `51704371494` (`gate / gate` 4m23s, `build` 10m37s) — APK `kirino-appearance-2c3fbce2-arm64-release.apk`.
- **Delivered:**
  - Full-resolution wallpaper preservation, crop transforms, and in-place blurred wallpaper caching with value-equal cache keys.
  - Component-level material controls (opacity, blur, tint, border palette/gradient) and reusable HSV color wheel.
  - Runtime typography tuning, TTC font support, and chat font bundling.
  - Gallery favorites, rename, and duplication.
  - Dedicated **Settings -> Gemini Chan** entry with Settings search routing.
  - Fixed 12 Kotlin unit test assertions (Compose sRGB color quantization, stale source-text assertions, crop max-zoom identity, and gallery favorites ordering).

### 2. Multi-Harness Companion Backend & Perched Floating Card (`2c3fbce2..d3db5daf`)
- **CI run:** `51718336455` (`gate / gate` 18m24s, `build` 10m45s) — APK `kirino-companion-d3db5daf-arm64-release.apk`.
- **Delivered:**
  - Generalized `CompanionRequests` (`CompanionPendingRequest`) and `CompanionBackend` across **Codex**, **OpenCode** (`provider/model`), and **Antigravity (AGY)**.
  - Added `OpenCodeCompanionBackend`, `AgyCompanionBackend`, and `rememberChoices = false` isolation on `AgyChatBackend`.
  - Replaced `ModalBottomSheet` in `CompanionSheet.kt` with a themed perched floating glass card and 1-tap full-screen expand/collapse.
  - Added edge-aware `MascotSpeechBubble.kt` anchored to Gemini Chan in `MascotOverlay` and `MascotHost`, with a `hidden` hook preventing duplicate floating chibi rendering while perched on the open card.

### 3. Runtime Fixes, Meta Physics & Zero-Call Quips (`d3db5daf..1221ad1f`)
- **CI run:** `51737796630` (`gate / gate` 17m1s, `build` 13m7s) — APK `kirino-gemini-chan-meta-1221ad1f-arm64-release.apk`.
- **Delivered:**
  - Fixed Day-1 `OpenCodeChatBackend` startup bug where `refreshModels()` fired once before the bridge booted and never retried on `READY` / SSE connect.
  - Fixed AGY `"The companion chat is not ready yet."` via `AgyChatBackend.createChatNow` (`startCascade`) and `rememberChoices == false` sync guards; switched OpenCode fresh creation to `createChatNow`.
  - Added `CompanionConfig.effort` (thinking-level selector for OpenCode and Codex), auto-fetch in `CompanionBrainPicker`, and 1-tap **New session** recovery (`resetSessionBinding`).
  - Kept `MascotOverlay` mounted while hidden (eliminating the top-left flash on dismiss) and raised `CompanionWindowHost` above the right sidebar ("Core") in `MainActivity.kt`.
  - Stripped `<companion_context>` from displayed user bubbles, matched perched chibi size to `MascotPreferences.sizeDp`, added spring card entrance, 1-tap starter chips, and `Glass` / `Solid` / `Minimal` card styles.
  - Added `MascotPhysics.kt` (magnetic left/right edge-peeking dock, composer-bar perching, breathing bob, drag dangle, landing/pet squash-and-stretch, sparkle+heart pet hop) and `CompanionMetaQuips.kt` + `CompanionRuntimeDigest.kt` wired live in `CompanionWindowHost.kt`.

### 4. Dedicated Companion Appearance, Live Digest & 4 New Sprite Sheets (`1221ad1f..43e2df11`)
- **CI run:** `51744847382` (`gate / gate` 22m38s, `build` 16m34s) — APK `kirino-gemini-chan-sprites-43e2df11-arm64-release.apk`.
- **Delivered:**
  - Localized and indexed Card Style and Thinking Level in `en.json` and `SearchableSetting`.
  - Wired live `<runtime_state>` digest injection into Codex, OpenCode, and AGY turns (stripped from displayed bubbles).
  - Added dedicated **Companion Appearance** settings (`cardOpacity`, `cardBlurDp`, `cardTintHex` presets, `bubbleOpacity`) independent of the main chat theme, plus plain-prose companion voice guidance.
  - Generated, sliced, and wired 4 transparent `512x128` RGBA 4-frame sprite sheets (`peek.png` auto-mirrored for right edge, `sit.png` for composer perch, `pet.png` for double-tap pet, `sleep.png` for idle/quiet dozing) anchored to canonical `docs/art/gemini-chan/reference.png`.
