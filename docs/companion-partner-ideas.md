# Kirino Companion / Partner Agent (Concept & Open Questions)

Status: Early exploration / idea doc (2026-12-24). Intentionally open-ended so future sessions or agents can invent better UX, memory schemes, or orchestration patterns.

Related: [theming-and-mascot-ideas.md](./theming-and-mascot-ideas.md) (chibi mascot overlay and theming ideas).

## Why this exists

Normal chats in Kirino are task-scoped: you open a chat for a bug or feature, run tools, and eventually archive it. A **Companion / Partner Agent** (such as Gemini Chan) is the opposite: one persistent, summonable partner with her own personality, tone, and memory who can chat casually with you and orchestrate work across Kirino behind the scenes.

Kirino already has most of the underlying pieces: multi-harness sessions, `kirino` MCP (`chat_new`, `chat_prompt`, `chat_results`, `chat_wait`, `schedule_create`, `routine_trigger`), and disk-backed Markdown memory (`~/.antigem/memory/`).

---

## Core Concept

### 1. Identity lives on disk, not inside one harness
Instead of locking the companion to a single harness or model, separate **who she is** from **what engine runs her**:
- **Persona definition** (e.g., `~/.antigem/companions/<id>/persona.md`): Voice, tone, quirks, boundaries, and a rule separating how she speaks to the user (warm, expressive, in-character) from how she writes worker briefs (plain, crisp, technical).
- **Scoped companion memory** (e.g., `~/.antigem/companions/<id>/memory/`): Layered alongside Kirino's global/project memory. Stores personal preferences, shared context, ongoing goals, and short dated episodic recaps.
- **Swappable brain**: A configurable default harness and model runs her chat, injecting her persona and memory block at startup. Swapping her underlying model or harness later preserves her identity and history.

### 2. Summonable, lighter chat interface
- Summonable from anywhere in Kirino (tapping the persistent chibi mascot, a floating sheet/drawer, or a pinned Partner tab).
- Slightly different UI feel from a coding chat: cleaner, more conversational layout, optional avatar/expression header, and compact status chips showing background workers she currently manages rather than dumping raw tool logs inline.

### 3. Orchestrator of Orchestrators & Zero-Token Background Awareness
Regular orchestrators can bloat their context quickly when work moves fast. To keep the Companion light, fast, and "aware of everything" without burning tokens in the background, separate **watching** (deterministic app code, 0 tokens) from **thinking** (LLM turns, only when needed):

- **3-tier hierarchy**:
  - *Tier 0 (Companion / Gemini Chan)*: Stays tiny and personal. Talks to you, tracks high-level goals, spawns **Project Orchestrators** via `kirino` MCP, and only ever receives 3-to-5 line executive summaries back. Never reads diffs, build logs, or raw worker transcripts.
  - *Tier 1 (Project Orchestrators)*: One per feature or goal. Absorbs planning, worker dispatch, batch review, and CI churn, then archives cleanly when done.
  - *Tier 2 (Workers / Reviewers / Pushers)*: Performs actual file reads, edits, tests, and CI watches.
- **Zero-token State Digest**: Kirino's runtime (Kotlin/Rust, 0 tokens) already observes every chat state (`running`, `waiting_approval`, `done`, `failed`), active orchestrators, pending approvals, and CI results. It maintains a compact live **Status Digest** (~150 to 300 tokens max, overwritten in place rather than appended).
- **Ephemeral per-turn injection**: When you talk to the Companion, Kirino injects the *latest* Status Digest as an ephemeral block for that turn only (replaced on the next turn, never saved into permanent chat history). She instantly knows what every orchestrator is doing without accumulating stale status noise.
- **Zero-token mascot awareness**: The chibi mascot reads the same runtime state directly (happy hop + `"CI green!"` bubble on success, `!` icon on pending approval) with zero LLM calls. Optional milestone-only wakeups can let her speak up in character if desired.

### 4. Connection to the Chibi Mascot
- Her on-screen sprite reflects live state (idle, thinking, waiting on orchestrators, celebrating a green CI run, or flagging an approval).
- Tapping the mascot opens her companion chat directly; brief non-intrusive speech bubbles can surface finished tasks or nudges without forcing a context switch.

---

## Open Questions & Design Space

### Meta-orchestration & zero-token state
- **What belongs in the Status Digest?** What exact fields give the Companion enough situational awareness (active orchestrator titles, phase, worker counts, blockers, last CI result, current workspace) while staying strictly under ~300 tokens?
- **Milestone wakeup policy**: Should milestone notifications (orchestrator finished, CI failed, approval blocked) stay 0-token UI/mascot bubbles by default, or allow an opt-in 1-turn lightweight wakeup so she summarizes the result in character?
- **Drill-down without bloat**: If the user asks "wait, why did that build fail?", should she fetch just the tail summary from the Project Orchestrator via `chat_results`, or hand the user a one-tap link into that orchestrator chat?

### Harness & session architecture
- **One pinned session vs. rolling sessions**: Should her chat be a single long-lived session with periodic compaction, or fresh daily/weekly sessions seeded automatically from her episodic memory summaries?
- **Harness portability**: If the user switches her brain from AGY to OpenCode (or another harness), how should recent turn history carry over cleanly (for example, a neutral transcript tail injected into the new harness)?
- **Multi-companion support**: Should the folder/registry format support multiple companions (e.g., switching between Gemini Chan and another persona), each with their own memory, voice, and mascot pack?

### Memory & "self-awareness"
- **What makes her feel genuinely continuous without feeling creepy or noisy?**
  - Daily/session-end reflection that distills key events into short dated notes?
  - Explicit "remember this" vs. automatic selective capture?
- **Boundary with project memory**: How do we prevent personal companion chatter from polluting engineering memories in `~/.antigem/memory/`, while still letting her read project state when you ask "how's the Kirino build going?"
- **Context budget**: What is the right cap on injected persona + episodic memory tokens so every reply stays fast and cheap?

### Orchestration & tone separation
- **Delegation ergonomics**: Should she automatically spawn a worker chat for any coding/shell task, or handle quick read-only questions herself and ask before dispatching heavier work?
- **Visibility & control**: How easy should it be to tap a status chip in her chat and jump straight into the underlying worker chat (or inspect/approve its actions)?
- **Voice vs. precision**: How do we keep her playful and natural in conversation while ensuring zero personality drift leaks into code, commits, or technical worker briefs?

### Proactivity & UI
- **Proactive nudges**: Should she be purely on-demand at first, or optionally react to Kirino events (CI finished, subagent blocked, scheduled check-in) via a mascot bubble or attention card?
- **Chat UI differences**: What makes the Partner interface feel distinct without maintaining a duplicate chat engine (e.g., a themed compact sheet mode over Kirino's existing chat renderer vs. a bespoke view)?

---

## Suggested starting points (pick any)

- **Explore A (Zero-UI prototype first)**: Define `~/.antigem/companions/gemini-chan/` (`persona.md` + `memory/`) and test running a pinned Kirino chat with those files injected + `kirino` MCP orchestration to see how the personality and delegation feel in practice.
- **Explore B (Summonable Companion Sheet)**: Add a lightweight floating chat sheet in Kirino bound to a designated companion chat ID, triggerable from a button or the chibi mascot overlay.
- **Explore C (Episodic Memory Loop)**: Design a small reflection/compaction routine that distills older companion turns into dated memory notes so the partner stays fast over weeks of use.
