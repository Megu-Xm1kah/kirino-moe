# 07 · Pets: faces of members, and the team's quiet messenger

## What pets can do today (studied 2026-12-05)

- **One live pet** app-wide: `PetOverlay` in the app (`ui/components/FloatingMascot.kt`) or `PetFloating` over other
  apps, never both (`PetHandover`). One `PetSettings` (`pet_settings_json`): one kind (Gemmy, Kitsu, Frost, Beep, Mochi,
  Cinder, Mist, Lotl, or a picture pet pack).
- **Any number of previews**: `PetPreview(kind, look, packId, packLook, controller, live, zoom…)`, each with its own
  `PetSim`; `PetPreviewController` can wave, celebrate, think, play a move.
- States: moods (NORMAL, HAPPY, LOVE, SURPRISED, DIZZY, SLEEP, ANGRY, THINKING), tricks, `agentWorking`,
  `waitingBadge` (amber count), cues (TAP, DONE, FAILED, NEEDS_YOU, WAKE…); picture pets map to idle / thinking /
  working / juggling / notification / attention / error / sleeping…
- Speech bubble: `PetSim.say(text)` (≤ 240 dp), lines from `PetLines`; can be turned off ("speech").
- Fed by `AgentNotifier` (`petEvents`, `waitingChats`) through `PetAttentionEffects`; all filtered by `eligible()`.
  Events carry only `(cue, chatTitle)`, no agent or member.
- Interactions: tap reactions, double-tap, drag/fling, long-press menu (Dance, signature move, Treat, Nap, Settings,
  Hide). Over other apps: double-tap can open the best chat, long-press opens `PetGlancePanel` (chats, Approve/Deny,
  answers, Open, Stop).
- Power: one frame loop per pet, zero CPU at rest (`canDeepRest`), `PetPower` presets, `PackPower` still frames on
  battery saver / heat.
- `pet_mcp` (`/pet`): agents can make the pet play states/moves (`pet_play`), not say text.

## 1. Members wear pets as faces

- A member's `look` is: the harness mark of its agent, or a picture the user picked (the office strip still draws a pet).
  Older files may say pet/pack/emoji; those draw as the harness mark.
  New members get a pet by default (a different kind or colour per member in a team, so faces are easy to tell apart).
- **Where faces appear:** member rows, team chat lines, DM header, notifications (rendered once to a bitmap and cached
  per look), Needs you items, task cards, the office strip.
- **Cost rule:** faces in lists are **still images** (one frame rendered once and cached, `files/teams/faces/<id>.png`).
  Only the office strip and the member page header use live `PetPreview`s, and only while visible. At most 6 live
  member pets at once on any screen; the rest are still.

## 2. The floating pet is the team's quiet messenger

The user's own floating pet carries level-1 and level-2 Teams news when the app is open, so those never need
notifications (06-notifications.md § Being-there rule).

| Team event | Pet reaction |
|---|---|
| Members working | work animation, tier by count (1 / 2–3 / 4+), like today's `PackSignals` tiers |
| Needs you count | merged into the amber `waitingBadge` (generic chats + Teams items) |
| Level 3 appears | NEEDS_YOU cue + bubble "Raj needs you" (face icon in the bubble) |
| Level 2 (a reply or result for the user) | short bubble "Maya: password reset is done ✓", DONE cue |
| A task the user asked for failed | FAILED cue + bubble |
| Growth notes, side chats, member-to-member work | nothing (level 0) |

- **Rate limit:** at most one Teams bubble per 20 s; a newer one replaces the old; bubbles respect the pet's "speech"
  setting and quiet hours (nothing then).
- **Code:** a new `TeamPetSignals` (counts, cues with member face and text) merged into `PetAttentionEffects` beside the
  generic `AgentNotifier` signals. Team sessions are excluded from `PackSignals` (06-notifications.md § Step 1), so work
  is never counted twice.
- **Tap the bubble** → opens the item (chat, task, Needs you).
- **Long-press menu** gets a **Teams** entry ("Teams · 1 needs you") that opens the Teams page.
- **Over other apps** (`PetGlancePanel`): a Teams section at the top with Needs-you items (same Approve / Deny / answer
  actions as notifications) and "2 members working". Double-tap "open the best chat" prefers a Teams Needs-you item.
- Settings → Pets → **React to Teams** (on by default).

## 3. The office strip

The top of a team page shows the team's members as small live pets standing in a row (a calm "office"):

| Member state | Its pet |
|---|---|
| Working | working animation, a one-line step under it ("editing reset.ts") |
| Waiting on the user | attention pose + amber dot |
| Waiting on a colleague | looks toward that colleague's pet |
| Talking in a side chat | the two pets face each other with a "…" bubble |
| Ready | idle, occasional look around |
| Asleep (quiet hours) / paused | sleeping |
| Can't work | dizzy / error pose + grey ring |

- Tap a pet → member page. Long-press → **Praise** (treat animation; counts as a 👍 on that member's latest line or
  result, a real growth signal, 05-growth.md) / Message / Give task.
- Only animates while the team page is visible, through the normal `PetSim` power rules; Battery saver → still frames.
- Settings → Teams → "Show the office strip" (on).

## 4. What members may NOT do with pets

Team sessions don't get `pet_mcp`. Only the core drives pet reactions, through the level rules, so a chatty member can
never make the pet a noise source. (A member the user explicitly asks to design a pet pack can still be given the Pets MCP
server in its tools, like any MCP server.)

## 5. Later ideas (not in the first phases)

- A member's own pet "visits" when that member DMs the user while the app is open (the floating pet swaps to the
  member's look for the bubble's length). Needs a second sim in `PetOverlay`; worth it only if users ask.
- A Teams home-screen widget with member faces and states.
