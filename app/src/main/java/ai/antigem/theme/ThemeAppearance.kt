package ai.antigem.theme

import org.json.JSONObject

/**
 * How one surface (chat, sidebar or terminal) looks on top of a theme: its wallpaper, materials and ambient effect.
 *
 * Every field is optional and null by default: null inherits what the app does today (the theme's shared wallpaper,
 * flat fade, no zoom or offsets, no extra vignette, no material changes, no ambient effect), so a theme with no
 * appearance looks exactly as before. Values are bounded: fade/opacity/vignette 0..1, zoom 1..4, offsetX/offsetY
 * -1..1, blurDp 0..32, borderDp 0..4, cornerDp 0..48, wallpaperBlurDp 0..32, brightness 0..2, saturation 0..2,
 * dim 0..1, borderOpacity 0..1, tintOpacity 0..1; borderMode is one of [SurfaceStyle.BORDER_MODES] (null means
 * adaptive) and borderColor/borderEndColor/tintColor are #RRGGBB; ambient is one of [SurfaceStyle.AMBIENTS].
 */
data class SurfaceStyle(
    /**
     * The surface's wallpaper: "art:<id>" (a drawn built-in wallpaper, see [themeHasArt]),
     * [AppTheme.WALLPAPER_IMAGE] (the theme's own picture) or [WALLPAPER_NONE] (explicitly off; the renderer handles
     * it). Null clears the override and inherits the theme's normal wallpaper.
     */
    val wallpaper: String? = null,
    /** How much the theme's background covers the surface's wallpaper, 0..1. */
    val fade: Float? = null,
    /** Scale of the surface's wallpaper, 1..4 (1 = fitted). */
    val zoom: Float? = null,
    /**
     * Horizontal focus across the crop left over after [zoom], -1 (left) .. 1 (right). Normalized across the
     * available crop; 0 centers.
     */
    val offsetX: Float? = null,
    /**
     * Vertical focus across the crop left over after [zoom], -1 (top) .. 1 (bottom). Normalized across the
     * available crop; 0 centers.
     */
    val offsetY: Float? = null,
    /** Extra darkening toward the edges, 0..1. */
    val vignette: Float? = null,
    /** Opacity of this surface's material, 0..1. Null keeps the theme's default. */
    val opacity: Float? = null,
    /** Backdrop blur of this surface's material in dp, 0..32. Null keeps the theme's default. */
    val blurDp: Float? = null,
    /**
     * Tri-state blur switch: true forces blur on (using [blurDp], or 12 dp when null), false disables blur for this
     * surface/component, null inherits the theme's default behavior.
     */
    val blurEnabled: Boolean? = null,
    /** Blur of this surface's wallpaper in dp, 0..32. Null clears it and inherits the theme's normal wallpaper. */
    val wallpaperBlurDp: Float? = null,
    /** Brightness of this surface's wallpaper, 0..2 (1 = unchanged). Null clears it and inherits the theme's normal wallpaper. */
    val brightness: Float? = null,
    /** Saturation of this surface's wallpaper, 0..2 (1 = unchanged). Null clears it and inherits the theme's normal wallpaper. */
    val saturation: Float? = null,
    /** Darkening of this surface's wallpaper, 0..1. Null clears it and inherits the theme's normal wallpaper. */
    val dim: Float? = null,
    /** Border width of this surface's material in dp, 0..4. Null keeps the theme's default. */
    val borderDp: Float? = null,
    /** Corner radius of this surface's material in dp, 0..48. Null keeps the theme's default. */
    val cornerDp: Float? = null,
    /**
     * Border style: one of [BORDER_MODES] ("none" explicitly turns it off; "adaptive" follows the surface). Null
     * clears the override and inherits the theme's default, which is adaptive.
     */
    val borderMode: String? = null,
    /** Border color as #RRGGBB. Null clears the override and inherits the theme's color. */
    val borderColor: String? = null,
    /** End color of a gradient border as #RRGGBB. Null clears the override and inherits the theme's color. */
    val borderEndColor: String? = null,
    /** Opacity of the border, 0..1. Null clears the override and inherits the theme's default. */
    val borderOpacity: Float? = null,
    /** Tint color as #RRGGBB. Null clears the override and inherits the theme's color. */
    val tintColor: String? = null,
    /** Opacity of the tint, 0..1. Null clears the override and inherits the theme's default. */
    val tintOpacity: Float? = null,
    /**
     * Ambient background effect: one of [AMBIENTS] ("none" explicitly turns it off; the renderer handles it). Null
     * clears the override and inherits the theme's default.
     */
    val ambient: String? = null,
    /**
     * Tri-state ambient effect switch: true allows the chosen ambient effect, false disables ambient effects for this
     * surface, null inherits the theme's default behavior.
     */
    val ambientEnabled: Boolean? = null,
    val ambientIntensity: Float? = null,
    val ambientDensity: Float? = null,
    val ambientSpeed: Float? = null,
    val ambientSize: Float? = null,
    val ambientColorMode: String? = null,
    val ambientDrift: Float? = null,
    val ambientAlpha: Float? = null,
    val layers: List<ParticleLayer>? = null,
) {
    /** Whether every field is null (inherits the theme's normal look). */
    fun isEmpty(): Boolean =
        wallpaper == null && fade == null && zoom == null && offsetX == null && offsetY == null && vignette == null &&
            opacity == null && blurDp == null && blurEnabled == null && wallpaperBlurDp == null && brightness == null &&
            saturation == null && dim == null && borderDp == null && cornerDp == null && borderMode == null && borderColor == null &&
            borderEndColor == null && borderOpacity == null && tintColor == null && tintOpacity == null && ambient == null &&
            ambientEnabled == null && ambientIntensity == null && ambientDensity == null &&
            ambientSpeed == null && ambientSize == null && ambientColorMode == null &&
            ambientDrift == null && ambientAlpha == null && layers == null

    /** This style with every numeric field inside its allowed range (non-finite numbers dropped) and a valid ambient. */
    fun bounded(): SurfaceStyle = copy(
        fade = fade?.takeIf { it.isFinite() }?.coerceIn(FADE_MIN, FADE_MAX),
        zoom = zoom?.takeIf { it.isFinite() }?.coerceIn(ZOOM_MIN, ZOOM_MAX),
        offsetX = offsetX?.takeIf { it.isFinite() }?.coerceIn(OFFSET_MIN, OFFSET_MAX),
        offsetY = offsetY?.takeIf { it.isFinite() }?.coerceIn(OFFSET_MIN, OFFSET_MAX),
        vignette = vignette?.takeIf { it.isFinite() }?.coerceIn(VIGNETTE_MIN, VIGNETTE_MAX),
        opacity = opacity?.takeIf { it.isFinite() }?.coerceIn(OPACITY_MIN, OPACITY_MAX),
        blurDp = blurDp?.takeIf { it.isFinite() }?.coerceIn(BLUR_DP_MIN, BLUR_DP_MAX),
        wallpaperBlurDp = wallpaperBlurDp?.takeIf { it.isFinite() }?.coerceIn(WALLPAPER_BLUR_DP_MIN, WALLPAPER_BLUR_DP_MAX),
        brightness = brightness?.takeIf { it.isFinite() }?.coerceIn(BRIGHTNESS_MIN, BRIGHTNESS_MAX),
        saturation = saturation?.takeIf { it.isFinite() }?.coerceIn(SATURATION_MIN, SATURATION_MAX),
        dim = dim?.takeIf { it.isFinite() }?.coerceIn(DIM_MIN, DIM_MAX),
        borderDp = borderDp?.takeIf { it.isFinite() }?.coerceIn(BORDER_DP_MIN, BORDER_DP_MAX),
        cornerDp = cornerDp?.takeIf { it.isFinite() }?.coerceIn(CORNER_DP_MIN, CORNER_DP_MAX),
        borderMode = borderMode?.let { normalizeBorderMode(it) },
        borderColor = borderColor?.let { normalizeBorderColor(it) },
        borderEndColor = borderEndColor?.let { normalizeBorderColor(it) },
        borderOpacity = borderOpacity?.takeIf { it.isFinite() }?.coerceIn(BORDER_OPACITY_MIN, BORDER_OPACITY_MAX),
        tintColor = tintColor?.let { normalizeTintColor(it) },
        tintOpacity = tintOpacity?.takeIf { it.isFinite() }?.coerceIn(TINT_OPACITY_MIN, TINT_OPACITY_MAX),
        ambient = ambient?.let { normalizeAmbient(it) },
        ambientIntensity = ambientIntensity?.takeIf { it.isFinite() }?.coerceIn(AMBIENT_INTENSITY_MIN, AMBIENT_INTENSITY_MAX),
        ambientDensity = ambientDensity?.takeIf { it.isFinite() }?.coerceIn(AMBIENT_DENSITY_MIN, AMBIENT_DENSITY_MAX),
        ambientSpeed = ambientSpeed?.takeIf { it.isFinite() }?.coerceIn(AMBIENT_SPEED_MIN, AMBIENT_SPEED_MAX),
        ambientSize = ambientSize?.takeIf { it.isFinite() }?.coerceIn(AMBIENT_SIZE_MIN, AMBIENT_SIZE_MAX),
        ambientDrift = ambientDrift?.takeIf { it.isFinite() }?.coerceIn(-1f, 1f),
        ambientAlpha = ambientAlpha?.takeIf { it.isFinite() }?.coerceIn(0f, 1f),
        ambientColorMode = ambientColorMode?.trim()?.lowercase()?.takeIf { it in AMBIENT_COLOR_MODES }
    )

    /**
     * Overlays every non-null field of [override] on top of this style. Used to cascade the global appearance layer
     * into each surface (and component) while explicit surface/component choices keep winning.
     */
    fun mergeWith(override: SurfaceStyle?): SurfaceStyle {
        if (override == null) return this
        return SurfaceStyle(
            wallpaper = override.wallpaper ?: wallpaper,
            fade = override.fade ?: fade,
            zoom = override.zoom ?: zoom,
            offsetX = override.offsetX ?: offsetX,
            offsetY = override.offsetY ?: offsetY,
            vignette = override.vignette ?: vignette,
            opacity = override.opacity ?: opacity,
            blurDp = override.blurDp ?: blurDp,
            blurEnabled = override.blurEnabled ?: blurEnabled,
            wallpaperBlurDp = override.wallpaperBlurDp ?: wallpaperBlurDp,
            brightness = override.brightness ?: brightness,
            saturation = override.saturation ?: saturation,
            dim = override.dim ?: dim,
            borderDp = override.borderDp ?: borderDp,
            cornerDp = override.cornerDp ?: cornerDp,
            borderMode = override.borderMode ?: borderMode,
            borderColor = override.borderColor ?: borderColor,
            borderEndColor = override.borderEndColor ?: borderEndColor,
            borderOpacity = override.borderOpacity ?: borderOpacity,
            tintColor = override.tintColor ?: tintColor,
            tintOpacity = override.tintOpacity ?: tintOpacity,
            ambient = override.ambient ?: ambient,
            ambientEnabled = override.ambientEnabled ?: ambientEnabled,
            ambientIntensity = override.ambientIntensity ?: ambientIntensity,
            ambientDensity = override.ambientDensity ?: ambientDensity,
            ambientSpeed = override.ambientSpeed ?: ambientSpeed,
            ambientSize = override.ambientSize ?: ambientSize,
            ambientDrift = override.ambientDrift ?: ambientDrift,
            layers = override.layers ?: layers,
            ambientAlpha = override.ambientAlpha ?: ambientAlpha,
            ambientColorMode = override.ambientColorMode ?: ambientColorMode,
        )
    }

    /** Only the fields that are set, under the same keys as this class's properties. */
    fun toJson(): JSONObject = JSONObject().apply {
        wallpaper?.let { put(KEY_WALLPAPER, it) }
        fade?.let { put(KEY_FADE, it.toDouble()) }
        zoom?.let { put(KEY_ZOOM, it.toDouble()) }
        offsetX?.let { put(KEY_OFFSET_X, it.toDouble()) }
        offsetY?.let { put(KEY_OFFSET_Y, it.toDouble()) }
        vignette?.let { put(KEY_VIGNETTE, it.toDouble()) }
        opacity?.let { put(KEY_OPACITY, it.toDouble()) }
        blurDp?.let { put(KEY_BLUR_DP, it.toDouble()) }
        blurEnabled?.let { put(KEY_BLUR_ENABLED, it) }
        wallpaperBlurDp?.let { put(KEY_WALLPAPER_BLUR_DP, it.toDouble()) }
        brightness?.let { put(KEY_BRIGHTNESS, it.toDouble()) }
        saturation?.let { put(KEY_SATURATION, it.toDouble()) }
        dim?.let { put(KEY_DIM, it.toDouble()) }
        borderDp?.let { put(KEY_BORDER_DP, it.toDouble()) }
        cornerDp?.let { put(KEY_CORNER_DP, it.toDouble()) }
        borderMode?.let { put(KEY_BORDER_MODE, it) }
        borderColor?.let { put(KEY_BORDER_COLOR, it) }
        borderEndColor?.let { put(KEY_BORDER_END_COLOR, it) }
        borderOpacity?.let { put(KEY_BORDER_OPACITY, it.toDouble()) }
        tintColor?.let { put(KEY_TINT_COLOR, it) }
        tintOpacity?.let { put(KEY_TINT_OPACITY, it.toDouble()) }
        ambient?.let { put(KEY_AMBIENT, it) }
        ambientEnabled?.let { put(KEY_AMBIENT_ENABLED, it) }
        ambientIntensity?.let { put(KEY_AMBIENT_INTENSITY, it) }
        ambientDensity?.let { put(KEY_AMBIENT_DENSITY, it) }
        ambientSpeed?.let { put(KEY_AMBIENT_SPEED, it) }
        ambientSize?.let { put(KEY_AMBIENT_SIZE, it) }
        ambientDrift?.let { put(KEY_AMBIENT_DRIFT, it) }
        layers?.let { put("layers", org.json.JSONArray(it.map { layer -> layer.json() })) }
        ambientAlpha?.let { put(KEY_AMBIENT_ALPHA, it) }
        ambientColorMode?.let { put(KEY_AMBIENT_COLOR_MODE, it) }
    }

    companion object {
        const val KEY_WALLPAPER = "wallpaper"
        const val KEY_FADE = "fade"
        const val KEY_ZOOM = "zoom"
        const val KEY_OFFSET_X = "offsetX"
        const val KEY_OFFSET_Y = "offsetY"
        const val KEY_VIGNETTE = "vignette"
        const val KEY_OPACITY = "opacity"
        const val KEY_BLUR_DP = "blurDp"
        const val KEY_BLUR_ENABLED = "blurEnabled"
        const val KEY_WALLPAPER_BLUR_DP = "wallpaperBlurDp"
        const val KEY_BRIGHTNESS = "brightness"
        const val KEY_SATURATION = "saturation"
        const val KEY_DIM = "dim"
        const val KEY_BORDER_DP = "borderDp"
        const val KEY_CORNER_DP = "cornerDp"
        const val KEY_BORDER_MODE = "borderMode"
        const val KEY_BORDER_COLOR = "borderColor"
        const val KEY_BORDER_END_COLOR = "borderEndColor"
        const val KEY_BORDER_OPACITY = "borderOpacity"
        const val KEY_TINT_COLOR = "tintColor"
        const val KEY_TINT_OPACITY = "tintOpacity"
        const val KEY_AMBIENT = "ambient"
        const val KEY_AMBIENT_ENABLED = "ambientEnabled"
        const val KEY_AMBIENT_INTENSITY = "ambientIntensity"
        const val KEY_AMBIENT_DENSITY = "ambientDensity"
        const val KEY_AMBIENT_SPEED = "ambientSpeed"
        const val KEY_AMBIENT_SIZE = "ambientSize"
        const val KEY_AMBIENT_DRIFT = "ambientDrift"
        const val KEY_AMBIENT_ALPHA = "ambientAlpha"
        const val KEY_AMBIENT_COLOR_MODE = "ambientColorMode"
        const val AMBIENT_INTENSITY_MIN = 0.2f
        const val AMBIENT_INTENSITY_MAX = 2.5f
        const val AMBIENT_DENSITY_MIN = 0.3f
        const val AMBIENT_DENSITY_MAX = 2.5f
        const val AMBIENT_SPEED_MIN = 0.25f
        const val AMBIENT_SPEED_MAX = 3f
        const val AMBIENT_SIZE_MIN = 0.5f
        const val AMBIENT_SIZE_MAX = 2.2f
        val AMBIENT_COLOR_MODES = listOf("theme", "accent", "mono", "duo", "rainbow")

        /** Explicitly no wallpaper on this surface; null instead clears the override and inherits the theme's. */
        const val WALLPAPER_NONE = "none"

        /** Every ambient effect a surface can choose; "none" explicitly turns it off. */
        const val AMBIENT_NONE = "none"
        val AMBIENTS = listOf(AMBIENT_NONE, "stars", "dust", "sparkles", "aurora", "fireflies", "rain", "grid", "snow", "petals", "bokeh", "comets",
            "ripples", "bubbles", "embers", "matrix", "waves", "orbits", "constellations", "confetti", "diamonds", "sonar", "procedural")

        const val FADE_MIN = 0f
        const val FADE_MAX = 1f
        const val ZOOM_MIN = 1f
        const val ZOOM_MAX = 4f
        const val OFFSET_MIN = -1f
        const val OFFSET_MAX = 1f
        const val VIGNETTE_MIN = 0f
        const val VIGNETTE_MAX = 1f
        const val OPACITY_MIN = 0f
        const val OPACITY_MAX = 1f
        const val BLUR_DP_MIN = 0f
        const val BLUR_DP_MAX = 32f
        const val WALLPAPER_BLUR_DP_MIN = 0f
        const val WALLPAPER_BLUR_DP_MAX = 32f
        const val BRIGHTNESS_MIN = 0f
        const val BRIGHTNESS_MAX = 2f
        const val SATURATION_MIN = 0f
        const val SATURATION_MAX = 2f
        const val DIM_MIN = 0f
        const val DIM_MAX = 1f
        const val BORDER_DP_MIN = 0f
        const val BORDER_DP_MAX = 4f
        const val CORNER_DP_MIN = 0f
        const val CORNER_DP_MAX = 48f
        const val BORDER_OPACITY_MIN = 0f
        const val BORDER_OPACITY_MAX = 1f
        const val TINT_OPACITY_MIN = 0f
        const val TINT_OPACITY_MAX = 1f

        /** Explicit border style tokens. Null mode means [BORDER_MODE_ADAPTIVE]. */
        const val BORDER_MODE_NONE = "none"
        const val BORDER_MODE_SEPARATOR = "separator"
        const val BORDER_MODE_OUTLINE = "outline"
        const val BORDER_MODE_INNER_GLOW = "inner_glow"
        const val BORDER_MODE_GRADIENT = "gradient"
        const val BORDER_MODE_ADAPTIVE = "adaptive"
        val BORDER_MODES = listOf(
            BORDER_MODE_NONE,
            BORDER_MODE_SEPARATOR,
            BORDER_MODE_OUTLINE,
            BORDER_MODE_INNER_GLOW,
            BORDER_MODE_GRADIENT,
            BORDER_MODE_ADAPTIVE
        )

        /** Older / alternative snake_case JSON key accepted when reading offsets. */
        private const val KEY_OFFSET_X_ALT = "offset_x"
        private const val KEY_OFFSET_Y_ALT = "offset_y"
        private const val KEY_WALLPAPER_BLUR_DP_ALT = "wallpaper_blur_dp"

        /**
         * A wallpaper reference in its stored form: "none" (explicitly off), "art:<id>" for a drawn wallpaper,
         * "image" for the theme's own picture, or null when it is not one of those.
         */
        fun normalizeWallpaper(value: String?): String? {
            val v = value?.trim().orEmpty()
            if (v.isEmpty()) return null
            if (v.equals(WALLPAPER_NONE, ignoreCase = true)) return WALLPAPER_NONE
            if (v.equals(AppTheme.WALLPAPER_IMAGE, ignoreCase = true)) return AppTheme.WALLPAPER_IMAGE
            val artId = if (v.startsWith(AppTheme.WALLPAPER_ART)) v.removePrefix(AppTheme.WALLPAPER_ART) else v
            return artId.takeIf { themeHasArt(it) }?.let { AppTheme.WALLPAPER_ART + it }
        }

        /**
         * An ambient value in its stored form: one of [AMBIENTS] (lowercase, "none" included), or null when it is
         * not one of those.
         */
        fun normalizeAmbient(value: String?): String? {
            val v = value?.trim()?.lowercase().orEmpty()
            return v.takeIf { it in AMBIENTS }
        }

        /**
         * A border mode in its stored form: one of [BORDER_MODES] (lowercase), or null when it is not one of those.
         * A null [SurfaceStyle.borderMode] means adaptive.
         */
        fun normalizeBorderMode(value: String?): String? {
            val v = value?.trim()?.lowercase().orEmpty()
            return v.takeIf { it in BORDER_MODES }
        }

        /** A border color in its stored form: #RRGGBB (uppercase), or null when it is not a valid color. */
        fun normalizeBorderColor(value: String?): String? {
            val v = value?.trim().orEmpty()
            if (!BORDER_COLOR_PATTERN.matches(v)) return null
            return v.uppercase()
        }

        /** A tint color in its stored form: #RRGGBB (uppercase), or null when it is not a valid color. */
        fun normalizeTintColor(value: String?): String? = normalizeBorderColor(value)

        private val BORDER_COLOR_PATTERN = Regex("^#[0-9A-Fa-f]{6}$")

        /** Reads a style from JSON, clamped to bounds; null when it has no field set. */
        fun fromJson(o: JSONObject?): SurfaceStyle? {
            if (o == null) return null
            val style = SurfaceStyle(
                wallpaper = if (o.has(KEY_WALLPAPER) && !o.isNull(KEY_WALLPAPER)) normalizeWallpaper(o.optString(KEY_WALLPAPER)) else null,
                fade = number(o, KEY_FADE),
                zoom = number(o, KEY_ZOOM),
                offsetX = number(o, KEY_OFFSET_X) ?: number(o, KEY_OFFSET_X_ALT),
                offsetY = number(o, KEY_OFFSET_Y) ?: number(o, KEY_OFFSET_Y_ALT),
                vignette = number(o, KEY_VIGNETTE),
                opacity = number(o, KEY_OPACITY),
                blurDp = number(o, KEY_BLUR_DP),
                blurEnabled = bool(o, KEY_BLUR_ENABLED),
                wallpaperBlurDp = number(o, KEY_WALLPAPER_BLUR_DP) ?: number(o, KEY_WALLPAPER_BLUR_DP_ALT),
                brightness = number(o, KEY_BRIGHTNESS),
                saturation = number(o, KEY_SATURATION),
                dim = number(o, KEY_DIM),
                borderDp = number(o, KEY_BORDER_DP),
                cornerDp = number(o, KEY_CORNER_DP),
                borderMode = if (o.has(KEY_BORDER_MODE) && !o.isNull(KEY_BORDER_MODE)) normalizeBorderMode(o.optString(KEY_BORDER_MODE)) else null,
                borderColor = if (o.has(KEY_BORDER_COLOR) && !o.isNull(KEY_BORDER_COLOR)) normalizeBorderColor(o.optString(KEY_BORDER_COLOR)) else null,
                borderEndColor = if (o.has(KEY_BORDER_END_COLOR) && !o.isNull(KEY_BORDER_END_COLOR)) normalizeBorderColor(o.optString(KEY_BORDER_END_COLOR)) else null,
                borderOpacity = number(o, KEY_BORDER_OPACITY),
                tintColor = if (o.has(KEY_TINT_COLOR) && !o.isNull(KEY_TINT_COLOR)) normalizeTintColor(o.optString(KEY_TINT_COLOR)) else null,
                tintOpacity = number(o, KEY_TINT_OPACITY),
                ambient = if (o.has(KEY_AMBIENT) && !o.isNull(KEY_AMBIENT)) normalizeAmbient(o.optString(KEY_AMBIENT)) else null,
                ambientEnabled = bool(o, KEY_AMBIENT_ENABLED),
                ambientIntensity = number(o, KEY_AMBIENT_INTENSITY),
                ambientDensity = number(o, KEY_AMBIENT_DENSITY),
                ambientSpeed = number(o, KEY_AMBIENT_SPEED),
                ambientSize = number(o, KEY_AMBIENT_SIZE),
                ambientDrift = number(o, KEY_AMBIENT_DRIFT),
                layers = o.optJSONArray("layers")?.let { runCatching { ParticleLayer.parse(it) }.getOrNull() },
                ambientAlpha = number(o, KEY_AMBIENT_ALPHA),
                ambientColorMode = o.optString(KEY_AMBIENT_COLOR_MODE),
            ).bounded()
            return style.takeUnless { it.isEmpty() }
        }

        private fun number(o: JSONObject, key: String): Float? {
            if (!o.has(key) || o.isNull(key)) return null
            val d = o.optDouble(key, Double.NaN)
            return if (d.isFinite()) d.toFloat() else null
        }

        private fun bool(o: JSONObject, key: String): Boolean? {
            if (!o.has(key) || o.isNull(key)) return null
            return when (val raw = o.opt(key)) {
                is Boolean -> raw
                is String -> raw.trim().lowercase().toBooleanStrictOrNull()
                else -> null
            }
        }
    }
}

/**
 * Appearance of a theme: the chat, the sidebar and the terminal can each override their wallpaper, fade, zoom,
 * offset, vignette, material (opacity, blur, border, corner radius) and ambient effect; the root also holds
 * typography (uiFont, monoFont), density and bubbleStyle. A null surface or null field inherits the theme's normal
 * look; per-role typography tuning is stored under [typography].
 */
data class ThemeAppearance(
    /**
     * Global appearance defaults layered under every surface (chat, sidebar, terminal) unless a surface overrides a
     * field. Null leaves each surface exactly as it was.
     */
    val global: SurfaceStyle? = null,
    val chat: SurfaceStyle? = null,
    val sidebar: SurfaceStyle? = null,
    val terminal: SurfaceStyle? = null,
    /**
     * UI font: one of [FONT_PRESETS] or "font:<safe local asset id>" (letters, digits, '_' and '-', at most 64
     * characters; never a raw path). Null inherits the theme's default.
     */
    val uiFont: String? = null,
    /**
     * Monospace font: one of [FONT_PRESETS] or "font:<safe local asset id>" (letters, digits, '_' and '-', at most 64
     * characters; never a raw path). Null inherits the theme's default.
     */
    val monoFont: String? = null,
    /**
     * Chat message font: one of [FONT_PRESETS] or "font:<safe local asset id>" (letters, digits, '_' and '-', at most
     * 64 characters; never a raw path). Null inherits the theme's default.
     */
    val chatFont: String? = null,
    /** Spacing density: one of [DENSITIES] ("compact", "normal", "cozy"). Null inherits the theme's default. */
    val density: String? = null,
    /** Chat bubble style: one of [BUBBLE_STYLES] ("solid", "glass", "outlined", "gradient"). Null inherits the theme's default. */
    val bubbleStyle: String? = null,
    /**
     * Per-component material/tint overrides keyed by an allowlisted key in [ComponentStyles.KEYS]. Empty inherits
     * every component from its surface; see [componentStyle] and [componentOverride].
     */
    val components: Map<String, SurfaceStyle> = emptyMap(),
    /**
     * Per-role typography tuning keyed by [ThemeTypography.ROLES] ("ui", "chat", "code"). Each [FontTuning] field
     * is nullable; empty inherits the theme's normal look.
     */
    val typography: Map<String, FontTuning> = emptyMap()
) {
    /** Whether every surface, component and root field is unset (inherits the theme's normal look). */
    fun isEmpty(): Boolean =
        global == null && chat == null && sidebar == null && terminal == null && uiFont == null && monoFont == null &&
            chatFont == null && density == null && bubbleStyle == null && components.isEmpty() && typography.isEmpty()

    /** This appearance with every field validated/bounded and empty surfaces turned into null. */
    fun bounded(): ThemeAppearance = ThemeAppearance(
        global = global?.bounded()?.takeUnless { it.isEmpty() },
        chat = chat?.bounded()?.takeUnless { it.isEmpty() },
        sidebar = sidebar?.bounded()?.takeUnless { it.isEmpty() },
        terminal = terminal?.bounded()?.takeUnless { it.isEmpty() },
        uiFont = uiFont?.let { normalizeFont(it) },
        monoFont = monoFont?.let { normalizeFont(it) },
        chatFont = chatFont?.let { normalizeFont(it) },
        density = density?.let { normalizeDensity(it) },
        bubbleStyle = bubbleStyle?.let { normalizeBubbleStyle(it) },
        components = ComponentStyles.normalizeOverrides(components),
        typography = ThemeTypography.normalize(typography)
    )

    /** Only the fields that are set, under the same keys as this class's properties. */
    fun toJson(): JSONObject = JSONObject().apply {
        global?.takeUnless { it.isEmpty() }?.let { put(KEY_GLOBAL, it.toJson()) }
        chat?.takeUnless { it.isEmpty() }?.let { put(KEY_CHAT, it.toJson()) }
        sidebar?.takeUnless { it.isEmpty() }?.let { put(KEY_SIDEBAR, it.toJson()) }
        terminal?.takeUnless { it.isEmpty() }?.let { put(KEY_TERMINAL, it.toJson()) }
        uiFont?.let { put(KEY_UI_FONT, it) }
        monoFont?.let { put(KEY_MONO_FONT, it) }
        chatFont?.let { put(KEY_CHAT_FONT, it) }
        density?.let { put(KEY_DENSITY, it) }
        bubbleStyle?.let { put(KEY_BUBBLE_STYLE, it) }
        val normalizedComponents = ComponentStyles.normalizeOverrides(components)
        if (normalizedComponents.isNotEmpty()) {
            put(KEY_COMPONENTS, JSONObject().apply {
                normalizedComponents.forEach { (key, style) -> put(key, style.toJson()) }
            })
        }
        val normalizedTypography = ThemeTypography.normalize(typography)
        if (normalizedTypography.isNotEmpty()) {
            put(KEY_TYPOGRAPHY, JSONObject().apply {
                normalizedTypography.forEach { (role, tuning) -> put(role, tuning.toJson()) }
            })
        }
    }

    companion object {
        const val KEY_GLOBAL = "global"
        const val KEY_CHAT = "chat"
        const val KEY_SIDEBAR = "sidebar"
        const val KEY_TERMINAL = "terminal"
        const val KEY_COMPONENTS = "components"
        const val KEY_UI_FONT = "uiFont"
        const val KEY_MONO_FONT = "monoFont"
        const val KEY_CHAT_FONT = "chatFont"
        const val KEY_TYPOGRAPHY = "typography"
        const val KEY_DENSITY = "density"
        const val KEY_BUBBLE_STYLE = "bubbleStyle"

        const val FONT_PREFIX = "font:"
        val COMPONENT_KEYS: List<String> = ComponentStyles.KEYS
        val FONT_PRESETS = listOf("default", "sans", "serif", "monospace")
        val DENSITIES = listOf("compact", "normal", "cozy")
        val BUBBLE_STYLES = listOf("solid", "glass", "outlined", "gradient")

        /** A safe local font asset id: starts alphanumeric, then letters, digits, '_' or '-', at most 64 chars. */
        private val SAFE_FONT_ID = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,63}")

        /**
         * A font value in its stored form: one of [FONT_PRESETS] or "font:<safe local asset id>", or null when it
         * is not one of those. Raw paths and anything outside the safe id are rejected.
         */
        fun normalizeFont(value: String?): String? {
            val v = value?.trim().orEmpty()
            if (v.isEmpty()) return null
            val lower = v.lowercase()
            if (lower in FONT_PRESETS) return lower
            if (!lower.startsWith(FONT_PREFIX)) return null
            val id = v.substring(FONT_PREFIX.length)
            return if (SAFE_FONT_ID.matches(id)) FONT_PREFIX + id else null
        }

        /** A density value in its stored form: one of [DENSITIES], or null when it is not one of those. */
        fun normalizeDensity(value: String?): String? =
            value?.trim()?.lowercase()?.takeIf { it in DENSITIES }

        /** A bubble style in its stored form: one of [BUBBLE_STYLES], or null when it is not one of those. */
        fun normalizeBubbleStyle(value: String?): String? =
            value?.trim()?.lowercase()?.takeIf { it in BUBBLE_STYLES }

        private fun string(o: JSONObject, keys: List<String>, normalize: (String?) -> String?): String? {
            val key = keys.firstOrNull { o.has(it) && !o.isNull(it) } ?: return null
            return normalize(o.optString(key))
        }

        /** Reads appearance from JSON, validated/clamped; null when no field is set. */
        fun fromJson(o: JSONObject?): ThemeAppearance? {
            if (o == null) return null
            val appearance = ThemeAppearance(
                global = SurfaceStyle.fromJson(o.optJSONObject(KEY_GLOBAL)),
                chat = SurfaceStyle.fromJson(o.optJSONObject(KEY_CHAT)),
                sidebar = SurfaceStyle.fromJson(o.optJSONObject(KEY_SIDEBAR)),
                terminal = SurfaceStyle.fromJson(o.optJSONObject(KEY_TERMINAL)),
                uiFont = string(o, listOf(KEY_UI_FONT, "ui_font")) { normalizeFont(it) },
                monoFont = string(o, listOf(KEY_MONO_FONT, "mono_font")) { normalizeFont(it) },
                chatFont = string(o, listOf(KEY_CHAT_FONT, "chat_font")) { normalizeFont(it) },
                density = string(o, listOf(KEY_DENSITY)) { normalizeDensity(it) },
                bubbleStyle = string(o, listOf(KEY_BUBBLE_STYLE, "bubble_style")) { normalizeBubbleStyle(it) },
                components = parseComponents(o.optJSONObject(KEY_COMPONENTS)),
                typography = ThemeTypography.fromJson(o.optJSONObject(KEY_TYPOGRAPHY))
            ).bounded()
            return appearance.takeUnless { it.isEmpty() }
        }

        private fun parseComponents(o: JSONObject?): Map<String, SurfaceStyle> {
            if (o == null) return emptyMap()
            val out = LinkedHashMap<String, SurfaceStyle>()
            val keys = o.keys()
            while (keys.hasNext()) {
                val rawKey = keys.next()
                val key = ComponentStyles.normalizeKey(rawKey) ?: continue
                val style = SurfaceStyle.fromJson(o.optJSONObject(rawKey)) ?: continue
                out[key] = style
            }
            return out
        }
    }
}
