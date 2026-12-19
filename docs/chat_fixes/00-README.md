# Chat open speed and memory (all agents)

**Status:** phases 1-5 are built in code; see [PROGRESS.md](PROGRESS.md) for what landed. The code was studied at commit `f6f82e52` (2026-12-07); every line number in
these files refers to that commit and will drift as code changes.

## The problem

Three things users see, on every agent (Antigravity, Claude Code, Codex, OpenCode, DeepSeek Harness, On-device):

1. **A big chat opens slowly.** The chat area shows the loading skeleton for seconds; the bigger the chat, the longer.
   Example from the issue: an 899-message OpenCode chat, `/api/session/<id>/message` = 2.7 MB answered by the server in
   105 ms, yet several seconds on the phone. The wait is the app's, not the agent's.
2. **Chats used for 3–4 hours get slower and slower, then the app crashes** (out of memory).
3. **Scrolling around a long chat keeps adding RAM.**

The root causes (details and line numbers in [01-findings.md](01-findings.md)):

- Every agent downloads and converts **the whole chat** (or a large part of it) before a single row is drawn, and the
  screen then parses **every message** before it draws the first row.
- Every agent keeps **the whole chat in memory with no limit**, often 2–4 copies of the same text (raw JSON + parsed
  copy + message + parsed rows), with tool outputs never cut.
- **Every streaming update does work proportional to the whole chat** (copying all tool outputs, walking every part,
  rebuilding every message), so a chat gets slower the longer it runs, and the garbage it makes is what kills old phones.

## Goals (measured in Phase 0, checked at the end of each phase)

| # | Goal | Target |
|---|---|---|
| G1 | First rows of **any** chat (any agent, any size) on screen after the tap | ≤ 300 ms on a mid-range phone with a local bridge; aim for 150 ms |
| G2 | No skeleton over a chat that has messages | skeleton only when nothing is known yet **and** more than 150 ms passed |
| G3 | RAM of an open chat does not depend on its length or on how long it has been open | open chat ≤ ~25 MB of Java heap above an empty chat, caches included (tuned in Phase 0) |
| G4 | Scrolling up feels "already loaded" | no spinner in normal scrolling, no jump of what is on screen |
| G5 | A streaming update costs the changed message, not the chat | update cost flat from message 10 to message 2 000 |
| G6 | Nothing loses data | export, share, Jarvis, Teams, memory sync, copy output, edit / rewind / fork all still see what they need |

**Not goals:** changing how chats look; changing the agents' protocols beyond paging and trimming payloads; anything
in release builds before the phases are phone-tested.

## The design in six rules (full design: [02-design.md](02-design.md))

1. **Open = newest page only.** About 30 messages, always starting at a user prompt. Drawn as soon as it is parsed.
2. **A chat in memory is a window, not the whole chat**: the newest page plus what the user scrolled through, with a
   cap. While the user sits at the bottom, the oldest pages are dropped; they load again when scrolled to.
3. **Older pages load before the user reaches them** (~2 screens ahead), are parsed off the main thread and inserted
   above without moving anything on screen.
4. **Heavy content is not part of the message**: full tool output, diffs, file contents and pictures become a short
   preview plus the size; the full text is fetched when a card is opened and kept in a small cache. (Antigravity
   already does this with `ToolCall.detailPending` + `ToolDetailRequests`; it becomes the rule for every agent.)
5. **A streaming update rebuilds only the message that changed**; unchanged messages keep the very same object, so the
   screen's parsed rows are reused without hashing anything.
6. **The bridge pages and trims; Kotlin converts** (see decision D1). The app never asks for "the whole chat" on open.

## Read in this order

| File | What |
|---|---|
| [01-findings.md](01-findings.md) | What the code does today, per agent and on the shared screen code, with line numbers |
| [02-design.md](02-design.md) | Target design: window, pages, prefetch, trim, details on demand, the backend contract, sizes |
| [03-phase0-measure.md](03-phase0-measure.md) | Phase 0: timing + memory measurements and the feasibility probes |
| [04-phase1-ui.md](04-phase1-ui.md) | Phase 1: shared screen code (parser, row window, no skeleton, scroll anchor) — helps all agents at once |
| [05-phase2-update-costs.md](05-phase2-update-costs.md) | Phase 2: remove per-update work that grows with the chat, per agent |
| [06-phase3-windowed-backends.md](06-phase3-windowed-backends.md) | Phase 3: each backend opens with the newest page, loads older pages, trims |
| [07-phase4-slim-payloads.md](07-phase4-slim-payloads.md) | Phase 4: previews instead of full tool output, full text on demand |
| [08-phase5-cold-start-cache.md](08-phase5-cold-start-cache.md) | Phase 5 (optional): instant open after an app restart |
| [09-risks.md](09-risks.md) | Every risk found, its impact, how it is prevented, how it is tested |
| [10-bugs-found.md](10-bugs-found.md) | Existing bugs found during the study |
| [11-testing.md](11-testing.md) | Unit tests, phone tests, the memory soak test, regression checklist |
| [PROGRESS.md](PROGRESS.md) | What is done, measured numbers, changes to the plan |

## Phases at a glance

| Phase | What | User-visible gain | Risk | Needs |
|---|---|---|---|---|
| 0 | Measure open time and memory per agent; probe hub / agent APIs | none (debug logs only) | low | — |
| 1 | Shared screen code: fast parser, row window, no skeleton gate, stable scroll anchor, bounded parsed rows | big chats already in memory open at once; scroll-up loads ahead; fewer parsed rows in RAM | medium (scrolling) | 0 |
| 2 | Per-agent fixes of per-update costs; free a chat's memory when it is left | long chats stop getting slower; much less garbage | low–medium (each fix is local) | 0 |
| 3 | Backends open with the newest page, load older pages on demand, trim | open time no longer depends on chat size; RAM capped | **high** (touches every backend and its consumers) | 1, 2 |
| 4 | Bridge sends previews of big tool outputs; full text when a card opens | large drop in RAM and payload for agent-heavy chats | medium–high (card content) | 3 |
| 5 | Optional disk copy of each recent chat's newest page | instant open after the app was killed | low–medium (stale view for a moment) | 3 |

Each phase can ship on its own. Phase 1 and Phase 2 do not change what the backends load, so they are the safest
first steps.

## Decisions

| # | Question | Recommendation | Status |
|---|---|---|---|
| D1 | Where does conversion (agent transcript → `ChatMessage`) run? | **A:** keep the Kotlin converters; the bridge only pages and trims. (B: move all conversion into the bridge — matches "logic in the bridge" but rewrites 5 converters including live events; can be done later per agent.) | open |
| D2 | May Phase 0 probe the Antigravity hub on the phone (`initial_steps_page_bounds`, `disable_rehydration`)? | yes — Phase 3's Antigravity plan depends on it | open |
| D3 | The existing bugs in [10-bugs-found.md](10-bugs-found.md): fold into these phases or fix separately? | fold the small ones into the phase that touches the same code | open |
| D4 | "Go to first message" (jump to the very top of a long chat) | later: needs a window that is not attached to the end of the chat; Phase 3 ships with "load as you scroll" only | open |
| D5 | Sizes (page size, window cap, caches) | start with the values in [02-design.md § Sizes](02-design.md#3-sizes), retune after Phase 0 numbers | open |

## Path legend

- `app/…` = `app/src/main/java/ai/antigem/…`
- `bridge/…` = `agy_ide_bridge/…`
- Short names used everywhere: `ChatScreen` = `app/…/ui/chat/ChatScreen.kt`, `ChatFeedCache` =
  `app/…/ui/chat/ChatFeedCache.kt`, `Markdown` = `app/…/ui/components/MarkdownContent.kt`.

## How to work on this (for any agent picking it up)

- One step at a time; each step is small enough to review alone. Explain the step to the user before editing.
- Never a release build. Compile check only when the user allows it for the task (`:app:compileDebugKotlin`; the
  bridge with `go build` / `go vet` / `go test` in `agy_ide_bridge`). No `git push`.
- Test on the phone with the debug app `ai.antidev` (run-as works). Keep phone tests short: main flow once, report.
  An error on a screenshot is a blocker: fix it before going on.
- `ChatScreen`'s big content lambda is at the JVM 255-capture limit: **never add a captured local inside it** (see
  [04-phase1-ui.md § 1.9](04-phase1-ui.md#19-the-chatscreen-capture-limit)).
- Write what changed from the plan and the measured numbers into [PROGRESS.md](PROGRESS.md).
