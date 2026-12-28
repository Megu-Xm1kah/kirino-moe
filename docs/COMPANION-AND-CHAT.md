# Gemini-chan and the chat workspace

Design proposal extending the [workspace roadmap](./PLAN-WORKSPACE-2026-12-28.md) and [existing companion milestones](./PLAN-GEMINI-CHAN-NEXT.md). The goal is a responsive companion that can replace the floating switcher for people who prefer it while leaving chat usable independently.

## Preserve the chat identity

Keep Plan, Reasoning, access level, Context, Limits and Prompts recognizable. Reuse compact tinted pills, restrained outlines, icons and clear text across Core. Offer reordering, visibility, compact icons with accessible labels, long-press customization and optional pinned command pills. Keep important permission and context warnings discoverable.

Make the top workspace strip collapsible, group lower-priority header actions and clarify the workspace warning icon. Keep the composer layout familiar. Improve code-block horizontal scrolling, monospaced table alignment and scroll-to-bottom placement. Allow quieter ambient effects independently in chat, History and Core.

The top workspace strip, header shortcuts and floating switcher are separate controls. Give each a separate preference. Do not silently remove a navigation path based on the screenshot. Test each combination with and without a hardware keyboard.

## Companion navigation

Offer Floating switcher, Gemini-chan, Both, Gestures only and Disabled for floating navigation. Preserve the existing choice after upgrades. Offer hiding the redundant overlay icon once equivalent actions are accessible. Keep a conventional menu and a Settings recovery route even with gestures off or an unavailable companion pack.

Tap opens a compact action sheet with Core, switch chat, pending approvals, running agents, new chat, quick commands, recent artifacts and companion settings. Provide immediate visual feedback. A playful double tap must never trigger an action accidentally. Route commands through the same reviewed Play flow as the [Core toolbox](./CORE-TOOLBOX.md).

## Motion and expression wishlist

| Event | Response |
| --- | --- |
| Idle, waiting, long task | Breathing, occasional blink, glance, then settle into a seated pose |
| Thinking, working | Head tilt, sparse particles or a quiet typing loop |
| Completed, script finished | Small hop or celebration, optional Review and Dismiss bubble |
| Failed, attention needed | Confused expression or raised hand, with an accessible route to the request |
| Context nearly full | One concerned reaction per threshold crossing, with a link to details |
| Low battery, charging | Sleepy or energized pose when the corresponding event is available |
| Drag, release | Squash, stretch, direction-aware momentum, diminishing bounce and edge snap |
| Tap, double tap | Short acknowledgment and optional playful reaction |
| Inactivity, return | Sleep and wake-up greeting, suppressed during focus mode |

Prioritize user interaction and urgent requests over cosmetic loops. Coalesce repeated provider events. Queue a single summary when several agents finish together. A missed animation must never lose an approval or completion. Keep the persistent record in Activity. Never generate extra agent requests to drive idle behavior.

### Physics and positioning

Use elapsed time, bounded release velocity and a damped spring. Clamp to safe bounds after rotation, keyboard changes or split-screen resize. Stop integrating once motion settles. Offer optional haptics and a reduced-motion path with no bounce. Persist normalized resting positions by orientation.

Reserve space for system gestures, composer, scroll-to-bottom control, switcher and open drawers. Move once to the nearest free resting point when a drawer begins opening. If no safe position remains, tuck the companion away until dismissal. Avoid changing touch targets mid-tap. Store the user's chosen position separately from temporary avoidance.

### Performance and privacy

Offer Static, Lightweight and Full animation levels. Stop hidden and background loops. Trial low-cadence idle playback and display-paced direct manipulation. Cache decoded assets within a measured memory budget, load rare reactions on demand and release unused frames on pressure. Reuse existing event sources. Keep the in-app experience independent of system overlay permission.

Respect quiet hours, muted chats, privacy mode and reduced motion. Hide sensitive output on locked or shared screens. A completion bubble can say “Task finished” without showing a private project name. Never auto-approve requests or expose terminal output through a notification.

## Rollout

1. Fix positioning and event priority. Verify drag, snap, idle CPU, asset memory and accessibility before expanding the reaction library.
2. Add the action sheet and companion-only navigation as opt-in. Test recovery when the companion fails to load or is disabled.
3. Introduce reactions in small groups with motion controls and a preview. Verify interruption, rapid events, cancellation, rotation and hidden-state idle behavior.
4. Compare screenshots and frame timing during scrolling, streaming, drawer focus blur, keyboard animation and terminal output. Keep the old switcher available until every essential action has a tested alternative.
