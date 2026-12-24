# Kirino Theming, `theme_mcp`, and Persistent Chibi Mascot (Concept & Open Questions)

Status: Early exploration / idea doc (2026-12-24). Intentionally loose so future sessions or agents can propose better architectures, visual ideas, or UX shortcuts rather than following a rigid spec.

## Why this exists

Kirino's current theming system (`app/src/main/java/ai/antigem/theme/` and `ThemeMcp.kt`) already handles colors well: UI tokens, syntax highlighting, editor/diff colors, terminal ANSI 0-15, light/dark mode switching, and a single shared wallpaper image with a flat fade.

That covers palettes, but not atmosphere or personality. Two connected directions came up:

1. **Richer theming and `theme_mcp` controls**: Moving beyond flat colors into per-surface wallpapers, frosted glass surfaces, ambient starry effects, shapes, typography, and smarter MCP tooling.
2. **A persistent chibi mascot (e.g., Gemini Chan)**: A lively companion rendered at Kirino's root layer so it stays alive as you jump between harnesses, chats, and the terminal, with smooth physics, slightly pixelated chibi art, cute reactive states, and particle effects.

---

## Part 1: Expanding Kirino Theming & `theme_mcp`

### Current baseline
- **Files**: `AppTheme.kt`, `Theme.kt`, `ThemeExtras.kt`, `ThemeManager.kt`, `ThemeMcp.kt`, `ChatWallpaper.kt`, `ThemeArt.kt`, `ThemeTerminal.kt`.
- **MCP surface**: Create, update, duplicate, delete, list, apply, export/import JSON, set mode, list tokens, list built-in drawn wallpapers.
- **Limitation**: Non-color visual properties (surface opacity, blur, corner radii, borders, fonts, wallpaper alignment, per-surface backgrounds) are hardcoded.

### Direction ideas
- **Per-surface wallpaper & backdrop**: Independent image, fade, and blur for Chat, Sidebar, and Terminal (for example, vivid character art in chat, dark frosted glass in the sidebar, solid deep void in the terminal).
- **Framing & readability without washing out art**: Focal alignment (top, center, bottom-right), scale, and directional vignette gradients (darkening behind the top bar, text column, or composer bar instead of a uniform flat overlay).
- **Surface material & glassmorphism**: Translucency and optional backdrop blur on the composer, top bar, sidebar, cards, and message bubbles, plus subtle accent or gradient focus borders.
- **Ambient background layer**: Lightweight procedural effects (twinkling starfield, drifting dust/sparkles, slow aurora wisps) that can sit over either a solid color or a wallpaper.
- **Shape, density & typography**: Configurable corner radius style (sharp, soft, pill), chat bubble variants (solid, tinted glass, outlined, gradient), compact/cozy spacing, and UI/monospace font switching (built-in presets or custom `.ttf`/`.otf`).
- **Smarter `theme_mcp` helpers**:
  - Extract a contrast-checked seed palette automatically from a wallpaper image path.
  - Self-contained theme bundles (e.g., `.kirinotheme` zip with JSON tokens + wallpaper + optional font/mascot).
  - Optional per-project or per-chat theme overrides.

### Open questions (theming)
- Which non-color properties belong inside a theme definition vs. global user preferences (for example, should font size and density follow the theme or stay user-level)?
- How should real blur (`Modifier.blur` / RenderEffect on Android 12+) degrade gracefully on older Android versions or when scrolling a heavy chat list without dropping frames?
- How can an agent using `theme_mcp` verify visual polish (framing, glass legibility, vignette balance) beyond numeric contrast checks? Could `theme_mcp` expose a lightweight render/preview or contrast audit for overlaid text on wallpapers?
- What is the cleanest way to keep `theme_create` simple (still just seed colors for quick themes) while letting power users or agents opt into glass, ambient, and per-surface wallpaper tokens?

---

## Part 2: Persistent Chibi Mascot (App-Wide Companion)

### Core idea
A small chibi mascot (starting with Gemini Chan, extensible to custom packs) that lives inside Kirino across every screen: chat, different harnesses, settings, and the terminal.

### Architectural sketch (loose)
- **Root-level persistence**: Mount a single `MascotOverlay` composable above the main navigation/content container in the root `Activity` so switching chats, harnesses, or opening the terminal never destroys the pet's position, animation state, or physics.
- **Zero-interference touch handling**: Only the mascot's small bounding box (~64 to 88 dp) intercepts taps and drags. All touches outside it pass straight through to the UI underneath.
- **Two-speed animation feel**:
  - *Sprite frames at 8 to 12 fps*: 64x64 or 128x128 chibi art (slightly pixelated, crisp, not overly blocky) with 4 to 8 frames per action. Keeps asset size tiny (~50 to 150 KB per sprite sheet).
  - *Physics and effects at 60 to 120 fps*: Compose `Animatable` / spring physics for gentle floating bob, squash-and-stretch on tap, drag inertia, dangling pose when picked up, edge/composer perching, and Canvas particle bursts (four-pointed stars, hearts, `Zzz`, code sparks).
- **Reactive to real Kirino state**:
  - `idle` / `sleep`: Blinks, bobs, naps after inactivity.
  - `thinking` / `streaming`: Holds a glowing star or casts sparkles while an agent responds.
  - `busy` / `terminal`: Tiny typing pose or gear/code sparks while commands or tools run.
  - `attention` / `error`: Small `!` or dizzy indicator when approval is needed or a run fails.
  - `pet` / `drag`: Interactive feedback on tap/drag.
- **`theme_mcp` & pack integration**: Toggle mascot on/off, select mascot pack, adjust size/opacity/behavior, or bundle a mascot with a theme.

### Open questions (mascot)
- **Terminal & keyboard ergonomics**: When the soft keyboard opens or the user is actively typing in the terminal, should the mascot automatically perch above the IME, shrink/fade into a corner, or hide until dismissed?
- **Behavior autonomy**: Should she mostly stay where you drop her (perch mode), occasionally walk along the top edge of the composer bar, or support a switch between "calm perch" and "wander"?
- **Art pipeline & consistency**: What is the best way to produce or import clean, consistent multi-frame chibi sprite sheets without frame-to-frame drift?
  - Option A: Standard grid sprite sheet PNG + tiny `manifest.json` (states, frame count, fps, hitbox, anchor) so anyone can drop in community sprite packs (including existing desktop-pet style sheets).
  - Option B: Layered/procedural rigging (separate head, body, ears, hair, star) animated in Compose for ultra-smooth 60 fps motion with fewer hand-drawn frames.
  - Option C: Hybrid (sprite sheet for poses + Compose Canvas particles/glows/squash-and-stretch).
- **Battery & frame budget**: How do we guarantee near-zero battery/CPU impact when idle or backgrounded (pausing the animation clock when the app is paused, low-frequency ticks during `sleep`, avoiding full-screen recompositions)?
- **Micro-interactions & utility**: Beyond cute reactions, should tapping or long-pressing the mascot do anything useful (quick status bubble like active background tasks, quota, or a quick theme/pet menu), or stay purely playful and unobtrusive?
- **Cross-agent fun**: When multiple subagents or worker chats are running, could the mascot reflect that (for example, orbiting mini-stars for each active worker)?

---

## Suggested starting points (pick any, not sequential)

- **Explore A (Visual polish first)**: Prototype per-surface wallpaper framing + frosted composer glass + optional subtle starry Canvas layer, exposed via `theme_mcp`.
- **Explore B (Mascot MVP first)**: Prototype the root `MascotOverlay` with drag/perch physics, Canvas star particles, and a pluggable sprite-sheet + `manifest.json` loader, using a test chibi Gemini Chan sheet.
- **Explore C (Art & pack format first)**: Nail down a clean, community-friendly mascot pack format and generate/slice a crisp 64x64 or 128x128 chibi Gemini Chan sprite sheet to validate the look on-device before wiring all app hooks.
