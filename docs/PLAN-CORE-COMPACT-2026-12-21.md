# PLAN - Core compaction, agent power, swipe and update fixes

Status: proposed. Owner: Kirino Swarm. Branch: custom.

## Goal

Make the Core panel denser and more useful: fold the agents power menu into Core (a tab or
Overview), compress the Overview tiles/cards, fix the chat swipe that should open Core,
and make "Check for updates" (and the other agents-menu actions) actually work.

## Findings so far

- Swipe-open: ChatScreen.kt's open-swipe pointerInput sits on the wallpaper Box under the
  content. The message list's scrollable consumes the drag in the Main pass, so the guard
  `change.isConsumed` aborts before the 48dp threshold. It only works over empty areas.
  Fix: observe `PointerEventPass.Initial` (parent sees it before children consume) and
  claim the gesture only once it is clearly horizontal and past the threshold.
- Check for updates: the agents menu calls `HarnessUpdateManager.checkForUpdates`, which
  runs a parallel check per selected harness and writes `_items`. Feedback in the menu is
  minimal, and an empty selection (all harnesses toggled off and saved) makes it a no-op.
  Needs a root-cause pass plus visible per-harness results.
- Core Overview (OverviewTab.kt, 927 lines): stat tiles (Agents running, Memories, Tokens
  today, Last CI) with generous padding, a 3-wide harness card grid with large cards, and
  a Pinned section. The agents power popup (AgentStatusUi.kt) duplicates start/stop state
  that Core could own.

## Lanes (disjoint file ownership)

| Lane | Scope | Files owned | Notes |
|------|-------|-------------|-------|
| U1 | Swipe-open fix | `ui/chat/ChatScreen.kt` (gesture block only) | small, do first |
| U2 | Check for updates + agents-menu actions root cause and feedback | `data/agents/HarnessUpdateManager.kt`, `ui/agents/AgentStatusUi.kt` | investigate each action in the menu |
| U3 | Core Overview compaction | `ui/core/tabs/OverviewTab.kt` | tighter tiles, denser harness grid, smaller type |
| U4 | Power tab in Core (start/stop/restart/logs/check updates) | `ui/core/CoreSidebar.kt`, new `ui/core/tabs/PowerTab.kt` | reuses harness state; no edits to OverviewTab |
| U5 | Reviewer pass for the batch | - | one reviewer for all four |

Order: U1+U2 in parallel, then U3+U4 in parallel, one build, one reviewer pass.

Corrections (2026-12-21):
- U2 and U4 both end up in `AgentStatusUi.kt`: U2 fixes the update rows there, U4 moves
  the power controls out of the same popup. They are serialized - U2 lands first, then U4.
- U4 starts as a compact Power section at the top of Overview (reusing the existing
  harness state), not a new tab; it is promoted to a tab only if it gets crowded.
  If it ever needs to touch `AgentStatusUi.kt`, it waits for U2's merge.
- The swipe fix (`4903b1b7`) rides the same build as this batch.

## Verification

- Compile on CI (Kotlin can't compile on the phone); user device check for the swipe and
  the power controls.
- No push without the user's approval.
