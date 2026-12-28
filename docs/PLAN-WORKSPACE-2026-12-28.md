# Kirino workspace audit and delivery plan

Audited on 2026-12-28 at `custom` / `b963ce78`. This is a source review and a design plan. No device traces, runtime measurements, or new renders were collected. The reference is the supplied 13:50 chat-history screenshot with rain, an expanded agent tree, and a violet exposed edge.

**First delivery** — Fix the short drawer edge and preview mismatch, remove the extra running outline, and establish performance baselines. Next, make Core reachable by swipe and useful with data already on screen. Add expensive sources only after measuring the empty shell.

## Scope and decisions

### Design update and wishlist

The following proposals supersede the initial delivery order and sizing suggestions below. The audit remains a record of the reviewed revision. These are design decisions awaiting implementation and device verification.

| Delivery | User outcome | Specification |
| --- | --- | --- |
| 0–1 | Establish performance baselines, fix exposed borders and verify theme inheritance | Sections 1–3 below |
| 2 | Open either drawer by gesture, float it above the workspace and optionally blur the background | [Floating drawers and focus](./DRAWER-FOCUS.md) |
| 3 | Find a file, read project memory or launch a trusted terminal shortcut in seconds | [Core toolbox](./CORE-TOOLBOX.md) |
| 4 | Keep chat pills recognizable, simplify navigation and give Gemini-chan optional switcher duties | [Companion and chat](./COMPANION-AND-CHAT.md) |
| 5–8 | Measure hot paths, expand motion and theme controls, then add optional live data | Sections 5–6 below and the linked acceptance checks |

**Priority change.** Core opens on a personal toolbox. Live dashboards are optional. Use the existing five destinations as routes so pins, commands and memory are always easy to reach. Preserve the earlier approval and activity work as compact summaries or deeper views. Keep Classic available to existing users. Treat the floating dimensions as preset values to test.

**Shared review scenario.** While a response streams, swipe open History, switch chats, open Core, find the project's index, run a saved status command and return to the draft. Verify the companion yields space, one backdrop effect is active at most, the terminal action executes once, and closing both panels restores the original focus and rendering cost. Repeat with motion and blur disabled.

History answers “where was I?” The center keeps the working surface. Core answers “what needs me, what is running, and what changed here?” Opening either side preserves the draft, scroll position, selected workspace, and in-flight work.

The earlier [right-sidebar.md](file:///data/user/0/kirino.moe/files/home/projects/kirino/docs/right-sidebar.md) describes a locked five-tab design. Its implementation status is stale. Keep Overview, Files, Memory, Activity and Run, the Phone / Lab distinction, and delegation to existing editors. Put attention and live work above configuration on Overview. Treat the prior mockup as illustrative. This proposal leaves the original record intact. Any change to its locked interaction choices should be reviewed explicitly before implementation.

The [PERF-AUDIT-2026-12-20.md](file:///data/user/0/kirino.moe/files/home/projects/kirino/docs/PERF-AUDIT-2026-12-20.md) is a list of leads. Several mechanisms have changed. This review covers the Android workspace paths below. Native internals, every provider transport, backend latency, battery draw and device-specific rendering remain unmeasured.

## 1. Evidence and severity

Paths below are relative to `app/src/main/java/ai/antigem` unless marked as tests. Line numbers refer to the audited revision. **Confirmed** means the branch or state transition exists in source. **Risk** means a trace or reproduction is still required.

| Priority | Evidence | Consequence and decision |
| --- | --- | --- |
| P0 confirmed | `theme/AppearanceBorder.kt:104–110,190–231,245–289,457–466` reads physical rounded corners, then trims the exposed drawer line by those radii. `ui/drawer/ChatHistoryDrawer.kt:1100–1116` measures the sheet at 82% of its parent. | A device corner can shorten a line in the middle of the window. The screenshot is consistent with this mechanism. Verify the actual radii on the affected phone. |
| P0 confirmed | `theme/DrawerBackdrop.kt:42–44` rounds logical end corners. The border renderer treats drawer outline and gradient as edge strokes. Only components take the full outline branch. | A straight line clipped to a rounded sheet cannot follow the arcs. Removing the inset alone leaves a new discontinuity. |
| P0 confirmed | `ui/drawer/ChatHistoryDrawer.kt:1070–1076,1104–1112` reads raw sidebar style for tint and border. `theme/SurfaceMaterial.kt:125–129` and `theme/ThemeDraftPreview.kt:107–130` resolve global plus surface. | A global-only border or tint can appear in the editor and disappear in the drawer. Resolve once and pass the same style to each layer. |
| P0 confirmed | `ui/drawer/ChatHistoryDrawer.kt:2959–2975` draws component material, a separate running border and state fills. | Disabling a themed border can still leave a running outline. A selected running row can have two treatments. Keep running status independent of geometry. |
| P0 confirmed | `ui/chat/ChatScreen.kt:752–755,3793,5680,6465–6476,6588–6591` declares drag fraction and dragging, reads them, but has no writer for either. The header sets open. | The opening gesture is unwired in this host. The existing close gesture does not solve entry. |
| P0 confirmed | `ui/core/CoreSidebar.kt:92–174,176–210` has a dialog, scrim, Back, close drag, header and empty weighted body. | Reuse the shell. Avoid duplicating the panel and its callbacks. Test window focus when a drag begins. |
| P1 risk | `ui/drawer/AppDrawerContent.kt:43–58` subscribes to 15 streams while composed. The visibility publisher alone does not gate these reads. | Count emissions and recompositions while closed. Keep the measured shell and defer expensive derivations where traces justify it. |
| P1 risk | `ui/drawer/ChatHistoryDrawer.kt:423–498,1789–1819,1975,2695–2701` builds remembered filter and parent maps, uses stable lazy keys, and recursively counts running descendants. | A frequently changing conversation list can invalidate several maps. Measure nested and wide trees separately. Keep the existing stable keys. |
| P1 risk | `theme/AppearanceBorder.kt:104–110,245` constructs shape geometry in a draw path. `theme/DrawerBackdrop.kt:128–131` already caches tint geometry. | Profile allocations while rain and blur are active. Cache static paths and brushes by geometry and style. |
| P1 risk | `ui/core/CoreSidebar.kt:101–106,130–165` uses an effect keyed on drag progress and always adds a positive close offset. | Frequent effect restarts and direction mistakes become visible once entry is wired. Use one progress owner and explicit edge direction. |
| P1 confirmed | `data/core/CoreStatus.kt:31–63` caches success and failure by scope and path, and visits distinct paths serially. | An offline error can persist until refreshed. A Lab switch can reuse the same logical path. Include target identity and invalidate on reconnect. |
| P1 risk | `ui/chat/ChatScreen.kt:1286–1326,3794` constructs local and alternate entries and passes the base list into Core. | Verify the target before displaying an agent as live. Never imply a local process is the active remote session. |
| P2 confirmed | `ui/core/CoreSidebar.kt:189–199` and `ui/settings/AppearanceSubScreen.kt:1184–1195` use literal Core labels. | Localize both entry and panel together. Keep existing preference IDs stable. |

## 2. Screenshot review and history redesign

The screenshot has three distinct layers of navigation before the first conversation. Seven workspace icons sit above the Kirino title and actions, followed by a provider strip. The top strip spans the window while the sheet ends early. The blank band above it may be a system inset. Measure inset ownership before changing padding.

1. **Shell** — Keep one persistent workspace switcher. When history is open, show a single compact History heading with search, create, and overflow. Preserve a route to workspace switching. Make the scrim boundary and hit testing agree, including the strip above the sheet. Never apply system padding twice.
2. **Filters** — Keep user order, wrap preference and provider names. Give All the same baseline as icons. Use one selected treatment, a scroll cue when clipped, and accessible full provider names. Offer Running and Needs you through existing filters. Show counts only when useful.
3. **Sections** — Surface pending decisions first, then pinned and dated groups. Running is a filter so a chat appears once. Retain workspace grouping, archive, trash and current search behavior. Remember expansion and scroll anchor per filter. A search hit reveals its ancestors and explains hidden ones.
4. **Rows** — Use a quiet selected fill with one leading accent, a small running dot with a text equivalent, and a distinct pending-action badge. Multiselect takes precedence over selection. Stale or disconnected agents must not look active. Preserve read-only and failure affordances.
5. **Trees** — Keep rails aligned with the provider mark. Cap visual indentation after three levels and preserve actual depth in semantics. Label the count with what it counts, e.g. “30 children, 2 running” only if those are the actual totals. The expansion row says how many remain. Test cycles, hidden parents, cross-provider descendants and a running child several levels down.
6. **Readability** — Improve timestamp contrast and reserve a trailing column. Offer a second line for duplicate titles using workspace or provider first. Message snippets are opt-in and suppressed under privacy protection. Avoid repeated menus on every row in compact mode. Preserve a visible selected-row menu, long press, accessibility actions and keyboard access.
7. **Footer** — Keep account switching in a safe-area row with a bounded avatar stack, overflow count and label. Consolidate duplicate settings routes only after checking their destinations. Keep bottom actions clear of gesture navigation, the keyboard and landscape cutouts.
8. **Motion** — Let the list use a quieter surface treatment than chat. Keep the user's explicit wallpaper and motion choices. Reduce decorative activity during a drag if measurements show a benefit. Preserve status visibility with effects disabled.

**Acceptance** — At 320, 360, 412 and 600+ dp, default and 200% text size, no clipped primary action, unreadable count or unreachable account control. Test TalkBack traversal, D-pad, long localized titles, both layout directions, light and dark backgrounds. Target 48 dp touch areas and 4.5-to-1 normal text contrast. Compare screenshots with identical content and theme.

## 3. Border repair and editor

### Geometry contract

Resolve shape, actual sheet bounds, layout direction and exposed side together. History opens from logical start and exposes end. Core opens from logical end and exposes start. In LTR this puts history on the left and Core on the right. Mirror in RTL and provide a physical-side preference if needed. Do not infer the exposed side from layout direction alone.

- Square separator at width W and stroke S uses x = W − S/2 on the right or S/2 on the left. Its painted extent reaches y = 0 and H. Specify cap behavior and test fractional densities. Clamp oversize strokes and skip empty bounds.
- Rounded edge uses the sheet's normalized outline, from the top tangent through both arcs to the bottom tangent. Clip the doubled stroke to the interior as the existing component outline does, restricting the path to the requested sides. Do not add a horizontal cap across the whole sheet. Include zero and asymmetric radii.
- Hardware corner protection applies only where a surface reaches the corresponding physical window corner. Use window-relative bounds and actual intersection. Preserve header behavior in the first patch. Separate content insets from decoration. Avoid double-clipping at system bars, split screen and floating window boundaries.
- Use the same geometry for solid, gradient and inner glow. An inset remains an explicit choice. Distinguish **Exposed edge**, **Whole outline**, **Custom edges** and **Off**. Preserve legacy drawer edge coverage by default. Do not turn all saved drawer outlines into four-sided frames.
- Cache by size, density, direction, shape, edge selection, width and relevant insets. Rebuild on rotation or display change. Read animated phase in draw only. Skip all work for zero width, zero opacity or disabled mode.

### Reproduction and regression fixtures

The existing `app/src/test/java/ai/antigem/theme/AppearanceBorderTest.kt:243–282` explicitly expects hardware corner trimming. Update the contract with paired cases. Do not simply delete the current test.

| Fixture | Expected |
| --- | --- |
| 1000 × 2000 px window, 820 px square drawer, 60 px device radius, 2 px line | Right edge centered at 819 px, paint touches both ends. No 60 px gaps. |
| Same drawer on opposite side | Left edge centered at 1 px in local coordinates. Same vertical coverage. |
| 24 dp rounded exposed side, 1 dp gradient | Continuous arcs with no chord, corner gap, double alpha or abrupt gradient restart. |
| Full-window surface intersecting real corners | Respect the actual safe outline and preserve intentional header insets. |
| Global-only, local-only, local null, explicit zero and explicit none | Editor, saved theme, reopened app and exported bundle agree. Clearing restores inheritance. |
| Running, selected, both, neither with border off | Status remains legible. No unsolicited row outline. |

### Border controls by release

**First** — One card with enable, source, effective width and color, edge diagram, linked thickness, inset, corner tracking, opacity and reset. Show “Inherited · Global · 1 dp” or “Local · Off”. A width of zero, transparent color, inherited disable or inactive mode must explain why the preview is blank. Selecting On restores a usable last width without erasing other overrides.

**Next** — Independent logical edge widths and per-corner radii with linking, endpoint offsets, gradient stops and angle, palette or custom colors, glow strength, spread and softness. Add copy/paste of border properties only and a comparison against light, dark and wallpaper samples. Expose normal, selected, running and pending state styling with a deterministic precedence. Include Undo for reset and paste.

**Advanced** — Solid, edge, gradient, inner glow, outer glow, double, dashed, dotted, glass, bevel, corner-only and fading styles. Offer animated gradient, pulse and comet only after profiling. Center and outside alignment need allocated paint space. Disable unsupported placement on clipped hosts with a reason. Keep geometry, paint and motion independent to avoid a mode for every combination.

**Starting recipe** — Mirrored exposed edges, 1 dp, no inset, theme accent at 55%, track shape, no animation. Optional subtle glow. This is a selectable recipe, never a forced migration.

### Persistence and compatibility

Use one pure resolver for runtime, editor summaries, previews and MCP output. Keep `SurfaceStyle` fields and old defaults. Treat missing values as inherited, explicit zero as zero, explicit off as off, JSON null in a patch as clear and omitted patch properties as unchanged. Use optional nested additions for advanced properties only after validating compatibility with existing theme readers. Preserve existing component-specific rules, especially sidebar row defaults.

Audit constructor defaults, merge, emptiness, finite bounds, normalization, serialization, decoding, copying, reset, undo, duplication, bundle round trip and MCP validation together. Test old JSON fixtures without rewriting them. Older clients may drop new keys on export, so document downgrade behavior. Give Core independent overrides with a documented fallback to the shared sidebar style. Test global edits in the presence of explicit chat overrides.

## 4. Core interaction and contents

### Open and close

1. Route the header button, accessibility action, edge drag and Back through one owner. States are closed, dragging open, settling, open and dragging closed. Keep a single normalized progress value. A cancelled drag returns to the prior stable state. A reversal follows the finger without restarting a coroutine every frame.
2. Begin in a configurable narrow end band inside the system gesture inset. Wait for touch slop and horizontal intent. Yield to system Back, scrollable code, terminal selection, text handles, web content, row actions and the floating switcher. Avoid blanket gesture exclusions. Keep a discoverable button even when swipe is disabled.
3. Use measured width for displacement. Trial thresholds are 35% travel or a directionally consistent fling, with velocity expressed in density-independent units. Verify both directions on different densities. Start with matching 82% phone widths for both drawers and cap at 420 dp on larger layouts. Compare against Core's current 92% / 400 dp phone sizing before changing defaults.
4. Keep touch ownership in the initiating window. The current dialog avoids switcher overlap, but creating a new window midway through a gesture can interrupt it. Prototype a lightweight in-host drag surface, handing off only after release if necessary. Test focus and scrim continuity before choosing. Never mount two live dashboards during handoff.
5. Enforce exclusivity in both directions, including programmatic opens and partial drags. Close menus before drawers. Back dismisses the foremost detail, then the panel. Support predictive-back cancellation. Restore composer focus and IME only if previously active. Restore focus to the opening button for assistive technology.
6. Match the two drawer shapes and expose mirrored borders. Keep a visible background strip for dismissal. Large-screen pinning comes later, with a minimum remaining content width. Do not pin on a phone or cover the composer while resizing.

### Overview, in reading order

| Region | Default behavior | Action |
| --- | --- | --- |
| Header | Core, current project, Phone or named Lab, freshness, close | Change target explicitly. Switching targets cancels obsolete reads. |
| Needs you | Pending permission, question, error, completed job awaiting review. Hide when empty. | Jump to the owning chat and exact request. Never approve merely by opening a tile. |
| Live agents | Provider, task, target, elapsed, running or waiting. Show three then expand. | Navigate to the conversation, parent or provider detail. Revalidate identity before acting. |
| Workspace | Branch, changed files, staged and unstaged totals, last known CI result | Open existing diff or Files. Mark stale data and distinguish detached HEAD and non-repositories. |
| Context | Current model, context used and capacity when reported, compaction history | Open session details. Mark estimates and unknowns. Never infer remaining quota from local token totals. |
| Tasks | Existing plan steps, checkpoints and blockers | Jump to the relevant message. Do not invent progress percentages. |
| Quick actions | New agent, terminal, files, capture a note | Delegate to existing screens with exact workspace and target. |
| Recent output | Artifacts, images, plans, generated files | Open original viewer. Respect privacy, unavailable files and expired links. |

First open should already be useful offline. Render the project and passive status immediately. Show one empty-state action for a new chat. Avoid a grid of empty placeholders. Keep tile order configurable, hide optional sections, and respect small text widths with a single-column layout.

### Deeper destinations

- **Files** — Pinned paths, recent changes, branch and diff summaries, source vs generated labels, open in the correct machine's viewer. No full-tree scan on open.
- **Memory** — Active instruction sources, project rules, loaded skills when reported, drift between Phone and Lab and a private scratchpad. Separate configured from actually loaded. Never display credential contents or assume a file was consumed by a provider.
- **Activity** — Agent timeline, tool events, approvals, background processes, ports, CI, resource samples, usage and provider quotas. Paginate older entries. Distinguish offline, unavailable, stale, paused and zero. Show process scope and units.
- **Run** — Saved actions with target, working directory, arguments and command preview. Require explicit invocation. Reuse the app's permission flow, cancellation and output surfaces. Do not auto-run commands on open or retry side effects.
- **Contextual variants** — Chat prioritizes attention and context. IDE prioritizes changes, symbols and diagnostics. Terminal prioritizes sessions and processes. Files prioritizes properties and bookmarks. Browser prioritizes tabs, downloads and bookmarks. Start in chat. Expand only after each host's gestures and lifecycle are tested.

### Data ownership and lifecycle

| Existing seam | Plan |
| --- | --- |
| `ui/chat/ChatScreen.kt:6560–6618` | Reuse project, agent, chat and file callbacks. Keep the explicit Phone and Lab openers. Project a compact immutable row model instead of sending message bodies into every tile. |
| `ui/agents/AgentStatusModel.kt:100–177` | Consume passive status. Opening Core must not start a backend, wake a machine or bypass cloud cooldown. Audit shared subscription lifetime before adding collectors. |
| `data/core/CoreCatalog.kt`, `CorePinnedStore.kt`, `CoreStatus.kt` | Reuse catalog and pins. Cache by machine identity, workspace and normalized path. Retain successful metadata separately from errors. Bound concurrent stats and refresh visible paths only. |
| `data/core/DriftCheck.kt:79–107`, `CiStatusSource.kt:66–122` | Scope last results to target, repo and branch. Start with explicit refresh. Deduplicate concurrent reads and reject stale completion after navigation. |
| `data/core/UsageStore.kt:23–60`, `CoreCommandsStore.kt:89–174` | Show recorded usage with coverage and time range. Validate saved commands again at invocation. Keep configuration and output out of analytics. |
| `data/nativecore/NativeGit.kt:15–58` | HEAD and index are useful inputs. They do not establish complete worktree status. Prefer an existing status provider, cap results, and label incomplete or unsupported repositories. |

**Work budget** — Closed means no Core-specific timers, collectors of expensive derived data, network calls or directory scans. Dragging uses cached shell content. Settled open subscribes only to visible sections. Closing cancels panel-owned work, leaving agent sessions, terminals and shared transfers alone. Key results by target, repository, branch, conversation and generation as appropriate. Suppress sensitive previews when locked or redacted. Discard old results after account switches.

## 5. Performance investigation

### Preserve working optimizations

| Area | Current evidence | Experiment and decision |
| --- | --- | --- |
| Startup | `AntiGemApplication.kt:125–177` initializes theme, language, transport, media and several device integrations. `ui/chat/ChatViewModel.kt:2863–2879` starts enabled backends and delays guarded cloud detection. | Trace synchronous portions, first frame, composer readiness and first useful chat separately. Defer proven noncritical work after checking service-only starts, ordering, offline mode and first-use cost. A call to init alone does not prove blocking IO. |
| Streaming | `ui/chat/ChatFeedCache.kt:182–242,325–338` retains three chats and reuses safe prefixes. `ui/components/MarkdownContent.kt:759–798,965–978` has another incremental parser and formats trace messages. | Count actual parser calls, full fallbacks, changed tail length, allocations and trace formatting by route. Do not assume both parsers run for the same message. Guard expensive logging where measured. Test tool updates, edits, partial fences, tables, math and provider replacements. |
| Reveal | `ui/components/StreamingTextSmoother.kt:40–74` uses frame pacing and creates growing substrings. | Profile long answers and large backlogs with smoothing on and off. Bound presentation work per frame, preserve Unicode clusters, and flush final content, tool state and errors immediately. Do not debounce authoritative events. |
| History | Keyed lazy lists and remembered maps already exist. | Instrument filter, grouping, tree flattening and count passes separately. If repeated traversal dominates, compute descendant totals once per structural revision with cycle protection. Keep expansion, selection and scroll anchor stable. |
| Preview and theme | `theme/AmbientEffects.kt:110–145,170–201,216–410` bounds particle counts and uses draw-phase motion. `ThemeDraftPreview.kt:229–240,287–299` adds live motion to editor surfaces. | Compare flat, wallpaper, blur, rain, waves, glow and combined cases. Count simultaneous clocks and covered layers. Cache stable geometry. Pause fully obscured scenes, preserve partial visibility and don't change saved themes. Zero effect opacity should avoid scheduling invisible work. |
| Page overview | `ui/components/PageOverview.kt:150–206,227–269` has a serialized capture path and an older layer-recording fallback. | Separate Android 7 from modern devices. Track full bitmap peak, queue depth, capture duration and stale snapshots. Avoid a blanket rewrite based on old findings. |
| Browser | `ui/browser/BrowserScreen.kt:228–248` pauses inactive WebViews and handles lifecycle. | Measure retained memory after tab churn. Trim only recoverable tabs under pressure, preserving forms, audio exceptions and history. Never pause process-wide timers as a local optimization. |
| Terminal | `data/local/LocalTerminalManager.kt:111–125,417–438` enforces main-thread emulator access and batches capped PTY output. | Measure append time and input latency under output floods. Time-slice draining if needed. Preserve byte order, resize, escape sequences, truncation markers and thread confinement. |
| Files, network and background | Chat, drawer and agent snapshots have different visibility and subscription boundaries. Cloud startup has preference and cooldown checks. | Inventory active jobs by owner, count reads and retries by target, measure idle wakeups. Coalesce identical reads, cancel obsolete searches, use bounded IO and preserve required background work. Measure provider time separately from UI presentation. |

### Measurement protocol

Use one reproducible build from GitHub CI for baseline and a matched candidate from the same configuration. No local builds or installs in this audit. Record revision, device class, OS, resolution, refresh rate, navigation mode, thermal state, power mode, theme, provider, account count and dataset. Use synthetic content, redact traces and omit chat text, file contents and tokens.

1. Collect frame timing, main-thread slices, allocation and GC samples, memory, network counts and active jobs. Add trace sections around startup initializers, event receipt, feed mapping, parse, layout, drawer projection, first drag, first visible pixel, settle and Core refresh. Use a common monotonic clock.
2. Compare cold and warm starts separately. Use 10 cold starts, 5 warmups and 30 repeated interactions for initial diagnosis. Repeat suspicious results and use at least 100 interactions before claiming tail percentiles. Report median, p95, maximum, missed-frame ratio and sample count. Keep raw traces with the build record.
3. Use a small history, 1,000 chats and a stress set with a 30-child group, deep nesting, duplicate titles, a cycle and several live agents. Test 100 and 5,000 message conversations with mixed Markdown, code, tool calls, images and edits. Replay identical event timing offline for rendering comparisons.
4. Run open, cancel, reverse, switch, search, expand, scroll, change provider, rotate, background and restore. Repeat drawer and chat switching 50 times, then compare retained memory after settling. Measure stationary idle for five minutes with Core closed, open, backgrounded and disconnected.
5. Run each expensive visual feature alone before combinations. Change one variable per comparison. Separate request-to-first-event from event-to-visible-text. A slow provider and a missed frame have different owners.

### Initial acceptance targets, pending baseline

| Metric | Proposed gate |
| --- | --- |
| Edge gesture to first visible movement | p95 under 50 ms after gesture acceptance. No blank panel during handoff. |
| Cached chat switch to first useful content | p95 under 100 ms, same workspace and cached dataset. |
| Typing during streaming | p95 input-to-paint within two display intervals on reference hardware. No lost input or cursor jumps. |
| Scrolling and dragging | Start with less than 2% missed frames on ordinary fixtures. Report 60, 90 and 120 Hz separately. Frame intervals are 16.7, 11.1 and 8.3 ms. |
| Core overhead | Zero panel-originated remote requests on drag or passive open. No panel-only jobs after dismissal. No repeatable retained growth across settled cycles. |
| Startup and memory | Publish baselines first. Investigate repeatable regressions above 5% and report variance. No absolute speedup claim without matched traces. |
| Correctness | Final streamed output identical, actions delivered once, correct target, no lost draft, no unauthorized machine activation. These block release regardless of frame improvements. |

### Adaptive settings

Reuse the existing motion pause and material blur controls in `ui/settings/ThemePerformanceSettings.kt:40–114`. Keep runtime quality policy separate from serialized appearance. System reduced motion, explicit pause and disabled blur win over every profile. Preserve manual preferences when returning from automatic mode.

| Profile | Decoration | Background and memory |
| --- | --- | --- |
| Eco | Static ambient frame, simple fills, reduced transitions | Small preview cache, defer optional refresh |
| Balanced | Trial 30 fps cap for decoration, selective blur | Budget by visibility and memory pressure |
| Ultra | Display-paced decoration where measured headroom allows | Larger bounded caches, active visible data only |

Never cap input or list scrolling at the decorative rate. Avoid oscillation with a cooldown before restoring expensive effects. Provide a diagnostics view that explains effective quality and the reason for a downgrade. Test battery saver, thermal pressure and manual overrides separately.

## 6. Delivery sequence and rollback

Each row is a reviewable unit. Split model, UI and tests into smaller commits when independently safe. No production behavior changes are included in this plan.

| Order | Work | Exit evidence | Fallback |
| --- | --- | --- | --- |
| 0 | Baseline traces, screenshot fixtures, old JSON fixtures, gesture ownership map | Reproducible scenario manifest and baseline numbers or explicit missing data | Remove optional instrumentation |
| 1 | Correct edge geometry and merged sidebar style. Separate running state from row border. | Paired geometry tests, global/local preview parity, real device screenshots | Revert renderer change without rewriting themes |
| 2 | Wire Core entry, cancellation, mutual exclusion, semantics and mirrored shape | Gesture matrix passes on both sides with keyboard, Back and floating switcher | Keep button entry and disable edge recognizer |
| 3 | Passive Overview with attention, agents, project, context when known and quick actions | Useful offline first frame, correct navigation, no added remote activity | Hide individual sections without losing pins |
| 4 | History hierarchy, provider filters, duplicate titles, row semantics and footer | Screenshot comparison, TalkBack walkthrough, stable tree and scroll anchor | Retain existing filter and expansion IDs |
| 5 | Address measured hot paths independently, highest user-visible cost first | Before and after traces, large-chat and background regression tests | Revert individual optimization |
| 6 | Advanced border editor, Core overrides and presets | Old/new round trips, MCP parity, light/dark and RTL renders | Preserve legacy controls and nullable fields |
| 7 | Files, Memory, Activity, Run, Git, CI and resources | Scope isolation, stale/error states, cancel and retry, permission checks | Disable failing source independently |
| 8 | Profiles, animated styles and contextual expansion to other pages | Frame, idle and memory budgets on representative devices | Static styles and chat-only Core remain usable |

### Verification checklist for implementation

- [ ] Extend `AppearanceBorderTest`, `DrawerBackdropTest`, `ThemeAppearanceBordersTest`, `DrawerVisibilityTest` and `ChatFeedCacheStreamingTest`. Add gesture state, passive-open, cache identity, hierarchy and theme round-trip tests. Include malformed numbers, old themes, null clears and zero values.
- [ ] Validate every added translation path, placeholder count, reserved segment and plural against the Gradle generator. Search tags use literal section enums and plain localization references. Tag new Settings controls where written. Do not index individual user data.
- [ ] Check JSON syntax, localization and search scripts, whitespace, status and focused diffs. Use GitHub CI for compilation and tests. Keep JSON and binary gRPC schema parity for any daemon changes.
- [ ] Inspect actual before and after renders of history, Core and the editor. Include a square sheet, rounded sheet, visible hardware radii, opposing layout directions, long strings, reduced motion, high font scale and narrow landscape.
- [ ] Verify no approval, command, network wake, file mutation or provider change is triggered by a drag or passive preview. Test switching Lab target while a previous result is in flight.
- [ ] Publish measurements with limitations and note any device or provider coverage gaps. A successful compile does not establish visual or performance acceptance.

**First review checkpoint** — Inspect the corrected full-height edge and global-only theme on the same phone as the reference screenshot. Verify running and selected rows remain distinguishable with all borders disabled. Use that result and the trace baseline to decide how much rendering work belongs in the next change.
