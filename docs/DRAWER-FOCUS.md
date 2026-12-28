# Floating History and Core

Proposed interaction and appearance specification for the [workspace roadmap](./PLAN-WORKSPACE-2026-12-28.md). The goal is to keep the active panel crisp and the surrounding chat recognizable. Everything below is a proposal for implementation and testing.

## Layout

History keeps more space for long conversation lists. Core sits slightly lower for one-handed access to files and Play buttons. Both slide from their own edge and leave enough exposed background for dismissal.

| Mode | Geometry | Border |
| --- | --- | --- |
| Classic | Full-height edge sheet, existing width and inset behavior | Exposed edge follows actual sheet corners |
| Inset | Nearly full height, small gutters, anchored to the opening side | Thin continuous outline with linked corners |
| Floating | Adjustable width, height, edge gap and vertical position | Four rounded corners, outline follows the entire silhouette |

### Starting preset for the dark lavender theme

| Setting | History | Core |
| --- | --- | --- |
| Width of safe viewport | 82% | 86% |
| Height of safe viewport | 92% | 86% |
| Vertical anchor | Center | 65% of free space from top |
| Outer edge margin | 8 dp | 10 dp |
| Corner radius | 24 dp | 28 dp |
| Outline | 1 dp lavender at 40% | 1 dp lavender at 40% |
| Workspace blur when enabled | 12 dp | 16 dp |
| Dim amount | 35% | 35% |

Use 86% for Core as the initial trial. Compare 84% for a more compact variant. Offer 24 dp linked corners for a matching pair. Keep saved layouts unchanged until the user selects a preset.

### Positioning rules

1. Measure the available workspace after persistent chrome, cutouts, navigation and any keyboard avoidance. Apply each inset once. Keep the screen-wide scrim independent of panel bounds.
2. Compute height from usable height. Compute top as safe top plus remaining height times anchor plus custom offset. Top, center and bottom correspond to 0, 0.5 and 1. Clamp after offsets. For 800 dp of usable height, Core is 688 dp tall and starts about 73 dp below safe top.
3. Measure width against the safe viewport and reserve the outer gutter and an accessible dismissal target. Cap large-screen width initially at 420 dp. Mirror logical edges in RTL. Translate by the measured panel width plus gutter and shadow extent when closed.
4. On short screens prioritize header, search, dismiss and active input. Allow the body to scroll. Temporarily expand toward full available height when needed. Restore preferred geometry when the keyboard closes. Never save an emergency clamp as the user's preference.
5. Allow vertical adjustment only from an optional handle. Snap to top, center or bottom with a custom offset option. Keep list scrolling independent. Provide accessible move and reset actions. Remember portrait and landscape placements independently.

## Focus blur

Expose **Blur workspace when open** separately from **Panel material blur**. The first softens visible content behind the drawer, including the exposed chat strip. The second controls the frosted appearance of the sheet. Text, controls, selection, borders and companion actions above the scrim stay sharp.

| Focus mode | Behavior |
| --- | --- |
| Off | No visual dim or blur. Preserve modal hit testing, Back and focus isolation. |
| Dim | One tinted scrim at the selected opacity |
| Blur | Blur the underlying workspace, with a readable dim fallback on unsupported devices |
| Blur and dim | Combine a single workspace blur pass with a translucent scrim |

Offer independent mode, radius from 0 to 32 dp, dim strength, tint and optional background motion pause. Provide a live preview with text, a code block, a composer and rain. Warn when a global override prevents the chosen effect. Restore the previous setting when the override clears.

### Rendering contract

- Existing `DrawerBackdrop` decisions depend on sidebar wallpaper, device support and material blur preferences. Trace the current chat-content blur before adding a separate effect. Focus should work even when the panel has an opaque wallpaper.
- One workspace host owns the backdrop. Paint workspace, apply optional focus blur, composite one scrim, then draw the panel. Core currently uses a separate dialog. Pass progress to the underlying host and keep dialog dimming disabled. Check the left Material drawer's built-in scrim before supplying a custom one.
- Never blur the same chat pixels twice. When the workspace is already softened, use tint for translucent panel fill. A distinct panel wallpaper can retain its own independent treatment. Avoid capturing screenshots of live chat, terminal or protected content.
- Keep blur bounds stable and clamp image edges. Cache effects by pixel radius and density. Trial a fixed blur with opacity interpolation against stepped radii. Pick the cheaper option from traces. Do not allocate a bitmap or rebuild a shader on every drag frame.
- Global blur disable and unsupported rendering use dim fallback. Reduced motion removes bounce and animated radius changes. Eco uses dim only. Balanced can wait for settle before enabling blur. Ultra may track the gesture if frame pacing holds. Keep input and scrolling at display cadence.
- Clear every owned effect after cancel, Back, rotation, lifecycle stop or host replacement. The untouched workspace must regain its prior appearance. Blur is cosmetic and cannot replace privacy protection.

## Gestures and motion

Use one gesture owner with the roadmap's cancellation rules. Follow the finger horizontally. Trial a 97% to 100% scale anchored at the opening edge, subtle corner rounding and a short damped spring on release. Optional border illumination should fade after settle. Avoid stretching text. The companion clears the panel's destination once per transition. Avoid moving the drawer in response to the companion.

Keep buttons, external keyboard access and predictive Back. A cancelled gesture leaves the previous drawer, focus, keyboard and scrim state intact. Opening the opposite drawer must not stack scrims or trigger two background effects.

## Appearance Editor

Add **Drawer layout** and **Focus** for History and Core. Expose mode, width, height, alignment, offset, edge margin, linked or independent corners, border coverage, keyboard avoidance, reposition handle, focus settings and reset. Always enforce safe cutout bounds. Offer **Link both drawers** with a source choice and an undoable preview. Unlinking preserves the current effective appearance. Mirroring geometry keeps each drawer on its own side.

Presets are Classic, Soft, Island, Compact, Reach, Minimal and Glass. Classic restores full height. Soft uses small gutters. Island uses the starting table. Compact is shorter and centered. Reach moves lower. Minimal uses a quiet elevation without an outline. Glass adds translucent fill and optional focus blur. Applying a layout preset should leave unrelated theme colors and effects alone.

Keep geometry and visual settings as optional theme overrides. Store device-specific placement, gesture sensitivity and accessibility preferences locally. Old theme JSON must retain existing behavior. Include inheritance labels, compare, undo, reset, import/export, MCP parity where exposed, localization and search tags.

## Acceptance

- Capture both drawers in each mode at rest, half-open and after cancellation. Inspect all four corners, the previously shortened edge, crisp text, shadow clipping and exposed strip. Test wallpaper on and off.
- Test small phones, landscape, tablets, split screen, 200% text, both navigation modes, RTL, keyboard, TalkBack, floating switcher and companion. Ensure no clipped controls or invisible targets.
- Compare dim only, blur only and combined modes during streaming, rain, long-list scrolling and rapid reversals. Record frame timing, allocations and retained layers after 50 cycles. Compare with the roadmap's baseline.
- Verify a tap outside closes without activating the underlying chat. Verify no hidden drawer retains focus, intercepts input, launches a command or keeps a blur layer active.
