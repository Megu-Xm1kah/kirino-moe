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
        "theme's text to stay readable; calm pictures with their busy part at the top or bottom work best, and match the theme's colors to the picture."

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

    fun tools(): JSONArray = JSONArray().apply {
        put(tool("theme_list", "Every theme (built-in and custom), light or dark, and which one is used for each side and on screen now."))
        put(tool("theme_get", "All colors of one theme (as hex), plus its readability check.", emptyList(), idProp))
        put(tool("theme_tokens", "Every color token a theme can set, what it is used for, and which ones are the seeds to give when creating a theme."))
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
            wallpaperProp, wallpaperImageProp, wallpaperFadeProp,
            "apply" to prop("boolean", "Use it right away (default true)")))
        put(tool("theme_update", "Change colors, name or description of a custom theme (only the given colors change; dependent ones are worked out again).",
            listOf("id"), idProp, colorsProp,
            "name" to prop("string", "New name"), "about" to prop("string", "New description"),
            "remove" to prop("array", "Tokens to reset to the base theme's value"),
            wallpaperProp, wallpaperImageProp, wallpaperFadeProp,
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

    private fun target(args: JSONObject): AppTheme? = args.optString("id").trim().ifBlank { null }?.let { ThemeManager.find(it) } ?: ThemeManager.current

    private fun themeJson(t: AppTheme) = JSONObject().apply {
        put("id", t.id); put("name", t.name); put("dark", t.dark); put("built_in", t.builtIn)
        when {
            t.wallpaper == AppTheme.WALLPAPER_IMAGE -> put("wallpaper", "its own picture")
            t.wallpaper?.startsWith(AppTheme.WALLPAPER_ART) == true -> put("wallpaper", t.wallpaper.removePrefix(AppTheme.WALLPAPER_ART))
            t.builtIn && themeHasArt(t.id) -> put("wallpaper", t.id)
        }
        t.wallpaperFade?.let { put("wallpaper_fade", it.toDouble()) }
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
    private fun colorsOf(args: JSONObject, problems: MutableList<String>): Map<String, Long> {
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

    suspend fun call(name: String, args: JSONObject): JSONObject = try {
        when (name) {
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
                val base = args.optString("base").trim().ifBlank { null }?.let { ThemeManager.find(it) ?: return error("No base theme \"$it\".") }
                    ?: BuiltInThemes.default(dark)
                if (base.dark != dark) problems += "base ${base.name} is a ${if (base.dark) "dark" else "light"} theme; its colors were still used where you gave none"
                val saved = ThemeManager.saveCustom(AppTheme(id = "", name = nm.take(40), dark = dark, about = args.optString("about").take(200), base = base.id, colors = colors))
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
                val remove = args.optJSONArray("remove")?.let { a -> (0 until a.length()).map { a.optString(it).trim().lowercase() } }.orEmpty()
                val updated = withWallpaper(ThemeManager.saveCustom(t.copy(
                    name = args.optString("name").trim().ifBlank { t.name }.take(40),
                    about = if (args.has("about")) args.optString("about").take(200) else t.about,
                    colors = (t.colors - remove.toSet()) + changes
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
                    colors = ThemeManager.resolvedColors(t).filterKeys { it in ThemeTokens.keys }, wallpaper = wallpaper, wallpaperFade = t.wallpaperFade))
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
