# Kirino native chat interface

This guide records the approved direction for phone chat and Studio. The baseline is `871242ac`. The rollout below is a design contract. Its implementation, device appearance and runtime behavior remain unverified here.

## Previously shipped work

These are cumulative repository milestones. A commit at the end of a range need not contain every change in that range. Shipped here means landed in source. Some surfaces were still opt-in at the baseline.

| Through | Behavior to preserve |
| --- | --- |
| `875b8c43` | The performance and reliability audit covered feed cache validation, tool-only streams, staged and disk-backed archive handling, restore conflict detection and rollback, cancellation, and per-chat recovery of failed local sends and attachments. Explorer bounds enumeration at the 1000+ marker. Subprocess pipes keep draining after oversized records. Compact context meters, picker defaults and accessible tabs were aligned. |
| `bc88d5bd` | Incremental formatting and styled word reveal smooth bursts of thought text. Preserve scroll position while reading, follow the live edge when appropriate, bridge intermediate Markdown progress and keep complete working labels on stable spinner baselines. History and Core share blur eligibility and fallback opacity. Studio previews isolate drawer actions and filters. |
| `bc88d5bd` | OpenCode retains unacknowledged errors and reasoning across lagging refreshes. Real progress clears stale waits. Compaction depends on a created session and matching observed context usage. Gemini gateway limits are a separate upstream concern. These client changes establish no gateway fix or threshold. |
| `871242ac` | Native ChatMCP cards summarize tools and expose result targets. Validated callbacks appear in the timeline. Step groups reuse dashboard worker data and offer local details. Back from a worker restores the parent and expanded steps. Studio feed handlers are isolated from live worker and conversation actions. |

## Approved rollout

The local implementation promotes native chat and ChatMCP to the default and removes the experimental switch. Appearance is the settings entry point and Studio hosts the full preview. Live chat uses isolated production views. Choose Demo for sample chat content. The earlier CI result for `871242ac` does not cover this rollout.

History keeps settled conversations. The activity strip only shows active workers. A pending request takes precedence over a running or idle indicator in the timeline, worker details and History. A completed tool call describes an event and can coexist with a newer live worker state.

Use the POCO portrait reference at **1220 × 2712 pixels** to assess proportions and curved-edge clearance. Derive spacing from the available window, insets, density and text scale. Keep native theme contrast, accessible names, focus order and touch targets even when the visible controls shrink. Reject raised bevels, decorative glow and a duplicate permanent Session summary.

Promote the native layout across chat, cards and Studio. Remove experimental branches without resetting explicit user choices. The integration owner retires the shared preference and helper after checking all consumers. Preserve floating windows and non-chat callers of shared components. Use existing localized strings. Reuse observed state without adding requests or polling.

### Header and active workers

Keep title actions and status reachable. On the line below the title, place the workspace picker and chevron beside Phone and retain the harness identity. Keep the Core gesture and a visible, accessible alternative. Check both docked and floating hosts.

Replace the permanent Session footer with one compact strip **above execution controls**. Hide it when idle. Show active workers and their history links without repeating context or quota. Distinguish waiting from a request for input only when the state supports it. Back should restore the parent and expanded steps. Studio mirrors the layout with local, guarded interactions.

### Composer

Use one dark rounded surface with a subtle contour and no toolbar partition. Allow extra clearance near curved edges and the keyboard. Align plus, lock, a quiet model pill with quota and chevron, slash, artifact count, voice and a circular accent send or stop button. Keep the primary action pinned as shortcuts scroll. Preserve customized ordering and visibility, expanded input, queue behavior and keyboard actions. Check shared floating switcher behavior outside chat.

### Execution controls

Use compact dark surfaces derived from the theme. Pair semantic icons with readable labels or accessible descriptions. Default to a mint context ring with percentage only, turquoise mode, amber shield for permissions, violet effort, Prompts and More. Preserve customized strips. Move Codex Review into More and all Limits details into the picker. Adapt AGY and OpenCode to their supported controls.

| Observed context | Display |
| --- | --- |
| Confirmed fresh chat without a reading | Context New |
| Missing, stale or unmatched usage | Indicate unavailable usage. Never infer zero or freshness. |
| Matching measurement, including zero | Show the measured percentage when computable. Keep the dialog available and show capacity when known. |

### Conversation and tools

Restore model statistics and every message action. Color input cyan, output mint, cache amber and duration lavender. Keep labels meaningful without color. Draw one aligned rail through progress, workers and validated callbacks within each turn. End it at the user boundary. Integrate a single worker directly and omit empty groups and redundant Workers 0/1 headers.

Expand callbacks with safely rendered Markdown, an explicit truncation indication and access to the source. Keep incomplete or unmatched results distinguishable from success. Preserve incremental rendering and cache correctness during bursts. Expanding a result must not pull a reader back to the live edge or enable live Studio actions.

### History and Core

Measure tree rows and draw continuous ancestor rails and elbows through grandchildren. Terminate each branch at its last child, including after filtering or collapsing. Use muted section dividers, a left accent for the active chat and compact harness icons. Show Running or Needs input only from reliable state. Preserve pins, filters and counts, menus, selection, expansion and scroll position. Keep Core and History materials consistent with blur disabled. Studio drawer changes stay local.

### Generated images

Size inline previews from the image aspect ratio with a cap relative to the available screen. Keep tall images readable without wide side gutters or repeated instructions. Open an immersive edge-to-edge viewer. A tap toggles controls. Keep close, download and refresh clear of system insets. Put long prompts in accessible details. Preserve pinch, pan, double-tap, existing actions and error recovery. Bound decoding for large images even when zooming.

## Questions and activity

Tap the question header to minimize it while reading output. Expand it to resume the same page, choices and write-in draft while mounted. Minimizing never submits, skips or dismisses. Check single and multiple choices, write-ins, multiple pages, large fonts and a second request arriving. A live Codex request accepts structured answers. An async question can survive turn completion and sends a chat reply. Confirm that the transcript distinguishes a reply from dismissal after reopening.

For the next activity pass, keep full commands and output in details. Prefer concise command summaries, distinguish confirmed search misses from failures, animate active work sparingly and respect reduced motion and Eco. Fold queued callbacks together while keeping per-item actions. Prefer delivered results in callback previews.

## Verification matrix

All rows are pending for the integrated rollout. Record the revision, device or window, harness, relevant settings and observed result per row. Use synthetic content and redacted captures. Inspect actual renders before visual sign-off.

| Exercise | Pass condition |
| --- | --- |
| POCO reference, narrow floating window, landscape, large text, keyboard open and screen reader | No clipped labels or edge collisions. Title, workspace, Core fallback and pinned action remain independently operable. |
| Upgrade with either prior gate value, default and customized strips, non-chat switcher | Same native layout, retained choices and working switcher. No stale preference dependency. |
| Expand input, attach, queue, send, stop, retry and switch chats | Correct counts and actions. Failed drafts and attachments recover only in the owning chat. |
| Codex, AGY and OpenCode with fresh, missing, zero and restored usage | Correct meter and dialog. Review and complete Limits remain reachable on Codex. No cross-chat readings or new requests. |
| Burst reasoning, partial Markdown, tool-only updates, manual scroll away and return | Smooth reveal, stable spinner, correct final text and statistics, no scroll theft or stale cache. Compare frame timing against baseline on the same device. |
| Zero, one and multiple workers, waiting, input, completion, history link and Back | Strip appears only while active, above controls. Single worker is inline. Parent expansion returns. No duplicate summary or polling. |
| Valid, malformed, truncated and late callbacks spanning adjacent turns | Only validated results join the correct rail. Expansion, source and message actions work. No invented success. |
| Three-level History with wrapped rows, pins, filter, collapse, menus and scroll | Rails end correctly, counts and selection agree, active accent persists and unknown status stays neutral. |
| Compare Core and History with blur on and off. Repeat navigation and tool actions in Studio | Consistent fallback opacity. Studio leaves live navigation, filters, workers and conversations unchanged. |
| Tall, wide, oversized and failed images, rotation and viewer gestures | Readable inline size, bounded memory, safe hidden and visible controls, working details, download, refresh and fallback. |
| Lagging OpenCode snapshot and a separate Gemini gateway limit response | OpenCode retains the error until acknowledged. Gateway failures remain attributable to the gateway. |
| Interrupted or conflicting archive restore, large directory and oversized log record | No partial overwrite, bounded Explorer enumeration and continued pipe drainage. |

## Risks and open questions

- **Dismissed answers.** Does dismissal leave a pending input request, and which event acknowledges or clears it? Check after reopening and reconnecting before assigning a terminal state.
- **“Turn not found”.** Determine whether the parent turn is absent, delayed or stale after navigation. Capture event ordering with synthetic identifiers. Keep the failure visible and never attach the callback to the nearest turn by position.
- **AGY integration.** Confirm whether the existing host supplies trustworthy freshness and capacity to the controls. If a ChatScreen hook is needed, pass existing state through the host. Keep unknown values explicit.
- **Integration order.** Check both chat hosts, Studio and shared callers before deleting the gate. Look for duplicate worker collectors, stale per-chat state and layout changes that trigger full-feed work on each streamed update.
