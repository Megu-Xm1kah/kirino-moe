package ai.antigem.theme

import ai.antigem.ui.drawer.FocusTarget
import ai.antigem.ui.drawer.sharedPanels
import org.json.JSONArray
import org.json.JSONObject
import kotlin.random.Random

private fun jsonValue(value: Any?): Any? = when (value) {
    null, JSONObject.NULL -> null
    is JSONObject -> jsonToMap(value)
    is JSONArray -> List(value.length()) { jsonValue(value.opt(it)) }
    else -> value
}

private fun jsonToMap(obj: JSONObject): Map<String, Any?> {
    val out = LinkedHashMap<String, Any?>()
    val keys = obj.keys()
    while (keys.hasNext()) {
        val k = keys.next()
        out[k] = jsonValue(obj.opt(k))
    }
    return out
}

internal fun parseRenderTargets(args: JSONObject): List<StudioPreview.Target> =
    parseRenderTargets(jsonToMap(args))

internal fun parseRenderTargets(args: Map<String, Any?>): List<StudioPreview.Target> {
    fun target(value: Any?): StudioPreview.Target {
        require(value is String) { "Expected a scene name" }
        if (value.equals("grid", true)) return StudioPreview.Target.Grid
        return StudioPreview.Target.Single(requireNotNull(PreviewScene.parse(value)) { "Unknown view: $value" })
    }
    if (args.containsKey("views")) {
        val views = requireNotNull(args["views"] as? List<*>) { "views must be an array" }
        require(views.size in 1..6) { "Expected 1 to 6 views" }
        return views.map { target(it) }
    }
    return listOf(target(args["scene"] ?: args["surface"] ?: "chat"))
}

internal fun parseChatScenario(args: JSONObject): ChatPreviewScenario =
    parseChatScenario(jsonToMap(args))

internal fun parseChatScenario(args: Map<String, Any?>): ChatPreviewScenario {
    if (!args.containsKey("chat_example")) return ChatPreviewScenario.RICH
    return requireNotNull(ChatPreviewScenario.parse(args["chat_example"] as? String)) {
        "Invalid chat_example. Choose rich, thinking, tools, code or conversation"
    }
}

internal fun parseFocusOverride(args: JSONObject): PreviewFocusOverride? =
    parseFocusOverride(jsonToMap(args))

internal fun parseFocusOverride(args: Map<String, Any?>): PreviewFocusOverride? {
    val rawFocus = args["focus_override"] ?: return null
    val focus = requireNotNull(rawFocus as? Map<*, *>) { "Expected a focus_override object" }
    focus.keys.forEach { require(it in listOf("radius", "dim", "tint")) { "Unknown focus_override key: $it" } }
    fun field(key: String, max: Int): Int? {
        val raw = focus[key] ?: return null
        val number = raw as? Number
        val value = number?.toInt()?.takeIf { number.toDouble() == it.toDouble() }
        require(value != null && value in 0..max) { "$key must be an integer in 0..$max" }
        return value
    }
    return PreviewFocusOverride(field("radius", 32), field("dim", 80), field("tint", 2))
}

internal object ThemeStudioMcp {
    val operations = linkedMapOf(
        "theme_drawer" to "Read or update app-wide History or Core layout and opening gestures.",
        "theme_companion" to "Read or patch Gemini-chan card and focus settings. App-wide, saved immediately.",
        "theme_schema" to "Read patch schema, particle limits, colors and inheritance rules.",
        "theme_inspect" to "Raw state, revision, resolved colors, surface and component values.",
        "theme_resolve" to "Inspect inherited and local fields on each surface.",
        "theme_audit" to "Check contrast and approximate ambient workload.",
        "theme_validate" to "Validate patch without changes.",
        "theme_diff" to "Compare proposed patch or other theme ID against id.",
        "theme_patch" to "Strictly patch a custom theme. No implicit side switch. Optional revision guard.",
        "theme_snapshot" to "Keep a process-local restore point for a custom theme (last 12, excludes picture bytes).",
        "theme_restore" to "Restore snapshot token to its original custom theme.",
        "theme_effect_list" to "List primitives and a complete example.",
        "theme_effect_create" to "Install procedural layers on a custom theme surface.",
        "theme_recipe" to "Apply a built-in particle recipe to a custom theme surface.",
        "theme_randomize" to "Generate deterministic layers from seed on a custom theme surface.",
        "theme_preview" to "Open an interactive scene or grid on device for up to 30 seconds. Switch scenes and chat_example without saving.",
        "theme_render" to "Silently capture a scene or grid offscreen as PNG without personal wallpaper. Supply views for 1–6 ordered captures and chat_example for sample content.",
        "theme_focus" to "Read app-wide focus or update a target with patch {radius, dim, tint}. Null inherits on non-global targets."
    )
    private val snapshots = linkedMapOf<String, AppTheme>()
    private fun checkpoint(t: AppTheme): String {
        val token = java.util.UUID.randomUUID().toString()
        snapshots[token] = t
        if (snapshots.size > 12) snapshots.remove(snapshots.keys.first())
        return token
    }
    private fun revision(t: AppTheme) = java.util.UUID.nameUUIDFromBytes(ThemeManager.toJson(t).toString().toByteArray()).toString()

    fun describe(t: AppTheme): JSONObject {
        val raw = ThemeManager.toJson(t)
        val a = t.appearance ?: ThemeAppearance()
        val colors = ThemeManager.resolvedColors(t)
        return JSONObject().put("raw", raw).put("revision", revision(t)).put("builtIn", t.builtIn)
            .put("colors", JSONObject(colors.mapValues { ThemeTokens.hex(it.value) }))
            .put("contrastWarnings", JSONArray(ThemeTokens.check(colors)))
            .put("surfaces", JSONObject().apply {
                for (surface in SurfaceKind.values()) {
                    val key = surface.name.lowercase()
                    val effective = SurfaceWallpaper.styleOf(t, surface)?.toJson() ?: JSONObject()
                    val local = raw.optJSONObject("appearance")?.optJSONObject(key)
                    val params = AmbientEffects.paramsOf(t, surface)
                    val count = when (params?.effect) {
                        null -> 0
                        "procedural" -> (params.layers ?: ParticleLayer.defaults).sumOf { it.particles(params.density) }
                        else -> AmbientEffects.sceneFor(params.effect, params.density).motes.size
                    }
                    put(key, JSONObject().put("effective", effective).put("estimatedMotes", count)
                        .put("sources", JSONObject().apply {
                            effective.keys().forEach { put(it, if (local?.has(it) == true) key else "global") }
                        }))
                }
            })
            .put("components", JSONObject().apply { COMPONENT_KEYS.forEach { put(it, a.componentStyle(it).toJson()) } })
    }

    private fun difference(before: JSONObject, after: JSONObject, prefix: String = "", out: JSONArray = JSONArray()): JSONArray {
        for (k in (before.keys().asSequence().toSet() + after.keys().asSequence().toSet())) {
            val x = before.opt(k)
            val y = after.opt(k)
            if (x is JSONObject && y is JSONObject) difference(x, y, "$prefix$k.", out)
            else if (x?.toString() != y?.toString()) out.put(JSONObject().put("path", prefix + k)
                .put("from", x ?: JSONObject.NULL).put("to", y ?: JSONObject.NULL))
        }
        return out
    }

    private fun focus(args: JSONObject): JSONObject {
        val options = sharedPanels(requireNotNull(ThemeManager.application()))
        val target = FocusTarget.values().firstOrNull { it.name.equals(args.optString("target","global"), true) }
            ?: error("Unknown focus target")
        if (args.has("patch")) {
            require(target != FocusTarget.Core || !options.linked) { "Linked drawers: edit history instead" }
            val patch = args.getJSONObject("patch")
            val old = options.resolved(target)
            var mask = if (target == FocusTarget.Global) 7 else options.mask(target)
            patch.keys().forEach { require(it in listOf("radius","dim","tint")) { "Unknown focus field $it" } }
            fun field(key: String, max: Int, bit: Int, prior: Int): Int {
                if (!patch.has(key)) return prior
                if (patch.isNull(key)) {
                    require(target != FocusTarget.Global) { "Global has no parent" }
                    mask = mask and bit.inv()
                    return prior
                }
                val number = patch.get(key) as? Number ?: error("$key must be numeric")
                val v = number.toInt()
                require(v in 0..max && number.toDouble() == v.toDouble()) { "$key must be an integer 0..$max" }
                mask = mask or bit
                return v
            }
            val next = old.copy(radius = field("radius",32,1,old.radius), dim = field("dim",80,2,old.dim),
                tint = field("tint",2,4,old.tint))
            options.update(target, next, mask)
        }
        return JSONObject().put("linked",options.linked).put("eco",options.eco).put("targets",JSONObject().apply {
            FocusTarget.values().forEach { id ->
                val v = options.resolved(id)
                put(id.name.lowercase(),JSONObject().put("radius",v.radius).put("dim",v.dim).put("tint",v.tint)
                    .put("overrideMask",if (id == FocusTarget.Global) 7 else options.mask(id)))
            }
        })
    }

    private fun companionSettings(args: JSONObject): JSONObject {
        val context = requireNotNull(ThemeManager.application())
        val prefs = ai.antigem.companion.mascot.MascotPreferences
        val original = prefs.read(context)
        val patch = if (args.has("patch")) args.getJSONObject("patch") else JSONObject()
        val allowed = setOf("inheritFocus","focusDim","cardOpacity","cardBlurDp","cardCornerDp","cardHeightFraction",
            "blurOverlayBackground","overlayBackgroundBlurDp","cardTintHex","featherDp","cardStyle")
        patch.keys().forEach { require(it in allowed) { "Unknown companion field $it" } }
        fun number(key: String, old: Float, min: Float, max: Float): Float {
            if (!patch.has(key)) return old
            val v = (patch.get(key) as? Number)?.toFloat() ?: error("$key must be numeric")
            require(v in min..max) { "$key outside $min..$max" }
            return v
        }
        fun flag(key: String, old: Boolean) = if (!patch.has(key)) old else
            (patch.get(key) as? Boolean ?: error("$key must be boolean"))
        val color = patch.optString("cardTintHex",original.cardTintHex)
        require(color.isEmpty() || SurfaceStyle.normalizeTintColor(color) != null) { "Expected #RRGGBB" }
        val next = original.copy(
            featherDp = number("featherDp",original.featherDp,0f,28f),
            cardStyle = ai.antigem.companion.mascot.CompanionCardStyle.values().firstOrNull {
                it.id == patch.optString("cardStyle",original.cardStyle.id)
            } ?: error("Invalid card style"),
            inheritFocus = flag("inheritFocus",original.inheritFocus),
            blurOverlayBackground = flag("blurOverlayBackground",original.blurOverlayBackground),
            overlayBackgroundBlurDp = number("overlayBackgroundBlurDp",original.overlayBackgroundBlurDp,0f,32f),
            focusDim = number("focusDim",original.focusDim,0f,.8f),
            cardOpacity = number("cardOpacity",original.cardOpacity,.45f,1f),
            cardBlurDp = number("cardBlurDp",original.cardBlurDp,0f,28f),
            cardCornerDp = number("cardCornerDp",original.cardCornerDp,12f,36f),
            cardHeightFraction = number("cardHeightFraction",original.cardHeightFraction,.42f,.85f),
            cardTintHex = color)
        if (next != original) prefs.update(context,next)
        return JSONObject().put("inheritFocus",next.inheritFocus).put("focusDim",next.focusDim)
            .put("featherDp",next.featherDp).put("cardStyle",next.cardStyle.id)
            .put("cardOpacity",next.cardOpacity).put("cardBlurDp",next.cardBlurDp).put("cardTintHex",next.cardTintHex)
            .put("cardCornerDp",next.cardCornerDp).put("cardHeightFraction",next.cardHeightFraction)
            .put("blurOverlayBackground",next.blurOverlayBackground).put("overlayBackgroundBlurDp",next.overlayBackgroundBlurDp)
    }

    private fun drawer(args: JSONObject): JSONObject {
        val p = sharedPanels(requireNotNull(ThemeManager.application()))
        val left = when (args.getString("target")) {
            "history" -> true
            "core" -> false
            else -> error("Unknown drawer")
        }
        val target = if (left) FocusTarget.History else FocusTarget.Core
        val patch = if (args.has("patch")) args.getJSONObject("patch") else JSONObject()
        patch.keys().forEach { require(it in listOf("mode","height","bias","width","gesture")) { "Invalid drawer field $it" } }
        val current = if (left) p.history else p.core
        val zone = if (left) p.historyZone else p.coreZone
        val mode = ai.antigem.ui.drawer.PanelMode.values().firstOrNull {
            it.name.equals(patch.optString("mode",current.name),true)
        } ?: error("Invalid mode")
        val swipe = ai.antigem.ui.drawer.SwipeZone.values().firstOrNull {
            it.name.equals(patch.optString("gesture",zone.name),true)
        } ?: error("Invalid gesture")
        fun num(key: String, prior: Float, low: Float, high: Float): Float {
            if (!patch.has(key)) return prior
            val v = (patch.get(key) as? Number)?.toFloat() ?: error("$key must be numeric")
            require(v in low..high) { "$key outside $low..$high" }
            return v
        }
        val height = num("height", if (left) p.historyHeight else p.coreHeight, .72f, .96f)
        val bias = num("bias", if (left) p.historyBias else p.coreBias, -1f, 1f)
        val width = num("width",p.resolved(target).width.toFloat(),68f,92f)
        require(width == width.toInt().toFloat()) { "width must be an integer" }
        if (patch.keys().asSequence().any { it != "gesture" }) {
            require(left || !p.linked) { "Edit History while drawers are linked" }
            p.choose(left,mode)
            p.position(left,height,bias)
            p.update(target,p.resolved(target).copy(width = width.toInt()),p.mask(target))
        }
        if (swipe != zone) p.gesture(left,swipe)
        return JSONObject().put("linked",p.linked).put("width",width).put("height",height)
            .put("bias",bias).put("mode",mode.name).put("gesture",swipe.name)
    }

    suspend fun execute(name: String, args: JSONObject): JSONObject {
        if (name == "theme_drawer") return drawer(args)
        if (name == "theme_companion") return companionSettings(args)
        if (name == "theme_focus") return focus(args)
        val t = ThemeMcp.target(args) ?: error("Theme not found")
        if (name in listOf("theme_inspect","theme_resolve","theme_audit")) return describe(t)
        if (args.has("revision")) require(args.getString("revision") == revision(t)) { "Stale theme revision" }
        val dry = name in listOf("theme_validate","theme_diff","theme_preview","theme_render")
        if (!dry && args.has("id")) require(args.getString("id") == t.id) { "Use the exact theme id" }
        if (name == "theme_patch") require(args.has("patch")) { "Missing patch" }
        require(dry || !t.builtIn) { "Duplicate the built-in theme first" }
        if (name == "theme_snapshot") return JSONObject().put("snapshot",checkpoint(t))
        val surface = args.optString("surface","chat")
        if (name != "theme_preview" && name != "theme_render")
            require(surface in listOf("global","chat","sidebar","terminal")) { "Invalid surface" }
        val patch = when (name) {
            "theme_effect_create","theme_randomize","theme_recipe" -> {
                val layers = when (name) {
                    "theme_effect_create" -> ParticleLayer.parse(args.getJSONArray("layers"))
                    "theme_randomize" -> {
                        val random = Random(args.getInt("seed"))
                        List(2) { ParticleLayer(ParticleLayer.shapes.random(random), ParticleLayer.motions.random(random),
                            seed = random.nextInt(65536), angle = random.nextFloat()*360, glow = random.nextFloat()) }
                    }
                    else -> when (args.getString("recipe")) {
                        "rain" -> ParticleLayer.defaults
                        "halo" -> listOf(ParticleLayer("ring","orbit",12, radius = 5f, glow = .6f))
                        "prism" -> listOf(ParticleLayer("diamond","pulse",28,tint="#AA88FF"), ParticleLayer("orb","float",seed=31,tint="#41DCEA"))
                        else -> error("Unknown recipe")
                    }
                }
                JSONObject().put("appearance", JSONObject().put(surface, JSONObject().put("ambient","procedural")
                    .put("ambientEnabled",true).put("layers",JSONArray(layers.map { it.json() }))))
            }
            else -> if (args.has("patch")) args.getJSONObject("patch") else JSONObject()
        }
        val next = when {
            name == "theme_restore" -> requireNotNull(snapshots[args.getString("snapshot")]) { "Snapshot expired" }
                .also { require(it.id == t.id) { "Snapshot belongs to another theme" } }
            name == "theme_diff" && args.has("other") -> requireNotNull(ThemeManager.find(args.getString("other")))
            else -> candidate(t, patch)
        }
        if (name == "theme_preview" || name == "theme_render") {
            require(name == "theme_render" || !args.has("views")) { "views requires theme_render" }
            return StudioPreview.open(next, parseRenderTargets(args), name == "theme_render",
                parseChatScenario(args), parseFocusOverride(args))
        }
        val changes = difference(ThemeManager.toJson(t), ThemeManager.toJson(next))
        val result = JSONObject().put("changes",changes).put("revision",revision(next)).put("saved",false)
            .put("warnings", JSONArray(ThemeTokens.check(ThemeManager.resolvedColors(next))))
        if (!dry && changes.length() > 0) {
            result.put("undo",checkpoint(t))
            ThemeManager.saveCustom(next)
            result.put("saved",true)
        }
        return result
    }

    private fun candidate(t: AppTheme, patch: JSONObject): AppTheme {
        patch.keys().forEach { require(it in listOf("colors","appearance","name","about","remove","wallpaper","wallpaper_fade")) { "Unknown patch field $it" } }
        val issues = mutableListOf<String>()
        val changes = if (patch.has("colors")) {
            patch.getJSONObject("colors")
            ThemeMcp.colorsOf(patch,issues)
        } else emptyMap()
        val appearance = ThemeMcp.appearanceOf(patch,t.appearance,issues)
        val remove = if (patch.has("remove")) patch.getJSONArray("remove").let { a ->
            List(a.length()) { a.getString(it).also { key -> require(key in ThemeTokens.keys) { "Unknown token $key" } } }
        } else emptyList()
        require(issues.isEmpty()) { issues.joinToString() }
        fun text(key: String, fallback: String, limit: Int): String {
            if (!patch.has(key)) return fallback
            val v = patch.get(key) as? String ?: error("$key must be text")
            require(v.length <= limit && (key != "name" || v.isNotBlank())) { "Invalid $key" }
            return v
        }
        val wallpaper = if (!patch.has("wallpaper")) t.wallpaper else if (patch.isNull("wallpaper")) null else {
            val id = patch.getString("wallpaper").removePrefix(AppTheme.WALLPAPER_ART)
            when {
                id == "none" -> null
                themeHasArt(id) -> AppTheme.WALLPAPER_ART + id
                else -> error("Use a built-in wallpaper id or none")
            }
        }
        val fade = if (!patch.has("wallpaper_fade")) t.wallpaperFade else if (patch.isNull("wallpaper_fade")) null
            else (patch.get("wallpaper_fade") as? Number)?.toFloat()?.takeIf { it in 0f..0.95f }
                ?: error("wallpaper_fade outside 0..0.95")
        return t.copy(colors = (t.colors - remove.toSet()) + changes, appearance = appearance,
            wallpaper = wallpaper, wallpaperFade = fade,
            name = text("name",t.name,40), about = text("about",t.about,200))
    }
}
