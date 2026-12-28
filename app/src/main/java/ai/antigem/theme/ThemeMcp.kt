package ai.antigem.theme

import org.json.JSONArray
import org.json.JSONObject

/**
 * theme_mcp: lets a model see, switch, create and edit the app's color themes (served by AndroidLocalBridgeServer at
 * /theme). Everything goes through [ThemeManager], the same place Settings → Themes uses.
 */
object ThemeMcp {

    const val INSTRUCTIONS = "Controls Kirino's color themes. theme_list shows every theme (built-in and custom) and which is used for the light " +
        "and the dark side; theme_apply switches. To make a theme: call theme_tokens once to see every color and what it is for, then " +
        "theme_create with a name, dark=true/false and at least the seed colors (background, surface, card, surface_variant, on_background, " +
        "on_surface_variant, primary, secondary, tertiary, success, warning, danger, info, code_bg and the syntax_* colors); every other color is " +
        "worked out from them (the IDE editor, diff colors and the terminal palette follow code_bg / code_text and the status colors unless you set editor_* , terminal_* or ansi_*). Read the readability warnings it returns and fix them with theme_update. Built-in themes cannot be changed: " +
        "duplicate one first. Colors are hex like #1E293B or #FF1E293B. " +
        "A theme can also have a wallpaper behind the chat, the sidebar and the terminal: one of the drawn ones (theme_wallpapers) or its own " +
        "picture (wallpaper_image: an absolute path on this phone, an https link or a data: URI). The app always fades a picture enough for the " +
        "theme's text to stay readable; calm pictures with their busy part at the top or bottom work best, and match the theme's colors to the picture. " +
        "A theme can also style the chat, the sidebar and the terminal separately with appearance: each surface takes wallpaper (a drawn id from " +
        "theme_wallpapers, art:<id>, image or none), fade 0 to 1, zoom 1 to 4, offsetX/offsetY -1 to 1 (normalized across the available crop, 0 centers), " +
        "vignette 0 to 1, material controls opacity 0 to 1, blurDp 0 to 32, borderDp 0 to 4 (0 disables the border), cornerDp 0 to 48, and ambient " +
        "(use the ambient enum in the surface schema), with ambientIntensity, ambientSpeed, ambientDensity, ambientSize, ambientAlpha, ambientDrift and ambientColorMode; border style takes borderMode (none, separator, outline, inner_glow, gradient or adaptive; null means adaptive), " +
        "borderColor and borderEndColor (#RRGGBB) and borderOpacity 0 to 1; wallpaper controls wallpaperBlurDp 0 to 32, brightness 0 to 2 (1 unchanged), " +
        "saturation 0 to 2 (1 unchanged) and dim 0 to 1. Alongside chat/sidebar/terminal, appearance takes uiFont, chatFont and monoFont (default, sans, serif, " +
        "monospace, or font:<safe local asset id>; never raw paths), density (compact, normal or cozy) and bubbleStyle (solid, glass, outlined or gradient). " +
        "Per-role typography tuning lives under appearance.typography keyed by ui, chat or code; each role takes weight (100 to 900), italic (boolean), scale (0.8 to 1.5), " +
        "letterSpacingSp (-1 to 3) and lineHeightScale (0.9 to 2). Explicit false, 0 and other set values are kept; omitted fields keep their value on update, null clears a field or role, " +
        "and unknown roles or fields are rejected. " +
        "Omitted fields inherit the theme's normal look on create and keep their previous value on update; " +
        "the literal wallpaper \"none\" explicitly turns a surface's wallpaper off and ambient \"none\" explicitly turns ambient off, while null clears the override " +
        "and makes it inherit again (pass null for a field, a surface or the whole appearance in theme_update to clear it). " +
        "Appearance can also set material overrides per component under appearance.components: topBar, composer, bubbles, thinking, tools, sidebarHeader, sidebarRow, sidebarFooter, switcher, code, settings or terminal. " +
        "Each component takes only opacity, blurDp, cornerDp, borderDp, borderMode, borderColor, borderEndColor, borderOpacity, tintColor (#RRGGBB) and tintOpacity 0 to 1; tintColor and tintOpacity also work on a surface. " +
        "A component merges over its surface (sidebar* over sidebar, terminal over terminal, the rest over chat); explicit 0 and \"none\" are kept, omitted fields keep their value on update, null clears a field or the whole component, and unknown component keys or fields are rejected. " +
        "To pick colors from an existing theme or a picture: theme_palette returns a deterministic suggested seed palette as token names and hex values, " +
        "contrast ratios and warnings, without creating or applying anything. source=theme reads an existing loaded theme (id/name, default the theme " +
        "on screen); source=user_wallpaper samples the user's own wallpaper already chosen in Settings → Themes → Chat wallpaper; source=theme_wallpaper " +
        "samples the actual saved picture of a registered theme's own wallpaper (id/name, default the theme on screen) without changing the app's " +
        "wallpaper, cache or selection. If a theme has only drawn art or its picture is unavailable, theme_wallpaper says so and does not fall back to token colors. " +
        "For image sources, contrast ratios are estimates from sampled colors, not actual rendered contrast; the returned suggested_theme.colors and " +
        "suggested_theme.dark can be passed to theme_create. " +
        "For precise edits use theme_schema, theme_inspect, theme_validate then theme_patch with revision. " +
        "Patch accepts nested colors and appearance like theme_update. Omit to keep, null appearance fields inherit. " +
        "Use theme_effect_list for procedural recipes. Set ambient=procedural and layers on a surface. " +
        "theme_focus is app-wide, separate from theme files. Render synthetic previews only when requested."

    private fun prop(type: String, description: String, enum: List<String>? = null) = JSONObject().apply {
        put("type", type); put("description", description)
        enum?.let { put("enum", JSONArray(it)) }
    }

    private fun tool(name: String, description: String, required: List<String> = emptyList(), vararg props: Pair<String, JSONObject>) = JSONObject().apply {
        put("name", name)
        put("description", description)
        put("inputSchema", JSONObject().apply {
            put("type", "object")
            put("properties", JSONObject().apply { props.forEach { (k, v) -> put(k, v) } })
            if (required.isNotEmpty()) put("required", JSONArray(required))
        })
    }

    private val idProp = "id" to prop("string", "Theme id or name (default: the theme on screen)")
    private val colorsProp = "colors" to prop("object", "Token → hex color, e.g. {\"background\": \"#0B1020\", \"primary\": \"#FF4FD8\"}. Keys from theme_tokens.")
    private val wallpaperProp = "wallpaper" to prop("string", "A drawn wallpaper by id (see theme_wallpapers), or \"none\" to remove the theme's wallpaper")
    private val wallpaperImageProp = "wallpaper_image" to prop("string",
        "The theme's own wallpaper picture: an absolute path on this phone (e.g. a file you saved in the home folder), an https link to a picture, or a data:image/...;base64,... URI. At most 20 MB; kept small (1280 px).")
    private val wallpaperFadeProp = "wallpaper_fade" to prop("number", "How much the theme's background covers its picture, 0 to 0.95 (default 0.5); the app raises it when the text needs more")

    private fun nullableProp(type: String, description: String, enum: List<String>? = null) =
        prop(type, description, enum).apply {
            put("type", JSONArray().put(type).put("null"))
            optJSONArray("enum")?.put(JSONObject.NULL)
        }

    private fun surfaceStyleSchema(about: String): JSONObject = prop("object",
        "$about: {wallpaper, fade, zoom, offsetX, offsetY, vignette, opacity, blurDp, wallpaperBlurDp, brightness, saturation, dim, borderDp, cornerDp, borderMode, borderColor, borderEndColor, borderOpacity, tintColor, tintOpacity, ambient}; null clears the whole surface"
    ).apply {
        put("properties", JSONObject().apply {
            put("wallpaper", prop("string", "Drawn wallpaper id (see theme_wallpapers), \"art:<id>\", \"image\" for the theme's own picture, or \"none\" to turn this surface's wallpaper off explicitly (persisted as \"none\"); null clears the override and inherits the theme's wallpaper; omitted on update keeps the previous choice"))
            put("fade", prop("number", "0 to 1: how much the theme's background covers this surface's wallpaper; null clears it"))
            put("zoom", prop("number", "1 to 4: zoom of this surface's wallpaper (1 = fitted); null clears it"))
            put("offsetX", prop("number", "-1 to 1: horizontal focus across the crop left by zoom, normalized across the available crop (0 centers); null clears it"))
            put("offsetY", prop("number", "-1 to 1: vertical focus across the crop left by zoom, normalized across the available crop (0 centers); null clears it"))
            put("vignette", prop("number", "0 to 1: extra darkening toward the edges; null clears it"))
            put("opacity", prop("number", "0 to 1: opacity of this surface's material; null keeps the theme's default"))
            put("blurDp", prop("number", "0 to 32: backdrop blur of this surface's material in dp; null keeps the theme's default"))
            put("wallpaperBlurDp", prop("number", "0 to 32: blur of this surface's wallpaper in dp; null clears the override and inherits the theme's wallpaper"))
            put("brightness", prop("number", "0 to 2: brightness of this surface's wallpaper (1 = unchanged); null clears the override and inherits the theme's wallpaper"))
            put("saturation", prop("number", "0 to 2: saturation of this surface's wallpaper (1 = unchanged); null clears the override and inherits the theme's wallpaper"))
            put("dim", prop("number", "0 to 1: darkening of this surface's wallpaper; null clears the override and inherits the theme's wallpaper"))
            put("borderDp", prop("number", "0 to 4: border width of this surface's material in dp (0 disables the border); null keeps the theme's default"))
            put("cornerDp", prop("number", "0 to 48: corner radius of this surface's material in dp; null keeps the theme's default"))
            put("borderMode", prop("string", "Border style: \"none\" disables it, \"adaptive\" follows the surface; null clears the override and inherits the theme's default (adaptive); omitted on update keeps the previous choice", SurfaceStyle.BORDER_MODES))
            put("borderColor", prop("string", "Border color as #RRGGBB; null clears the override and inherits the theme's color; omitted on update keeps the previous choice"))
            put("borderEndColor", prop("string", "Gradient border end color as #RRGGBB; null clears the override and inherits the theme's color; omitted on update keeps the previous choice"))
            put("borderOpacity", prop("number", "0 to 1: border opacity; null clears the override and inherits the theme's default; omitted on update keeps the previous choice"))
            put("tintColor", prop("string", "Tint color as #RRGGBB; null clears the override and inherits the theme's color; omitted on update keeps the previous choice"))
            put("tintOpacity", prop("number", "0 to 1: tint opacity; null clears the override and inherits the theme's default; omitted on update keeps the previous choice"))
            put("ambient", nullableProp("string", "Ambient background effect: \"none\" explicitly turns it off (persisted as \"none\"); null clears the override and inherits the theme's default; omitted on update keeps the previous choice", SurfaceStyle.AMBIENTS))
            put("ambientEnabled", nullableProp("boolean", "Enable the configured effect"))
            put("ambientColorMode", nullableProp("string", "Particle palette", SurfaceStyle.AMBIENT_COLOR_MODES))
            put("ambientIntensity", nullableProp("number", "0.2 to 2.5, null inherits"))
            put("ambientSpeed", nullableProp("number", "0.25 to 3, null inherits"))
            put("ambientDensity", nullableProp("number", "0.3 to 2.5, null inherits"))
            put("ambientSize", nullableProp("number", "0.5 to 2.2, null inherits"))
            put("ambientAlpha", nullableProp("number", "0 to 1, null inherits"))
            put("ambientDrift", nullableProp("number", "-1 to 1, null inherits"))
            put("layers", ParticleLayer.schema().put("type", JSONArray().put("array").put("null")))
        })
    }

    private fun componentStyleSchema(about: String): JSONObject = prop("object",
        "$about: only material/tint fields {opacity, blurDp, cornerDp, borderDp, borderMode, borderColor, borderEndColor, borderOpacity, tintColor, tintOpacity}; null clears this component override"
    ).apply {
        put("properties", JSONObject().apply {
            put("opacity", prop("number", "0 to 1: material opacity; null clears the override and inherits the surface"))
            put("blurDp", prop("number", "0 to 32: material backdrop blur in dp; null clears the override and inherits the surface"))
            put("cornerDp", prop("number", "0 to 48: material corner radius in dp; null clears the override and inherits the surface"))
            put("borderDp", prop("number", "0 to 4: border width in dp (0 disables the border); null clears the override and inherits the surface"))
            put("borderMode", prop("string", "Border style: \"none\" disables it, \"adaptive\" follows the component; null clears the override and inherits the surface; omitted on update keeps the previous choice", SurfaceStyle.BORDER_MODES))
            put("borderColor", prop("string", "Border color as #RRGGBB; null clears the override and inherits the surface; omitted on update keeps the previous choice"))
            put("borderEndColor", prop("string", "Gradient border end color as #RRGGBB; null clears the override and inherits the surface; omitted on update keeps the previous choice"))
            put("borderOpacity", prop("number", "0 to 1: border opacity; null clears the override and inherits the surface; omitted on update keeps the previous choice"))
            put("tintColor", prop("string", "Tint color as #RRGGBB; null clears the override and inherits the surface; omitted on update keeps the previous choice"))
            put("tintOpacity", prop("number", "0 to 1: tint opacity; null clears the override and inherits the surface; omitted on update keeps the previous choice"))
        })
    }

    private val appearanceProp = "appearance" to prop("object",
        "Appearance overrides under appearance: surfaces {global, chat, sidebar, terminal}, each {wallpaper, fade, zoom, offsetX, offsetY, vignette, opacity, blurDp, wallpaperBlurDp, brightness, saturation, dim, borderDp, cornerDp, borderMode, borderColor, borderEndColor, borderOpacity, tintColor, tintOpacity, ambient}, " +
            "plus components {" + COMPONENT_KEYS.joinToString(", ") + "} for per-component material/tint overrides (example: {\"components\": {\"topBar\": {\"opacity\": 0.85, \"blurDp\": 12}, \"sidebarRow\": {\"borderDp\": 0, \"tintColor\": \"#FF4FD8\", \"tintOpacity\": 0.5}}}), " +
            "and root fields uiFont, monoFont, density and bubbleStyle. " +
            "Omitted fields keep their value on update (or inherit the theme's normal look on create); null clears a field, null for a surface or component clears that surface or component, " +
            "null for appearance clears all of it. A wallpaper or ambient of \"none\" is kept as \"none\" (explicitly off), not cleared; explicit 0 is kept too."
    ).apply {
        put("properties", JSONObject().apply {
            put("global", surfaceStyleSchema("Default surface for all scopes"))
            put("chat", surfaceStyleSchema("Chat surface"))
            put("sidebar", surfaceStyleSchema("Sidebar surface"))
            put("terminal", surfaceStyleSchema("Terminal surface"))
            put("components", prop("object",
                "Per-component overrides keyed by one of ${COMPONENT_KEYS.joinToString(", ")}. Each takes only material/tint fields (opacity, blurDp, cornerDp, borderDp, borderMode, borderColor, borderEndColor, borderOpacity, tintColor, tintOpacity). " +
                    "Example: {\"topBar\": {\"opacity\": 0.85, \"blurDp\": 12}, \"sidebarRow\": {\"borderDp\": 0, \"tintColor\": \"#FF4FD8\", \"tintOpacity\": 0.5}}. " +
                    "Omitted fields keep their value on update, null clears a field (or the whole component when the component itself is null), and unknown keys or fields are rejected."
            ).apply {
                put("properties", JSONObject().apply {
                    COMPONENT_KEYS.forEach { key -> put(key, componentStyleSchema(key)) }
                })
            })
            put("uiFont", prop("string", "UI font: default, sans, serif, monospace, or font:<safe local asset id> (letters, digits, _ and -, max 64 chars; never a raw path). null clears it and inherits the theme's default; omitted on update keeps the previous choice"))
            put("chatFont", prop("string", "Chat message font: default, sans, serif, monospace, or font:<safe local asset id> (letters, digits, _ and -, max 64 chars; never a raw path). null clears it and inherits the theme's default; omitted on update keeps the previous choice"))
            put("monoFont", prop("string", "Monospace font: default, sans, serif, monospace, or font:<safe local asset id> (letters, digits, _ and -, max 64 chars; never a raw path). null clears it and inherits the theme's default; omitted on update keeps the previous choice"))
            put("typography", prop("object",
                "Per-role typography tuning keyed by ui, chat or code. Each role takes only {weight, italic, scale, letterSpacingSp, lineHeightScale}; " +
                    "omitted fields keep their value on update, null clears a field (or the role when the role itself is null), explicit false and 0 are kept, and unknown roles or fields are rejected."
            ).apply {
                put("properties", JSONObject().apply {
                    ThemeTypography.ROLES.forEach { role ->
                        put(role, prop("object", "$role typography tuning").apply {
                            put("properties", JSONObject().apply {
                                put("weight", prop("integer", "100 to 900: font weight; null clears the override and inherits the default"))
                                put("italic", prop("boolean", "true for italic, false explicitly upright; null clears the override and inherits the default"))
                                put("scale", prop("number", "0.8 to 1.5: text size multiplier; null clears the override and inherits the default"))
                                put("letterSpacingSp", prop("number", "-1 to 3: extra letter spacing in sp; null clears the override and inherits the default"))
                                put("lineHeightScale", prop("number", "0.9 to 2: line height multiplier; null clears the override and inherits the default"))
                            })
                        })
                    }
                })
            })
            put("density", prop("string", "Spacing density: compact, normal or cozy. null clears it and inherits the theme's default; omitted on update keeps the previous choice", ThemeAppearance.DENSITIES))
            put("bubbleStyle", prop("string", "Chat bubble style: solid, glass, outlined or gradient. null clears it and inherits the theme's default; omitted on update keeps the previous choice", ThemeAppearance.BUBBLE_STYLES))
        })
    }

    fun tools(): JSONArray = JSONArray().apply {
        ThemeStudioMcp.operations.forEach { (name, description) ->
            val fields = mutableListOf<Pair<String, JSONObject>>()
            val required = mutableListOf<String>()
            if (name !in listOf("theme_schema","theme_effect_list","theme_focus","theme_companion","theme_drawer")) fields.add(idProp)
            if (name in listOf("theme_patch","theme_diff","theme_validate","theme_preview","theme_render")) {
                fields.add("patch" to prop("object","Nested changes. Use theme_schema for fields, bounds and null inheritance."))
                if (name == "theme_patch") required.add("patch")
            }
            if (name in listOf("theme_restore","theme_patch","theme_effect_create","theme_recipe","theme_randomize"))
                fields.add("revision" to prop("string","Expected revision from theme_inspect"))
            if (name in listOf("theme_effect_create","theme_recipe","theme_randomize","theme_preview","theme_render"))
                fields.add("surface" to prop("string","Default chat",listOf("global","chat","sidebar","terminal")))
            if (name == "theme_preview" || name == "theme_render") {
                val scenes = listOf("chat", "sidebar", "history", "core", "settings", "sheet", "dialog", "terminal", "grid", "global")
                fields.add("scene" to prop("string", "Overrides surface. Grid shows four scenes.", scenes))
                if (name == "theme_render") fields.add("views" to prop("array", "Ordered scenes overriding scene and surface")
                    .put("items", prop("string", "Scene", scenes)).put("minItems", 1).put("maxItems", 6))
                fields.add("chat_example" to prop("string", "Default rich",
                    listOf("rich", "thinking", "tools", "code", "conversation")))
                val focus = JSONObject()
                for ((key, max) in mapOf("radius" to 32, "dim" to 80, "tint" to 2)) {
                    focus.put(key, prop("integer", "Null inherits the live setting")
                        .put("type", JSONArray().put("integer").put("null")).put("minimum", 0).put("maximum", max))
                }
                fields.add("focus_override" to prop("object", "Temporary focus settings")
                    .put("properties", focus).put("additionalProperties", false))
            }
            when (name) {
                "theme_diff" -> fields.add("other" to prop("string","Second theme id instead of patch"))
                "theme_restore" -> { required.add("snapshot"); fields.add("snapshot" to prop("string","Snapshot or undo token")) }
                "theme_effect_create" -> { required.add("layers"); fields.add("layers" to ParticleLayer.schema()) }
                "theme_recipe" -> { required.add("recipe"); fields.add("recipe" to prop("string","Preset",listOf("rain","halo","prism"))) }
                "theme_randomize" -> { required.add("seed"); fields.add("seed" to prop("integer","Deterministic seed")) }
                "theme_drawer" -> {
                    required.add("target")
                    fields.add("target" to prop("string","Drawer",listOf("history","core")))
                    fields.add("patch" to prop("object","mode Classic/Inset/Floating, width 68..92 percent, height 0.72..0.96, bias -1..1, gesture Edge/Wide/Half/Anywhere/Disabled"))
                }
                "theme_companion" -> fields.add("patch" to prop("object",
                    "inheritFocus and blurOverlayBackground booleans, focusDim 0..0.8, overlayBackgroundBlurDp 0..32, " +
                    "cardOpacity .45..1, cardBlurDp 0..28, cardTintHex #RRGGBB or empty, cardCornerDp 12..36, " +
                    "cardHeightFraction 0.42..0.85, featherDp 0..28, cardStyle glass/solid/minimal. Set inheritFocus=false for independent background controls."))
                "theme_focus" -> {
                    fields.add("target" to prop("string","Default global",listOf("global","history","core","menu","sheet","dialog")))
                    fields.add("patch" to prop("object","radius 0..32 dp, dim 0..80 percent, tint 0 black 1 accent 2 surface. Mask bits 1/2/4. Omit to read."))
                }
            }
            put(tool(name,description,required,*fields.toTypedArray()))
        }
        put(tool("theme_list", "Every theme (built-in and custom), light or dark, and which one is used for each side and on screen now."))
        put(tool("theme_get", "All colors of one theme (as hex), plus its readability check.", emptyList(), idProp))
        put(tool("theme_tokens", "Every color token a theme can set, what it is used for, and which ones are the seeds to give when creating a theme."))
        put(tool("theme_palette",
            "Suggest a deterministic seed palette (token names and hex colors) from an existing loaded theme, the user's own chosen wallpaper, or a registered theme's own wallpaper picture, " +
                "without creating or applying a theme. Returns suggested_theme.colors and suggested_theme.dark for theme_create, contrast ratios " +
                "for text pairs and warnings. Sampled image contrast is an estimate from sampled colors, not actual rendered contrast.",
            emptyList(),
            "source" to prop("string", "Where to extract from: theme (an existing loaded theme's resolved tokens; see id), user_wallpaper (the user's own Chat wallpaper chosen in Settings → Themes → Chat wallpaper), or theme_wallpaper (the actual saved picture of a registered theme's own wallpaper; see id, no fallback to tokens). Default: theme", listOf(ThemePalette.SOURCE_THEME, ThemePalette.SOURCE_USER_WALLPAPER, ThemePalette.SOURCE_THEME_WALLPAPER)),
            idProp))
        put(tool("theme_wallpapers", "The drawn wallpapers a theme can use (by id, with whether they suit a dark or a light theme), and the app's wallpaper setting."))
        put(tool("theme_apply", "Use a theme (for its side: light or dark). If the app's mode would not show that side, the mode switches to it.",
            listOf("id"), idProp))
        put(tool("theme_set_mode", "Light, dark, or follow the system (Auto).", listOf("mode"),
            "mode" to prop("string", "The mode", listOf("system", "light", "dark"))))
        put(tool("theme_create",
            "Create a custom theme. Give the seed colors (see theme_tokens); the rest is worked out from them or taken from base. Returns the id and readability warnings.",
            listOf("name", "dark"),
            "name" to prop("string", "Theme name, e.g. Neon Night"),
            "dark" to prop("boolean", "true for a dark theme, false for a light one"),
            colorsProp,
            "base" to prop("string", "Theme to start from (default: the default theme of the same side)"),
            "about" to prop("string", "One line describing the look"),
            wallpaperProp, wallpaperImageProp, wallpaperFadeProp, appearanceProp,
            "apply" to prop("boolean", "Use it right away (default true)")))
        put(tool("theme_update", "Change colors, name or description of a custom theme (only the given colors change; dependent ones are worked out again).",
            listOf("id"), idProp, colorsProp,
            "name" to prop("string", "New name"), "about" to prop("string", "New description"),
            "remove" to prop("array", "Tokens to reset to the base theme's value"),
            wallpaperProp, wallpaperImageProp, wallpaperFadeProp, appearanceProp,
            "apply" to prop("boolean", "Also use it now")))
        put(tool("theme_duplicate", "Copy a theme (built-in or custom) into a new custom theme you can edit.", listOf("id"), idProp,
            "name" to prop("string", "Name of the copy")))
        put(tool("theme_delete", "Delete a custom theme. Ask the user first.", listOf("id"), idProp))
        put(tool("theme_export", "A theme as JSON (to share or keep).", emptyList(), idProp))
        put(tool("theme_import", "Add a theme from JSON (as made by theme_export).", listOf("json"),
            "json" to prop("string", "The theme JSON"), "apply" to prop("boolean", "Use it right away (default false)")))
    }

    private fun text(message: String) = JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", message)))
    private fun json(o: JSONObject) = text(o.toString(2))
    private fun error(message: String) = text(message).put("isError", true)

    internal fun target(args: JSONObject): AppTheme? {
        val id = args.optString("id").trim()
        return if (id.isEmpty()) ThemeManager.current else ThemeManager.find(id)
    }

    private fun studioPatch(): JSONObject {
        // Clone before enriching the schema so older clients retain their original tool signatures.
        val appearance = JSONObject(appearanceProp.second.toString())
        fun annotate(node: JSONObject) {
            val type = node.opt("type")
            if (type is String) {
                node.put("type",JSONArray().put(type).put("null"))
                node.optJSONArray("enum")?.put(JSONObject.NULL)
            }
            if (type == "number" || type == "integer") {
                val bounds = Regex("^(-?[0-9.]+) to ([0-9.]+)").find(node.optString("description"))
                bounds?.groupValues?.get(1)?.toDoubleOrNull()?.let { node.put("minimum",it) }
                bounds?.groupValues?.get(2)?.toDoubleOrNull()?.let { node.put("maximum",it) }
            }
            node.optJSONObject("properties")?.let { fields ->
                fields.keys().forEach { annotate(fields.getJSONObject(it)) }
            }
        }
        annotate(appearance)
        return prop("object","Strict custom theme patch").put("additionalProperties",false)
        .put("properties",JSONObject().put("colors",colorsProp.second).put("appearance",appearance)
            .put("wallpaper",nullableProp("string","Art ID or none")).put("wallpaper_fade",nullableProp("number","0 to 0.95"))
            .put("remove",JSONObject().put("type","array").put("items",prop("string","Color token")))
            .put("name",prop("string","1–40 characters")).put("about",prop("string","Up to 200 characters")))
    }

    private fun themeJson(t: AppTheme) = JSONObject().apply {
        put("id", t.id); put("name", t.name); put("dark", t.dark); put("built_in", t.builtIn)
        when {
            t.wallpaper == AppTheme.WALLPAPER_IMAGE -> put("wallpaper", "its own picture")
            t.wallpaper?.startsWith(AppTheme.WALLPAPER_ART) == true -> put("wallpaper", t.wallpaper.removePrefix(AppTheme.WALLPAPER_ART))
            t.builtIn && themeHasArt(t.id) -> put("wallpaper", t.id)
        }
        t.wallpaperFade?.let { put("wallpaper_fade", it.toDouble()) }
        t.appearance?.takeUnless { it.isEmpty() }?.let { put("appearance", it.toJson()) }
        if (t.about.isNotBlank()) put("about", t.about)
        t.base?.let { put("base", it) }
        val uses = listOfNotNull(
            "light side".takeIf { ThemeManager.lightId == t.id && !t.dark },
            "dark side".takeIf { ThemeManager.darkId == t.id && t.dark },
            "on screen now".takeIf { ThemeManager.current.id == t.id }
        )
        if (uses.isNotEmpty()) put("in_use", JSONArray(uses))
    }

    /** Parses "colors"; unknown tokens and bad values are reported, not applied. */
    internal fun colorsOf(args: JSONObject, problems: MutableList<String>): Map<String, Long> {
        val o = args.optJSONObject("colors") ?: return emptyMap()
        val out = LinkedHashMap<String, Long>()
        o.keys().forEach { k ->
            val key = k.trim().lowercase()
            when {
                key !in ThemeTokens.keys -> problems += "unknown token \"$k\" (see theme_tokens)"
                else -> ThemeTokens.parse(o.optString(k))?.let { out[key] = it } ?: run { problems += "\"$k\": \"${o.optString(k)}\" is not a hex color" }
            }
        }
        return out
    }

    /**
     * Reads the "appearance" argument against [current]. Missing "appearance" keeps [current]; JSON null clears all of
     * it. Inside it, omitted surfaces and fields keep their value and JSON null clears that surface or field. Bad
     * values are reported in [problems] and not applied. Returns null when nothing is left set.
     */
    internal fun appearanceOf(args: JSONObject, current: ThemeAppearance?, problems: MutableList<String>): ThemeAppearance? {
        if (!args.has("appearance")) return current
        if (args.isNull("appearance")) return null
        val o = args.optJSONObject("appearance")
        if (o == null) {
            problems += "appearance must be an object (or null to clear it)"
            return current
        }
        var global = current?.global
        var chat = current?.chat
        var sidebar = current?.sidebar
        var terminal = current?.terminal
        var uiFont = current?.uiFont
        var monoFont = current?.monoFont
        var chatFont = current?.chatFont
        var density = current?.density
        var bubbleStyle = current?.bubbleStyle
        var components = current?.components ?: emptyMap()
        var typography = current?.typography ?: emptyMap()
        val keys = o.keys()
        while (keys.hasNext()) {
            val raw = keys.next()
            when (val key = raw.trim().lowercase()) {
                ThemeAppearance.KEY_GLOBAL -> global = surfaceAfter(key, raw, o, global, problems)
                ThemeAppearance.KEY_CHAT -> chat = surfaceAfter(key, raw, o, chat, problems)
                ThemeAppearance.KEY_SIDEBAR -> sidebar = surfaceAfter(key, raw, o, sidebar, problems)
                ThemeAppearance.KEY_TERMINAL -> terminal = surfaceAfter(key, raw, o, terminal, problems)
                "components", "component" -> components = componentsAfter(raw, o, components, problems)
                "uifont", "ui_font" -> uiFont = stringAfter(raw, o, "appearance.uiFont", uiFont,
                    "default, sans, serif, monospace or font:<safe local asset id>", { ThemeAppearance.normalizeFont(it) }, problems)
                "monofont", "mono_font" -> monoFont = stringAfter(raw, o, "appearance.monoFont", monoFont,
                    "default, sans, serif, monospace or font:<safe local asset id>", { ThemeAppearance.normalizeFont(it) }, problems)
                "chatfont", "chat_font" -> chatFont = stringAfter(raw, o, "appearance.chatFont", chatFont,
                    "default, sans, serif, monospace or font:<safe local asset id>", { ThemeAppearance.normalizeFont(it) }, problems)
                "typography" -> typography = typographyAfter(raw, o, typography, problems)
                "density" -> density = stringAfter(raw, o, "appearance.density", density,
                    ThemeAppearance.DENSITIES.joinToString(", "), { ThemeAppearance.normalizeDensity(it) }, problems)
                "bubblestyle", "bubble_style" -> bubbleStyle = stringAfter(raw, o, "appearance.bubbleStyle", bubbleStyle,
                    ThemeAppearance.BUBBLE_STYLES.joinToString(", "), { ThemeAppearance.normalizeBubbleStyle(it) }, problems)
                else -> problems += "unknown appearance key \"$raw\" (use global, chat, sidebar, terminal, components, uiFont, chatFont, monoFont, typography, density or bubbleStyle)"
            }
        }
        return ThemeAppearance(
            global = global, chat = chat, sidebar = sidebar, terminal = terminal,
            uiFont = uiFont, monoFont = monoFont, chatFont = chatFont,
            density = density, bubbleStyle = bubbleStyle,
            components = components, typography = typography
        ).bounded().takeUnless { it.isEmpty() }
    }

    /**
     * A string field of appearance: JSON null clears it, a valid value (normalized by [normalize]) sets it, anything
     * else is reported and leaves it as it was ([current]).
     */
    private fun stringAfter(
        rawKey: String, o: JSONObject, label: String, current: String?, allowed: String,
        normalize: (String?) -> String?, problems: MutableList<String>
    ): String? {
        if (o.isNull(rawKey)) return null
        val given = o.optString(rawKey).trim()
        val normalized = normalize(given)
        if (normalized != null) return normalized
        problems += "$label \"$given\" is not one of $allowed"
        return current
    }

    /**
     * Patches appearance.typography: omitted roles keep their tuning, JSON null clears one role (or all when
     * typography itself is null), unknown roles and fields are reported and rejected.
     */
    private fun typographyAfter(
        rawKey: String,
        parent: JSONObject,
        current: Map<String, FontTuning>,
        problems: MutableList<String>
    ): Map<String, FontTuning> {
        if (parent.isNull(rawKey)) return emptyMap()
        val o = parent.optJSONObject(rawKey)
        if (o == null) {
            problems += "appearance.typography must be an object (or null to clear it)"
            return current
        }
        val out = LinkedHashMap(current)
        val keys = o.keys()
        while (keys.hasNext()) {
            val raw = keys.next()
            val role = ThemeTypography.normalizeRoleKey(raw)
            if (role == null) {
                problems += "unknown typography role \"$raw\" (use ${ThemeTypography.ROLES.joinToString(", ")})"
                continue
            }
            if (o.isNull(raw)) {
                out.remove(role)
                continue
            }
            val tuningObj = o.optJSONObject(raw)
            if (tuningObj == null) {
                problems += "appearance.typography.$role must be an object (or null to clear it)"
                continue
            }
            val updated = tuningAfter(role, tuningObj, out[role], problems)
            if (updated == null) out.remove(role) else out[role] = updated
        }
        return out
    }

    /** Applies one role tuning object on top of [current]; unknown fields are rejected. */
    private fun tuningAfter(
        role: String,
        o: JSONObject,
        current: FontTuning?,
        problems: MutableList<String>
    ): FontTuning? {
        val label = "appearance.typography.$role"
        var tuning = current ?: FontTuning()
        val keys = o.keys()
        while (keys.hasNext()) {
            val raw = keys.next()
            when (raw.trim().lowercase()) {
                "weight", "fontweight", "font_weight" -> {
                    if (o.isNull(raw)) {
                        tuning = tuning.copy(weight = null)
                    } else {
                        val rawValue = o.opt(raw)
                        val d = (rawValue as? Number)?.toDouble() ?: Double.NaN
                        if (!d.isFinite() || d != d.toLong().toDouble() || d.toInt() < FontTuning.WEIGHT_MIN || d.toInt() > FontTuning.WEIGHT_MAX) {
                            problems += "$label.weight must be an integer from ${FontTuning.WEIGHT_MIN} to ${FontTuning.WEIGHT_MAX}"
                        } else {
                            tuning = tuning.copy(weight = d.toInt())
                        }
                    }
                }
                "italic" -> {
                    if (o.isNull(raw)) {
                        tuning = tuning.copy(italic = null)
                    } else {
                        val value = o.opt(raw) as? Boolean
                        if (value != null) tuning = tuning.copy(italic = value)
                        else problems += "$label.italic must be true, false or null"
                    }
                }
                "scale" -> tuning = tuning.copy(scale = boundedNumber(o, raw, "$label.scale", FontTuning.SCALE_MIN, FontTuning.SCALE_MAX, tuning.scale, problems))
                "letterspacingsp", "letter_spacing_sp", "letterspacing" -> tuning = tuning.copy(letterSpacingSp = boundedNumber(o, raw, "$label.letterSpacingSp", FontTuning.LETTER_SPACING_MIN, FontTuning.LETTER_SPACING_MAX, tuning.letterSpacingSp, problems))
                "lineheightscale", "line_height_scale" -> tuning = tuning.copy(lineHeightScale = boundedNumber(o, raw, "$label.lineHeightScale", FontTuning.LINE_HEIGHT_MIN, FontTuning.LINE_HEIGHT_MAX, tuning.lineHeightScale, problems))
                else -> problems += "unknown typography field \"$raw\" for $role (use weight, italic, scale, letterSpacingSp or lineHeightScale)"
            }
        }
        return tuning.bounded().takeUnless { it.isEmpty() }
    }

    /**
     * Patches appearance.components: omitted components keep their override, JSON null clears one component (or all
     * when the components object itself is null), unknown keys and unknown fields are reported and rejected.
     */
    private fun componentsAfter(
        rawKey: String,
        parent: JSONObject,
        current: Map<String, SurfaceStyle>,
        problems: MutableList<String>
    ): Map<String, SurfaceStyle> {
        if (parent.isNull(rawKey)) return emptyMap()
        val o = parent.optJSONObject(rawKey)
        if (o == null) {
            problems += "appearance.components must be an object (or null to clear it)"
            return current
        }
        val out = LinkedHashMap(current)
        val keys = o.keys()
        while (keys.hasNext()) {
            val raw = keys.next()
            val componentKey = ComponentStyles.normalizeKey(raw)
            if (componentKey == null) {
                problems += "unknown component \"$raw\" (use ${COMPONENT_KEYS.joinToString(", ")})"
                continue
            }
            if (o.isNull(raw)) {
                out.remove(componentKey)
                continue
            }
            val style = o.optJSONObject(raw)
            if (style == null) {
                problems += "appearance.components.$componentKey must be an object (or null to clear it)"
                continue
            }
            val updated = componentAfter(componentKey, style, out[componentKey], problems)
            if (updated == null) out.remove(componentKey) else out[componentKey] = updated
        }
        return out
    }

    /** Applies one component style object on top of [current]; only material/tint fields are accepted. */
    private fun componentAfter(
        componentKey: String,
        o: JSONObject,
        current: SurfaceStyle?,
        problems: MutableList<String>
    ): SurfaceStyle? {
        val label = "appearance.components.$componentKey"
        var style = current ?: SurfaceStyle()
        val keys = o.keys()
        while (keys.hasNext()) {
            val raw = keys.next()
            when (raw.trim().lowercase()) {
                "opacity" -> style = style.copy(opacity = boundedNumber(o, raw, "$label.opacity", SurfaceStyle.OPACITY_MIN, SurfaceStyle.OPACITY_MAX, style.opacity, problems))
                "blurdp", "blur_dp" -> style = style.copy(blurDp = boundedNumber(o, raw, "$label.blurDp", SurfaceStyle.BLUR_DP_MIN, SurfaceStyle.BLUR_DP_MAX, style.blurDp, problems))
                "blurenabled", "blur_enabled" -> style = style.copy(blurEnabled = booleanAfter(o, raw, "$label.blurEnabled", style.blurEnabled, problems))
                "cornerdp", "corner_dp" -> style = style.copy(cornerDp = boundedNumber(o, raw, "$label.cornerDp", SurfaceStyle.CORNER_DP_MIN, SurfaceStyle.CORNER_DP_MAX, style.cornerDp, problems))
                "borderdp", "border_dp" -> style = style.copy(borderDp = boundedNumber(o, raw, "$label.borderDp", SurfaceStyle.BORDER_DP_MIN, SurfaceStyle.BORDER_DP_MAX, style.borderDp, problems))
                "bordermode", "border_mode" -> style = style.copy(borderMode = borderModeAfter(o, raw, "$label.borderMode", style.borderMode, problems))
                "bordercolor", "border_color" -> style = style.copy(borderColor = hexColorAfter(o, raw, "$label.borderColor", style.borderColor, problems))
                "borderendcolor", "border_end_color" -> style = style.copy(borderEndColor = hexColorAfter(o, raw, "$label.borderEndColor", style.borderEndColor, problems))
                "borderopacity", "border_opacity" -> style = style.copy(borderOpacity = boundedNumber(o, raw, "$label.borderOpacity", SurfaceStyle.BORDER_OPACITY_MIN, SurfaceStyle.BORDER_OPACITY_MAX, style.borderOpacity, problems))
                "tintcolor", "tint_color" -> style = style.copy(tintColor = hexColorAfter(o, raw, "$label.tintColor", style.tintColor, problems))
                "tintopacity", "tint_opacity" -> style = style.copy(tintOpacity = boundedNumber(o, raw, "$label.tintOpacity", SurfaceStyle.TINT_OPACITY_MIN, SurfaceStyle.TINT_OPACITY_MAX, style.tintOpacity, problems))
                else -> problems += "unknown component field \"$raw\" for components.$componentKey (use opacity, blurDp, cornerDp, borderDp, borderMode, borderColor, borderEndColor, borderOpacity, tintColor or tintOpacity)"
            }
        }
        return ComponentStyles.restrict(style).bounded().takeUnless { it.isEmpty() }
    }

    /** A nullable border mode patch: JSON null clears it, a valid token sets it, invalid input is reported. */
    private fun borderModeAfter(o: JSONObject, raw: String, label: String, current: String?, problems: MutableList<String>): String? {
        if (o.isNull(raw)) return null
        val given = o.optString(raw).trim()
        val normalized = SurfaceStyle.normalizeBorderMode(given)
        if (normalized != null) return normalized
        problems += "$label \"$given\" is not one of ${SurfaceStyle.BORDER_MODES.joinToString(", ")}"
        return current
    }

    /** A nullable #RRGGBB color patch: JSON null clears it, a valid color sets it, invalid input is reported. */
    private fun hexColorAfter(o: JSONObject, raw: String, label: String, current: String?, problems: MutableList<String>): String? {
        if (o.isNull(raw)) return null
        val given = o.optString(raw).trim()
        val normalized = SurfaceStyle.normalizeBorderColor(given)
        if (normalized != null) return normalized
        problems += "$label \"$given\" must be a #RRGGBB color"
        return current
    }

    /** Applies one surface object of "appearance" on top of [current]; JSON null clears the surface. */
    private fun surfaceAfter(surfaceKey: String, rawKey: String, parent: JSONObject, current: SurfaceStyle?, problems: MutableList<String>): SurfaceStyle? {
        if (parent.isNull(rawKey)) return null
        val o = parent.optJSONObject(rawKey)
        if (o == null) {
            problems += "appearance.$surfaceKey must be an object (or null to clear it)"
            return current
        }
        val label = "appearance.$surfaceKey"
        var style = current ?: SurfaceStyle()
        val keys = o.keys()
        while (keys.hasNext()) {
            val raw = keys.next()
            when (raw.trim().lowercase()) {
                "wallpaper" -> {
                    if (o.isNull(raw)) {
                        // JSON null clears the override so the surface inherits the theme's wallpaper again
                        style = style.copy(wallpaper = null)
                    } else {
                        val given = o.optString(raw).trim()
                        val normalized = SurfaceStyle.normalizeWallpaper(given)
                        if (normalized != null) style = style.copy(wallpaper = normalized)
                        else problems += "$label.wallpaper \"$given\" is not a drawn wallpaper id, art:<id>, image or none (see theme_wallpapers)"
                    }
                }
                "fade" -> style = style.copy(fade = boundedNumber(o, raw, "$label.fade", SurfaceStyle.FADE_MIN, SurfaceStyle.FADE_MAX, style.fade, problems))
                "zoom" -> style = style.copy(zoom = boundedNumber(o, raw, "$label.zoom", SurfaceStyle.ZOOM_MIN, SurfaceStyle.ZOOM_MAX, style.zoom, problems))
                "offsetx", "offset_x" -> style = style.copy(offsetX = boundedNumber(o, raw, "$label.offsetX", SurfaceStyle.OFFSET_MIN, SurfaceStyle.OFFSET_MAX, style.offsetX, problems))
                "offsety", "offset_y" -> style = style.copy(offsetY = boundedNumber(o, raw, "$label.offsetY", SurfaceStyle.OFFSET_MIN, SurfaceStyle.OFFSET_MAX, style.offsetY, problems))
                "vignette" -> style = style.copy(vignette = boundedNumber(o, raw, "$label.vignette", SurfaceStyle.VIGNETTE_MIN, SurfaceStyle.VIGNETTE_MAX, style.vignette, problems))
                "opacity" -> style = style.copy(opacity = boundedNumber(o, raw, "$label.opacity", SurfaceStyle.OPACITY_MIN, SurfaceStyle.OPACITY_MAX, style.opacity, problems))
                "blurdp", "blur_dp" -> style = style.copy(blurDp = boundedNumber(o, raw, "$label.blurDp", SurfaceStyle.BLUR_DP_MIN, SurfaceStyle.BLUR_DP_MAX, style.blurDp, problems))
                "blurenabled", "blur_enabled" -> style = style.copy(blurEnabled = booleanAfter(o, raw, "$label.blurEnabled", style.blurEnabled, problems))
                "wallpaperblurdp", "wallpaper_blur_dp" -> style = style.copy(wallpaperBlurDp = boundedNumber(o, raw, "$label.wallpaperBlurDp", SurfaceStyle.WALLPAPER_BLUR_DP_MIN, SurfaceStyle.WALLPAPER_BLUR_DP_MAX, style.wallpaperBlurDp, problems))
                "brightness" -> style = style.copy(brightness = boundedNumber(o, raw, "$label.brightness", SurfaceStyle.BRIGHTNESS_MIN, SurfaceStyle.BRIGHTNESS_MAX, style.brightness, problems))
                "saturation" -> style = style.copy(saturation = boundedNumber(o, raw, "$label.saturation", SurfaceStyle.SATURATION_MIN, SurfaceStyle.SATURATION_MAX, style.saturation, problems))
                "dim" -> style = style.copy(dim = boundedNumber(o, raw, "$label.dim", SurfaceStyle.DIM_MIN, SurfaceStyle.DIM_MAX, style.dim, problems))
                "borderdp", "border_dp" -> style = style.copy(borderDp = boundedNumber(o, raw, "$label.borderDp", SurfaceStyle.BORDER_DP_MIN, SurfaceStyle.BORDER_DP_MAX, style.borderDp, problems))
                "cornerdp", "corner_dp" -> style = style.copy(cornerDp = boundedNumber(o, raw, "$label.cornerDp", SurfaceStyle.CORNER_DP_MIN, SurfaceStyle.CORNER_DP_MAX, style.cornerDp, problems))
                "bordermode", "border_mode" -> {
                    if (o.isNull(raw)) {
                        // JSON null clears the override so the surface inherits the theme's adaptive border again
                        style = style.copy(borderMode = null)
                    } else {
                        val given = o.optString(raw).trim()
                        val normalized = SurfaceStyle.normalizeBorderMode(given)
                        if (normalized != null) style = style.copy(borderMode = normalized)
                        else problems += "$label.borderMode \"$given\" is not one of ${SurfaceStyle.BORDER_MODES.joinToString(", ")}"
                    }
                }
                "bordercolor", "border_color" -> {
                    if (o.isNull(raw)) {
                        style = style.copy(borderColor = null)
                    } else {
                        val given = o.optString(raw).trim()
                        val normalized = SurfaceStyle.normalizeBorderColor(given)
                        if (normalized != null) style = style.copy(borderColor = normalized)
                        else problems += "$label.borderColor \"$given\" must be a #RRGGBB color"
                    }
                }
                "borderendcolor", "border_end_color" -> {
                    if (o.isNull(raw)) {
                        style = style.copy(borderEndColor = null)
                    } else {
                        val given = o.optString(raw).trim()
                        val normalized = SurfaceStyle.normalizeBorderColor(given)
                        if (normalized != null) style = style.copy(borderEndColor = normalized)
                        else problems += "$label.borderEndColor \"$given\" must be a #RRGGBB color"
                    }
                }
                "borderopacity", "border_opacity" -> style = style.copy(borderOpacity = boundedNumber(o, raw, "$label.borderOpacity", SurfaceStyle.BORDER_OPACITY_MIN, SurfaceStyle.BORDER_OPACITY_MAX, style.borderOpacity, problems))
                "tintcolor", "tint_color" -> {
                    if (o.isNull(raw)) {
                        style = style.copy(tintColor = null)
                    } else {
                        val given = o.optString(raw).trim()
                        val normalized = SurfaceStyle.normalizeTintColor(given)
                        if (normalized != null) style = style.copy(tintColor = normalized)
                        else problems += "$label.tintColor \"$given\" must be a #RRGGBB color"
                    }
                }
                "tintopacity", "tint_opacity" -> style = style.copy(tintOpacity = boundedNumber(o, raw, "$label.tintOpacity", SurfaceStyle.TINT_OPACITY_MIN, SurfaceStyle.TINT_OPACITY_MAX, style.tintOpacity, problems))
                "ambient" -> {
                    if (o.isNull(raw)) {
                        // JSON null clears the override so the surface inherits the theme's ambient default again
                        style = style.copy(ambient = null)
                    } else {
                        val given = o.optString(raw).trim()
                        val normalized = SurfaceStyle.normalizeAmbient(given)
                        if (normalized != null) style = style.copy(ambient = normalized)
                        else problems += "$label.ambient \"$given\" is not one of ${SurfaceStyle.AMBIENTS.joinToString(", ")}"
                    }
                }
                "ambientenabled", "ambient_enabled" -> style = style.copy(ambientEnabled = booleanAfter(o, raw, "$label.ambientEnabled", style.ambientEnabled, problems))
                "ambientcolormode", "ambient_color_mode" -> {
                    val mode = o.optString(raw).trim().lowercase()
                    if (o.isNull(raw)) style = style.copy(ambientColorMode = null)
                    else if (mode in SurfaceStyle.AMBIENT_COLOR_MODES) style = style.copy(ambientColorMode = mode)
                    else problems += "$label.ambientColorMode is invalid"
                }
                "ambientintensity", "ambient_intensity" -> style = style.copy(ambientIntensity = boundedNumber(o, raw, "$label.ambientIntensity", 0.2f, 2.5f, style.ambientIntensity, problems))
                "ambientspeed", "ambient_speed" -> style = style.copy(ambientSpeed = boundedNumber(o, raw, "$label.ambientSpeed", 0.25f, 3f, style.ambientSpeed, problems))
                "ambientdensity", "ambient_density" -> style = style.copy(ambientDensity = boundedNumber(o, raw, "$label.ambientDensity", 0.3f, 2.5f, style.ambientDensity, problems))
                "ambientsize", "ambient_size" -> style = style.copy(ambientSize = boundedNumber(o, raw, "$label.ambientSize", 0.5f, 2.2f, style.ambientSize, problems))
                "ambientalpha", "ambient_alpha" -> style = style.copy(ambientAlpha = boundedNumber(o, raw, "$label.ambientAlpha", 0f, 1f, style.ambientAlpha, problems))
                "ambientdrift", "ambient_drift" -> style = style.copy(ambientDrift = boundedNumber(o, raw, "$label.ambientDrift", -1f, 1f, style.ambientDrift, problems))
                "layers" -> style = style.copy(layers = if (o.isNull(raw)) null else ParticleLayer.parse(o.getJSONArray(raw)))
                else -> problems += "unknown appearance field \"$raw\" for $surfaceKey"
            }
        }
        return style.bounded().takeUnless { it.isEmpty() }
    }

    /** A nullable boolean patch: JSON null clears it, a boolean sets it, anything else is reported. */
    private fun booleanAfter(o: JSONObject, key: String, label: String, current: Boolean?, problems: MutableList<String>): Boolean? {
        if (o.isNull(key)) return null
        val raw = o.opt(key)
        return when (raw) {
            is Boolean -> raw
            is String -> when (raw.trim().lowercase()) {
                "true" -> true
                "false" -> false
                else -> { problems += "$label must be true, false or null"; current }
            }
            else -> { problems += "$label must be true, false or null"; current }
        }
    }

    /**
     * A number field of appearance: JSON null clears it, a number in [min]..[max] sets it, anything else is reported
     * and leaves it as it was ([current]).
     */
    private fun boundedNumber(o: JSONObject, key: String, label: String, min: Float, max: Float, current: Float?, problems: MutableList<String>): Float? {
        if (o.isNull(key)) return null
        val raw = o.opt(key)
        val d = (raw as? Number)?.toDouble() ?: Double.NaN
        if (!d.isFinite()) {
            problems += "$label must be a number from $min to $max"
            return current
        }
        val f = d.toFloat()
        if (f < min || f > max) {
            problems += "$label must be from $min to $max (got $raw)"
            return current
        }
        return f
    }

    /** The drawn wallpapers (built-in themes with art). */
    private fun drawnWallpapers() = BuiltInThemes.all.filter { themeHasArt(it.id) }

    /**
     * Applies the wallpaper arguments to the saved custom theme [t] (it needs its id for a picture file): a drawn one
     * by id, "none", or its own picture. Problems are added to [problems]; returns the theme as saved.
     */
    private suspend fun withWallpaper(t: AppTheme, args: JSONObject, problems: MutableList<String>): AppTheme {
        var wallpaper = t.wallpaper
        var fade = t.wallpaperFade
        val named = args.optString("wallpaper").trim()
        val image = args.optString("wallpaper_image").trim()
        if (named.isNotEmpty()) {
            when {
                named.equals("none", ignoreCase = true) -> {
                    if (wallpaper == AppTheme.WALLPAPER_IMAGE) ChatWallpaper.deleteThemeImage(t.id)
                    wallpaper = null
                }
                themeHasArt(named) -> {
                    if (wallpaper == AppTheme.WALLPAPER_IMAGE && image.isEmpty()) ChatWallpaper.deleteThemeImage(t.id)
                    wallpaper = AppTheme.WALLPAPER_ART + named
                }
                else -> problems += "no drawn wallpaper \"$named\" (see theme_wallpapers)"
            }
        }
        if (image.isNotEmpty()) {
            val err = ChatWallpaper.saveThemeImage(t.id, image)
            if (err == null) wallpaper = AppTheme.WALLPAPER_IMAGE else problems += "wallpaper_image: $err"
        }
        if (args.has("wallpaper_fade")) {
            val f = args.optDouble("wallpaper_fade").toFloat()
            if (f.isNaN()) problems += "wallpaper_fade must be a number from 0 to 0.95" else fade = f.coerceIn(0f, 0.95f)
        }
        if (wallpaper == t.wallpaper && fade == t.wallpaperFade) return t
        return ThemeManager.saveCustom(t.copy(wallpaper = wallpaper, wallpaperFade = fade))
    }

    private fun report(t: AppTheme, problems: List<String>, appliedMode: String?, applied: Boolean): JSONObject {
        val warnings = ThemeTokens.check(ThemeManager.resolvedColors(t))
        return json(themeJson(t).apply {
            put("applied", applied)
            appliedMode?.let { put("mode_switched_to", it.lowercase()) }
            if (problems.isNotEmpty()) put("ignored", JSONArray(problems))
            put("readability", if (warnings.isEmpty()) JSONArray().put("ok") else JSONArray(warnings))
            if (warnings.isNotEmpty()) put("hint", "Fix the low-contrast pairs with theme_update (lighter text on dark, darker text on light).")
            // a theme's wallpaper shows only while Settings → Themes → Chat wallpaper is on "Theme's"
            if (themeHasWallpaper(t) && ChatWallpaper.mode != ChatWallpaper.Mode.THEME) {
                put("wallpaper_note", "The app's chat wallpaper is set to " + (if (ChatWallpaper.mode == ChatWallpaper.Mode.NONE) "None" else "the user's own picture") +
                    ", so this theme's wallpaper doesn't show. Settings → Themes → Chat wallpaper → Theme's shows it.")
            }
        })
    }

    suspend fun call(name: String, args: JSONObject): JSONObject {
        return try {
        when (name) {
            "theme_schema" -> json(JSONObject().put("patch",studioPatch()).put("tokens",JSONArray(ThemeTokens.keys.toList()))
                .put("effects",JSONArray(SurfaceStyle.AMBIENTS)).put("instructions", INSTRUCTIONS))
            "theme_effect_list" -> json(JSONObject().put("effects",JSONArray(SurfaceStyle.AMBIENTS))
                .put("schema",ParticleLayer.schema()).put("example",JSONArray(ParticleLayer.defaults.map { it.json() })))
            in ThemeStudioMcp.operations -> {
                val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
                    ThemeStudioMcp.execute(name,args)
                }
                if (name == "theme_render") {
                    val images = result.optJSONArray("images") ?: JSONArray().put(result)
                    val content = JSONArray()
                    val example = parseChatScenario(args).name.lowercase()
                    for (i in 0 until images.length()) {
                        val image = images.getJSONObject(i)
                        if (images.length() > 1) content.put(JSONObject().put("type", "text")
                            .put("text", "View: ${image.getString("view")} ($example)"))
                        content.put(JSONObject().put("type", "image").put("mimeType", "image/png")
                            .put("data", image.getString("png")))
                    }
                    JSONObject().put("content", content)
                } else json(result)
            }
            "theme_list" -> json(JSONObject().apply {
                put("mode", ThemeManager.mode().lowercase())
                put("light_side", ThemeManager.lightId); put("dark_side", ThemeManager.darkId); put("on_screen", ThemeManager.current.id)
                put("themes", JSONArray().apply { ThemeManager.all().forEach { put(themeJson(it)) } })
            })
            "theme_get" -> {
                val t = target(args) ?: return error("No theme \"${args.optString("id")}\". Use theme_list.")
                val colors = ThemeManager.resolvedColors(t)
                json(themeJson(t).apply {
                    put("colors", JSONObject().apply { colors.forEach { (k, v) -> put(k, ThemeTokens.hex(v)) } })
                    put("readability", JSONArray(ThemeTokens.check(colors).ifEmpty { listOf("ok") }))
                })
            }
            "theme_wallpapers" -> json(JSONObject().apply {
                put("wallpapers", JSONArray().apply {
                    drawnWallpapers().forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("suits", if (it.dark) "dark" else "light").put("about", it.about)) }
                })
                put("app_setting", when (ChatWallpaper.mode) {
                    ChatWallpaper.Mode.THEME -> "theme's own wallpaper (shown)"
                    ChatWallpaper.Mode.NONE -> "none (no wallpaper shows; the user can pick Theme's in Settings → Themes)"
                    ChatWallpaper.Mode.PICTURE -> "the user's own picture (themes' wallpapers don't show)"
                })
                put("note", "Give a theme one with wallpaper=<id>, or its own picture with wallpaper_image (theme_create / theme_update). Built-in themes keep theirs; theme_duplicate keeps it too.")
            })
            "theme_tokens" -> json(JSONObject().apply {
                put("seeds", JSONArray(ThemeTokens.seeds))
                put("tokens", JSONArray().apply {
                    ThemeTokens.all.forEach { put(JSONObject().put("key", it.key).put("group", it.group).put("used_for", it.about)) }
                })
                put("note", "Give the seeds when creating; the rest (containers, on_* text colors, outlines, surface levels) is worked out unless you set them.")
            })
            "theme_palette" -> {
                val source = args.optString("source").trim().lowercase().ifBlank { ThemePalette.SOURCE_THEME }
                when (source) {
                    ThemePalette.SOURCE_THEME, "existing_theme", "existing" -> {
                        val t = target(args) ?: return error("No theme \"${args.optString("id")}\". Use theme_list.")
                        json(ThemePalette.fromTheme(t))
                    }
                    ThemePalette.SOURCE_USER_WALLPAPER, "wallpaper", "picture", "user" -> {
                        when (val result = ThemePalette.fromUserWallpaper()) {
                            is ThemePalette.WallpaperResult.Ok -> json(result.palette)
                            is ThemePalette.WallpaperResult.Unavailable -> error(result.reason)
                        }
                    }
                    ThemePalette.SOURCE_THEME_WALLPAPER, "wallpaper_theme", "theme_picture" -> {
                        val t = target(args) ?: return error("No theme \"${args.optString("id")}\". Use theme_list.")
                        when (val result = ThemePalette.fromThemeWallpaper(t)) {
                            is ThemePalette.WallpaperResult.Ok -> json(result.palette)
                            is ThemePalette.WallpaperResult.Unavailable -> error(result.reason)
                        }
                    }
                    else -> error("source must be \"theme\", \"user_wallpaper\" or \"theme_wallpaper\"")
                }
            }
            "theme_apply" -> {
                val t = target(args) ?: return error("No theme \"${args.optString("id")}\". Use theme_list.")
                val mode = ThemeManager.select(t)
                text("Using ${t.name} for the ${if (t.dark) "dark" else "light"} side" + (mode?.let { ", and switched the app to ${it.lowercase()} mode" } ?: "") + ".")
            }
            "theme_set_mode" -> {
                val m = when (args.optString("mode").lowercase()) { "light" -> "LIGHT"; "dark" -> "DARK"; "system", "auto" -> "SYSTEM"; else -> return error("Use system, light or dark.") }
                ThemeManager.setMode(m)
                text("Theme mode is now ${m.lowercase()}.")
            }
            "theme_create" -> {
                val nm = args.optString("name").trim().ifBlank { return error("name is required") }
                if (!args.has("dark")) return error("Say whether it is a dark theme (dark=true) or a light one (dark=false).")
                val dark = args.optBoolean("dark")
                val problems = ArrayList<String>()
                val colors = colorsOf(args, problems)
                val appearance = appearanceOf(args, null, problems)
                if (problems.isNotEmpty()) return error(problems.joinToString())
                val base = args.optString("base").trim().ifBlank { null }?.let { ThemeManager.find(it) ?: return error("No base theme \"$it\".") }
                    ?: BuiltInThemes.default(dark)
                if (base.dark != dark) problems += "base ${base.name} is a ${if (base.dark) "dark" else "light"} theme; its colors were still used where you gave none"
                val saved = ThemeManager.saveCustom(AppTheme(id = "", name = nm.take(40), dark = dark, about = args.optString("about").take(200), base = base.id, colors = colors, appearance = appearance))
                val t = withWallpaper(saved, args, problems)
                val apply = args.optBoolean("apply", true)
                val mode = if (apply) ThemeManager.select(t) else null
                report(t, problems, mode, apply)
            }
            "theme_update" -> {
                val t = target(args) ?: return error("No theme \"${args.optString("id")}\".")
                if (t.builtIn) return error("${t.name} is built in and cannot be changed. Use theme_duplicate, then update the copy.")
                val problems = ArrayList<String>()
                val changes = colorsOf(args, problems)
                val appearance = appearanceOf(args, t.appearance, problems)
                if (problems.isNotEmpty()) return error(problems.joinToString())
                val remove = args.optJSONArray("remove")?.let { a -> (0 until a.length()).map { a.optString(it).trim().lowercase() } }.orEmpty()
                val updated = withWallpaper(ThemeManager.saveCustom(t.copy(
                    name = args.optString("name").trim().ifBlank { t.name }.take(40),
                    about = if (args.has("about")) args.optString("about").take(200) else t.about,
                    colors = (t.colors - remove.toSet()) + changes,
                    appearance = appearance
                )), args, problems)
                val apply = args.optBoolean("apply") || ThemeManager.current.id == updated.id
                val mode = if (args.optBoolean("apply")) ThemeManager.select(updated) else null
                report(updated, problems, mode, apply)
            }
            "theme_duplicate" -> {
                val t = target(args) ?: return error("No theme \"${args.optString("id")}\".")
                val nm = args.optString("name").trim().ifBlank { "${t.name} copy" }
                // the copy keeps every resolved color, so it looks the same even if the original changes later
                // the copy keeps the wallpaper: a built-in theme's drawn one by id, a custom theme's picture copied
                val wallpaper = when {
                    t.wallpaper == AppTheme.WALLPAPER_IMAGE -> AppTheme.WALLPAPER_IMAGE
                    t.wallpaper != null -> t.wallpaper
                    t.builtIn && themeHasArt(t.id) -> AppTheme.WALLPAPER_ART + t.id
                    else -> null
                }
                var copy = ThemeManager.saveCustom(AppTheme(id = "", name = nm.take(40), dark = t.dark, about = t.about, base = t.id,
                    colors = ThemeManager.resolvedColors(t).filterKeys { it in ThemeTokens.keys }, wallpaper = wallpaper, wallpaperFade = t.wallpaperFade,
                    appearance = t.appearance))
                if (wallpaper == AppTheme.WALLPAPER_IMAGE && !ChatWallpaper.copyThemeImage(t.id, copy.id)) {
                    copy = ThemeManager.saveCustom(copy.copy(wallpaper = null))
                }
                json(themeJson(copy).put("note", "Edit it with theme_update."))
            }
            "theme_delete" -> {
                val t = ThemeManager.find(args.optString("id")) ?: return error("No theme \"${args.optString("id")}\".")
                if (t.builtIn) return error("Built-in themes cannot be deleted.")
                ThemeManager.deleteCustom(t.id)
                text("Deleted ${t.name}.")
            }
            "theme_export" -> {
                val t = target(args) ?: return error("No theme \"${args.optString("id")}\".")
                val drawn = when {
                    t.wallpaper?.startsWith(AppTheme.WALLPAPER_ART) == true -> t.wallpaper
                    t.builtIn && themeHasArt(t.id) -> AppTheme.WALLPAPER_ART + t.id
                    else -> null
                }
                val o = ThemeManager.toJson(t.copy(colors = ThemeManager.resolvedColors(t).filterKeys { it in ThemeTokens.keys }, base = null, wallpaper = drawn))
                if (t.wallpaper == AppTheme.WALLPAPER_IMAGE) o.put("note", "The theme's own wallpaper picture is not part of the JSON; give it again with theme_update wallpaper_image after importing.")
                text(o.toString(2))
            }
            "theme_import" -> {
                val o = runCatching { JSONObject(args.optString("json")) }.getOrNull() ?: return error("json is not valid JSON.")
                val t = ThemeManager.fromJson(o) ?: return error("The JSON needs at least a name and colors.")
                // a picture is never part of the JSON: only a drawn wallpaper comes along
                val saved = ThemeManager.saveCustom(t.copy(id = ThemeManager.newId(t.name), wallpaper = t.wallpaper?.takeIf { it != AppTheme.WALLPAPER_IMAGE }))
                val mode = if (args.optBoolean("apply")) ThemeManager.select(saved) else null
                report(saved, emptyList(), mode, args.optBoolean("apply"))
            }
            else -> error("Unknown tool $name")
        }
    } catch (e: Exception) {
        error("$name failed: ${e.message ?: e.javaClass.simpleName}")
    }
    }
}
