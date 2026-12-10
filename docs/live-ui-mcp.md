# Live UI tools (`app_ui_*`): plan

**Goal:** Phase 2 of [KIRINO-ULTRA-MAX-MCP.md](KIRINO-ULTRA-MAX-MCP.md): the agent sees the app's screen and drives it
like a user, while every state-level tool (`app_*`, `chat_*`) keeps working. Live tools need the activity in front and
the phone unlocked, and they are the ones the user can watch happen.

**Order:** machine first, coordinates second, refs third, lock last. Each step ships alone.

## 2A · Snapshot and taps by coordinate (first, done)

| Tool | Tier | How |
|---|---|---|
| `app_ui_snapshot` | R | `PixelCopy` of the main window at full size, PNG, base64, plus the pixel size and density |
| `app_ui_tap(x, y)` | C | `MotionEvent` down/up on the decor view, on the main thread, at a pixel of the last snapshot |
| `app_ui_swipe(x1, y1, x2, y2, ms)` | C | Down, moves over `ms`, up |
| `app_ui_key("back" \| "home" \| "enter")` | C | Back goes through the activity, Home leaves the app |

In code (`KirinoAppMcp`): `app_ui_snapshot` copies at up to `max_width` (default 1000) and returns the image plus
`image_width/height`, `screen_width/height`, the page and the PNG size; `app_ui_tap` and `app_ui_swipe` take that
picture's pixels, map them onto the window and dispatch the touches on the main thread; `app_ui_key` presses back,
enter or home. They need `AppUiState.foreground` and the window on screen, and say so when it is missing.

Why first: no semantics tree is needed, and the picture already exists (`PageSnapshots.captureWindow`,
`PageOverview.kt:204-224`, downsizes for the page cards; the tool copies at full size with `PixelCopy.request`).
Coordinates come from the snapshot, so the agent works the same way a person does.

Limits, stated in the tool descriptions: pixels are the snapshot's size, corners and dialogs included, and the tool
fails when the window has no surface (the app has no screen) instead of pretending.

## 2B · Text (second, done)

| Tool | Tier | How |
|---|---|---|
| `app_ui_type(text)` | C | Puts the text on the clipboard and pastes it (Ctrl+V) into the field the user is in |
| `app_ui_click(x, y)` | C | A tap that reports `page_before`, `page` and `page_changed` after 350 ms |
| `app_ui_wait(for, timeout_ms)` | R | Waits for the page to change, or for the picture to change (250 ms checks) |

In code: paste is the honest route for emoji and other scripts, and a field that refuses paste stays empty.
`for: "screen"` samples every fourth pixel of a 240 px copy and counts a change only when about 1 in 25 samples
differ, so a blinking cursor is ignored and a dialog or a menu is not.

Typing through key events per character is slow and loses emoji and non-Latin text, so paste is the honest route.
What it cannot do is a field that refuses paste, and that is reported.

## 2C · Refs from the semantics tree (third, done)

`app_ui_snapshot` gains `nodes`: every node with `role`, `text`, `enabled`, `bounds`, `selected` and a `ref` that is
valid until the screen changes (the browser MCP's model). Source: `AndroidComposeView`'s accessibility node provider,
found by walking the decor view. Compose builds that tree only while an accessibility service asks for it, so this step
first checks whether the provider answers, and says so in the tool result rather than returning an empty list.

Done in `KirinoAppMcp`: `app_ui_snapshot` adds `nodes` (ref, role, text, enabled, clickable, editable, checked,
bounds) from the app's window when the accessibility service is running and the app is in front; otherwise
`nodes_unavailable` says which is missing. `app_ui_find(query)` returns the matching nodes and refs, `app_ui_click_ref`
runs the element's own `ACTION_CLICK` and taps its middle when it has none, and `app_ui_set_text_ref` uses
`ACTION_SET_TEXT`. Refs last until the next snapshot or find. `app_ui_scroll_ref` is not written.

## 2D · Input lock and attention

`app_ui_lock(seconds)` keeps the user's touches out for a few seconds while a sequence runs, and
`app_toast(text)` shows one line. Both are visible to the user by design.

## Risks and checks

- **Main thread:** every touch, key event and capture runs on the main looper; the tool waits for it and returns after.
- **Watchability:** a tap is a real tap. The tools never hide from the user, and the descriptions say what was touched.
- **No screen:** with the app in the background or the device asleep, the tool returns an error that says so.
- **Rotation and scale:** coordinates are the snapshot's pixels, and the snapshot carries the size it was taken at.
- **Cost:** a snapshot is a few MB of PNG before compression; the tool downscales above 1600 px wide by default
  (`max_width`, at most 2000), and says the scale it used.

## Out of scope

Shape 3 (a virtual display the agent drives while the user is elsewhere) is a later change, after 2C, in
[KIRINO-ULTRA-MAX-MCP.md](KIRINO-ULTRA-MAX-MCP.md) section 9.
