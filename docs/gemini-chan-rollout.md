# Gemini Chan and Kirino theming rollout

**Draft · 2026-12-24** · Proposed scope and acceptance criteria. Implementation is pending approval. The [locked behavior spec](SPEC.md) stays unchanged.

This plan brings together the [companion concept](companion-partner-ideas.md) and the [theming and mascot concept](theming-and-mascot-ideas.md).

Gemini Chan is a persistent partner you can summon anywhere in Kirino. She remembers conversations across model changes and coordinates project chats. Her sprite reacts to activity even when no model is running.

## Architecture and delivery order

Keep appearance, mascot, companion chat and runtime observation independently switchable. Themes work alone. The mascot can react without a companion session. Companion chat remains reachable with the sprite hidden.

| Batch | Phases | Usable result |
| --- | --- | --- |
| A | 1 and 2 | Customizable surfaces and a previewable character pack |
| B | 3 and 4 | A persistent mascot and a portable companion profile |
| C | 5 and 6 | A summonable conversation with live activity cards |
| D | 7 and 8 | Cross-project delegation and optional proactive behavior |

Phase 3 consumes the pack format from phase 2. Phase 5 binds the profile from phase 4 to the overlay and existing chat renderer. Phase 6 feeds the sprite and chat from one activity source. Phases 7 and 8 build on that source. Until the sheet is ready, tapping the mascot can open a local status preview.

## Phase 1. Expand the theme engine

Extend the existing theme model, manager, wallpaper renderer and `theme_mcp`. Keep seed-only creation simple. Missing fields preserve the current appearance and shared wallpaper behavior.

| Area | Proposed controls |
| --- | --- |
| Chat, sidebar and terminal | Independent backgrounds, focal alignment, zoom, offsets, fade, gradients and vignette |
| Materials | Opacity, optional backdrop blur, borders and focus accents on bars, composer, cards and bubbles |
| Layout | Corner radii, bubble styles and compact, normal or cozy spacing |
| Typography | UI and monospace presets, custom fonts |
| Ambient effects | Stars, drifting dust, sparkles and aurora |
| Overrides | Per-project and per-chat appearance |

Expose the controls through settings and MCP. Add palette extraction, contrast checks against the rendered background, preview before apply, and portable theme bundles with optional wallpaper, fonts and mascot assets. Keep font scaling, reduced motion and accessibility preferences under user control. Fall back to solid or translucent materials when blur is unavailable or too costly.

**Acceptance.** Compare existing themes before and after migration. Round-trip a new bundle and inspect each surface for framing and legibility. Verify fallback rendering and accessibility overrides.

## Phase 2. Establish the artwork and pack format

Start with a consistent Gemini Chan reference and transparent 128 × 128 frames. Use a versioned JSON manifest for sprite sheets, state mappings, frame counts, playback rates, anchors and hitboxes. Support community packs without an app update.

Play character poses at 8 to 12 fps. Use Compose springs for movement and Canvas for particles at display refresh rate while active.

| State | Motion or expression |
| --- | --- |
| Idle, sleep | Blink and breathe, then curl up with floating Zzz |
| Thinking, working | Hold a glowing star or type on a tiny keyboard |
| Reading, waiting | Read a document or sit and swing her feet |
| Success, error, approval | Jump with stars, look dizzy or raise an exclamation mark |
| Pet, drag, landing | Blush with hearts, dangle or squash and bounce |
| Wave, curious | Greet or tilt her head |

**Acceptance.** Validate manifests and reject invalid frame bounds. Inspect animated previews for consistent proportions, transparency, alignment and clean loops before integrating the pack.

## Phase 3. Mount the persistent mascot

Mount one overlay above the main navigation content. Preserve animation state across screen changes and save a position that can be clamped to the visible area after restart or rotation. Only the mascot hitbox consumes touches. Avoid the keyboard, composer, selection handles and terminal controls.

| Gesture | Action |
| --- | --- |
| Tap | Open companion chat once available |
| Long press | Open quick actions |
| Double tap | Pet the mascot |
| Drag and release | Pick up and settle on a nearby surface |
| Swipe | Move with inertia |

Offer perch, wander, quiet and hidden modes. Pause animation in the background, slow sleep ticks, limit recomposition to the overlay and honor reduced motion.

**Acceptance.** Test chat switches, terminal typing, keyboard transitions, rotation, restart and touch pass-through without an AI session. Check that double taps do not open chat. Measure idle CPU use and frame times with the overlay on and off.

## Phase 4. Separate identity and memory from the model

Proposed layout under `~/.antigem/companions/gemini-chan/`

```text
persona.md
config.json
memory/
    preferences.md
    relationships.md
    ongoing.md
    episodes/
sessions/
mascot/
```

Store voice, boundaries and communication style in the persona. Configuration selects the harness, model and pack. Keep preferences, shared experiences, unresolved commitments and dated recaps separate from project engineering memory. Live activity expires and never becomes personal memory automatically.

Allow inspection, editing, deletion and disabling by category. Honor explicit remember and forget requests. Use rolling sessions with bounded summaries and a recent transcript tail for handoff. A model switch should carry only the selected companion context.

**Acceptance.** Switch harnesses and resume a conversation. Verify identity and selected memories survive, forgotten details stay out of the next context, and ordinary project chats receive no private companion context.

## Phase 5. Build the companion conversation

Reuse the existing chat renderer, streaming and attachment support in an expandable bottom sheet with a full-screen option. Bind it to the active companion session. Provide entry points through the mascot, sidebar and settings.

Show an expression header, compact project cards and expandable tool activity. Let users open the managed chat directly. Keep the companion's conversational voice separate from concise technical worker briefs.

**Acceptance.** Open the sheet over a partially written message, start a task, dismiss the sheet and reopen it. Confirm the original draft and screen survive, the task continues and the same companion conversation resumes.

## Phase 6. Observe activity without background model calls

Map available chat, worker, approval, terminal, schedule and CI events into one runtime snapshot. Drive expressions, activity cards and template bubbles directly from it. Show unknown or stale state when a source is unavailable.

On each companion turn, derive a compact digest with workspace, active projects, phases, worker counts, blockers, pending approvals, latest CI result and last milestone. Replace the prior digest. Keep it out of persisted conversation history. Observation costs no model calls. Injected text consumes input tokens on each model turn.

| Added context | Target tokens |
| --- | ---: |
| Persona | 400 to 600 |
| Relevant personal memory | 300 to 600 |
| Runtime digest | 150 to 300 |
| Recent episodic summary | 200 to 400 |
| Total | 1,050 to 1,900 |

These targets exclude the conversation itself and tool results.

**Acceptance.** Replay task start, approval, completion, failure and reconnect events. Check that the UI updates with zero model requests. Inspect successive model inputs and stored history for duplicate or stale digests.

## Phase 7. Coordinate projects

| Tier | Role | Responsibility |
| --- | --- | --- |
| 0 | Gemini Chan | Discuss goals, delegate and report progress |
| 1 | Project orchestrator | Plan one feature or goal, dispatch workers and coordinate review and CI |
| 2 | Workers, reviewers and pushers | Implement, investigate, verify and deliver within their assigned roles |

Use Kirino chat tools and completion callbacks. Return three to five lines per milestone to the companion. Keep diffs, raw transcripts and build logs in the project chats. Offer a short follow-up summary or a direct link for deeper investigation.

Preserve project instructions and user-only approvals. Never auto-approve destructive work. Only a dedicated Pusher may push after explicit authorization. Provide inspection, pause and cancellation controls. Persist dispatch identifiers and reconcile active chats after restart before retrying work.

**Acceptance.** Coordinate two concurrent projects, interrupt one for approval and restart Kirino. Verify no duplicate dispatch, no lost approval, correct project routing and bounded summaries.

## Phase 8. Add optional proactivity and customization

| Level | Behavior | Model calls |
| --- | --- | --- |
| Silent | Sprite reactions only | None |
| Aware, proposed default | Template status bubbles | None |
| Expressive | In-character milestone summaries | Per eligible milestone |
| Proactive | Scheduled check-ins and optional reflections | Configurable |

Add quiet hours, cooldowns, event deduplication, category controls and daily or monthly call limits. Include activity history, multiple profiles, companion-specific themes, pack import and backup controls. Keep personal memory out of shareable appearance bundles.

**Acceptance.** Replay duplicate events, quiet hours, exhausted budgets and disabled categories. Verify no unexpected calls. Switch profiles and check that private history and settings remain isolated.

## Settings and discovery

Group themes, wallpapers, materials, typography, ambient effects and packs under **Appearance**. Group profile, personality, model and harness, memory, mascot, awareness, delegation, notifications, privacy and usage under **Companion**. Include size, opacity, movement and interaction controls in mascot settings.

Register every eligible settings row with Kirino's settings search using its displayed localized title. Verify search navigation reaches the intended control.

## Questions to resolve before dependent work

| Decision | Evidence needed |
| --- | --- |
| Ephemeral context support | Trace each harness's prompt assembly and persistence path before enabling digest injection |
| CI visibility | Confirm which Pusher events reach the runtime and how to identify missing results |
| Session portability | Test a bounded handoff across two harnesses, including deleted memories |
| Rendering cost | Compare scrolling, frame times and idle CPU with glass, particles and the overlay enabled separately and together |
| Character consistency | Inspect a small set of idle, drag and landing loops before producing every pose |

## Delegation and model assignments

The roster has ten seats including the orchestrator. Activate seats as needed. Keep each worker with its domain across batches. The orchestrator defines shared interfaces and file ownership before concurrent work starts.

| Seat | Harness and model | Effort | Responsibility |
| --- | --- | --- | --- |
| Orchestrator | Codex Astra 6.3 | Medium | Architecture, briefs, dependencies, capacity, evidence checks and documentation |
| Worker 1 | OpenCode Savant 1.5 | Low | Theme engine, serialization and theme MCP |
| Worker 2 | OpenCode Savant 1.5 | Low | Compose surfaces, appearance settings and companion sheet |
| Worker 3 | OpenCode Savant 1.5 | Low | Mascot renderer, physics and pack loading |
| Worker 4 | OpenCode Savant 1.5 | Low | Companion profiles, memory isolation and persistence |
| Integration specialist | OpenCode Savant 1.5 | High | Harness handoff, ephemeral context, runtime events and project delegation |
| Art director | Codex Astra 6.3 | Medium | Character reference, palette, poses, transparent sprite sheets and pack manifests |
| Visual evaluator | AGY Gemini Neon | Medium | Inspect renders, animation previews and interaction recordings for consistency, readability and usability |
| Code reviewer | AGY Gemini Neon | Medium | Independent full-batch audit of correctness, lifecycle, concurrency, privacy and regressions |
| Pusher | OpenCode API DeepSeek V4.1 Flash 1214 | Low | Authorized push, GitHub Actions monitoring, failure reports and APK delivery |

### Dispatch and handoffs

- Use `savant/subq-savant-1.5`. Start regular workers at Low. The orchestrator may select Medium for a harder brief if supported. Confirm the available effort levels before dispatch, including High for integration.
- Verify the Pusher's exact revision before activation. The listed `opencode/deepseek-v4.1-flash-free` alias does not establish that it serves 1214. Keep the seat dormant until explicit push approval.
- Keep one art director throughout. Agree on the manifest with Worker 3 before producing all poses. The art director owns pack contents and Worker 3 owns parsing and playback.
- Keep visual evaluation and code review in separate read-only chats. Send the complete implementation batch for review after all phases. Route findings to the original authors and verify fixes before closing review.

## Integration and release

Use isolated worktrees for concurrent changes and one local commit per logical change. Follow repository approval rules for integration. Check each phase against its acceptance criteria and record any pending runtime checks. After all implementation phases, send the complete batch to a dedicated reviewer.

Only after explicit push approval, have the Pusher monitor GitHub Actions and deliver the debug APK. Route failures back to the owning worker. Inspect actual renders or screenshots and verify interactions on a running build before UI sign-off. Compilation alone cannot establish runtime behavior.
