# Plan: Gemini Chan Next Milestones (Post-`43e2df11`)

Status: ACTIVE
Base commit: `43e2df11` (`custom`)
Archive of completed Phases 1 to 6: `docs/archive/gemini-chan-phases-1-6-2026-12-25.md`
Original rollout spec: `docs/gemini-chan-rollout.md`

## Milestone A: Device-Test Polish & Isolation Fixes (Immediate)

Issues observed in on-device testing of `43e2df11`:

1. **Strip internal thoughts from speech cloud bubbles (`CompanionWindowHost.kt`):**
   - `deriveCompanionBubbleText` currently shows raw AGY thought markers (`<!-- thought:9642 --> ...`) inside `MascotSpeechBubble`.
   - Strip `<!-- thought:... -->` blocks (and any leading `[ANSWER]` tag) before truncating so the speech cloud only shows Gemini Chan's spoken reply.
2. **Isolate companion chat from main sidebar & completion toasts:**
   - AGY auto-titles the companion chat from the first line of the injected prompt (`"You are Gemini Chan, the user's companion in Kirino. Foll..."`), causing it to appear in the main chat sidebar and top completion toast.
   - Hide the bound companion `conversationId` from the normal sidebar list and suppress generic `"Finished in Xs"` completion banners for companion sessions (replies belong in her speech cloud and floating card). If exposed anywhere, display `"Gemini Chan"` as the title.
3. **Sheet composer input bar & Glass readability (`CompanionSheet.kt`):**
   - Style the companion sheet's input bar using Kirino's chatbar material tokens (blur/tint/border from `ComponentStyles.CHAT_INPUT` or Companion Appearance) instead of a flat `OutlinedTextField` fill.
   - Strengthen the floating Glass card's frosted backing scrim so bright code blocks in the chat underneath do not bleed through Gemini Chan's replies.
4. **Strip stray `[ANSWER]` prefix in companion display:**
   - Strip leading `[ANSWER]` / section-tag prefixes in `CompanionSheet` display (as a fallback for existing sessions created before `5480c8b3`).

## Milestone B: 8-Frame Animation Expansion & Portrait Art

- Upgrade `idle` (and optionally `sit` / `peek`) from 4 frames to **8 frames** (`1024x128` RGBA) for smoother breathing, blinking, hair sway, and tail motion (`MascotManifest` already supports arbitrary `frames` counts).
- Generate and wire `wave` (app-open greeting) and `surprised` (flung reaction) 4-frame sheets.
- Generate a dedicated high-res Gemini Chan portrait avatar for her full-screen header and Companion Profile screen.

## Milestone C: Phase 7 — Project Coordination & Companion Sheet Info Sidebar

- **Collapsible Info Sidebar inside the Companion Sheet:**
  - Add a sleek toggleable side/top info drawer inside the companion card/full-screen view showing:
    - Active Kirino projects & running agents (live status, model, elapsed time).
    - Pending approvals and questions across chats with 1-tap jump links.
    - Companion live runtime digest preview, active persona/harness/model badge, and memory category quick toggles.
- **Tier-0 Project Coordination:**
  - Allow Gemini Chan to query Kirino chat status and dispatch bounded tasks via Kirino chat tools while keeping diffs/logs in project chats, returning 3 to 5 line milestone summaries in her card/speech cloud, and preserving user-only approvals and Pusher separation.

## Milestone D: Phase 8 — Proactivity, Multi-Profile & Custom Pack Import

- **Awareness levels:** `Silent` (sprites only), `Aware` (zero-call template quips, default), `Expressive` (in-character milestone summaries), and `Proactive` (scheduled check-ins) with quiet hours, cooldowns, and daily/monthly call caps.
- **Multiple companion profiles:** Switch between isolated profiles (separate persona, memory, bindings, and companion appearance).
- **Mascot pack import/export:** Import custom `.zip` packs (`manifest.json` + PNG strips) from Android storage.

## Milestone E: System-Wide Android Overlay (`SYSTEM_ALERT_WINDOW`)

- Dedicated `CompanionOverlayService` (`LifecycleService` + `WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY` + ComposeView) so Gemini Chan can float **outside Kirino over other Android apps**.
- Smooth tap-to-open floating companion card + collapsible info sidebar directly in the system overlay, with clean `ACTION_MANAGE_OVERLAY_PERMISSION` onboarding, IME focus handling (`FLAG_NOT_FOCUSABLE` when collapsed, focusable only while typing in the overlay card), and battery-safe pause when screen is off.

## Housekeeping

- Prune completed temporary worktrees (`kirino-appearance-*`, `kirino-ci-*`, `kirino-gemini-*`, `kirino-companion-*`, `kirino-meta-*`, `kirino-live-digest`, `kirino-i18n-polish`, `kirino-wire-sprites`) once approved by the user.
