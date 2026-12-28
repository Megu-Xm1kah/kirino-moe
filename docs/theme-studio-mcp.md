# Theme Studio for agents

Use the existing theme MCP endpoint. Start with `theme_list`, then call `theme_inspect` with the exact ID. Duplicate a built-in theme before editing. Read `theme_schema` for the nested appearance fields and `theme_tokens` for color names.

## Try a design

Send the following arguments to `theme_validate` with a real theme ID. Use the same patch for `theme_diff`, `theme_preview`, `theme_render` or `theme_patch`. Preview and render accept an additional top-level `surface` of chat, sidebar or terminal.

```json
{
  "id": "replace-with-custom-id",
  "patch": {
    "colors": {"primary": "#B7A4FF"},
    "appearance": {
      "global": {"blurEnabled": true, "blurDp": 16},
      "chat": {
        "ambient": "procedural",
        "ambientEnabled": true,
        "layers": [
          {"shape":"streak","motion":"flow","angle":105,"radius":0.7,"length":18,"cycles":2,"count":32,"alpha":0.28,"tint":"#B7A4FF"},
          {"shape":"ring","motion":"pulse","count":9,"seed":34,"radius":5,"glow":0.4}
        ]
      },
      "components": {"composer":{"cornerDp":22,"borderDp":1,"borderOpacity":0.4}}
    }
  }
}
```

Omit fields to preserve them. Null clears an appearance override. The string `none` turns a wallpaper or ambient effect off. Color resets use the patch's `remove` array. Arrays replace the entire layer list.

Use the inspected revision as a top-level `revision` on writes to detect intervening changes. A successful change returns an undo token. Send that token as `snapshot` with the original ID to `theme_restore`. Explicit `theme_snapshot` also creates a token. Only the latest 12 snapshots survive in memory. Restarting the app clears them. Picture files and app-wide preferences are outside these snapshots.

## Visual checks

`theme_resolve` reports the merged surface fields and their sources. Missing fields use renderer defaults. `theme_audit` reports token contrast warnings and estimated particle counts. These do not measure frame rate, contrast over an image, clipping or legibility in motion.

Keep Kirino in the foreground. `theme_preview` opens an interactive sample for up to 30 seconds with scene and chat example selectors. `theme_render` records offscreen without opening a dialog or flashing the preview on the phone. It excludes personal wallpaper images. Inspect the returned PNG before making visual claims.

Both tools accept `scene` (overrides legacy `surface`, default `chat`). Choose `chat` (alias `global`), `sidebar` (alias `history`), `core`, `settings`, `sheet`, `dialog`, `terminal` or `grid`. The grid is a 2×2 contact sheet of chat, history, core and settings.

Choose `chat_example` from `rich` (default), `thinking`, `tools`, `code` or `conversation`. The optional `focus_override` accepts integer radius (0–32), dim (0–80) and tint (0–2). Missing or null fields inherit live PanelOptions.

For `theme_render` only, `views` overrides both single selectors and captures 1–6 views in order. A single PNG comes first in MCP content. Multiple PNGs each follow a text label. For example, use these arguments to compare three views with the same focus radius.

```json
{"views":["grid","sheet","dialog"],"chat_example":"tools","focus_override":{"radius":16}}
```

## Particle recipes

`theme_effect_list` returns the layer schema. `theme_effect_create` takes an ID, surface and layers directly. `theme_recipe` accepts rain, halo or prism. `theme_randomize` accepts an integer seed. These three tools write to the custom theme. For a dry run, use the nested patch above. Each surface allows 1–3 layers, each capped at 40 particles after density adjustment. Angle uses degrees clockwise from right. Motion uses the existing ambient clock and reduced-motion policy.

## App-wide controls

Omit `patch` to read current settings. Changes save immediately, independently of theme selection.

- `theme_focus` accepts global, history, core, sheet, dialog or menu as `target`. Radius uses dp, dim uses integer percent, tint uses 0 for black, 1 for accent or 2 for surface. The override mask uses bits 1, 2 and 4 respectively. Null restores inheritance for a field on a non-global target.
- `theme_drawer` takes history or core. Width uses percent. Floating height uses a fraction. Bias ranges from −1 at the top to 1 at the bottom. While linked, edit History for both layouts. Gesture zones stay independent.
- `theme_companion` takes a patch with card material, opacity, tint, radius, height and feathering. Set `inheritFocus` to false to control the workspace with `blurOverlayBackground`, `overlayBackgroundBlurDp` and `focusDim` (a fraction). In-app card frost can increase the blur beneath the card. System overlay blur depends on Android window support.
