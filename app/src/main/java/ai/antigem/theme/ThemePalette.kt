package ai.antigem.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.luminance
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * theme_palette: deterministic suggested seed palettes for `theme_create`, without creating, modifying or applying
 * anything.
 *
 * Three explicit sources:
 * - an existing loaded theme ([fromTheme]): its resolved token colors;
 * - the user's own wallpaper already chosen in Settings → Themes → Chat wallpaper ([fromUserWallpaper]): sampled from
 *   the image [ChatWallpaper] has loaded for the user's picture;
 * - a registered theme's own wallpaper picture ([fromThemeWallpaper]): sampled from
 *   [ChatWallpaper.themeThumbnail] of that theme, read-only.
 *
 * Sampling is a bounded deterministic grid, off the main thread. No arbitrary file paths, network or storage
 * permissions are used.
 *
 * Contrast ratios are always computed from token colors, never from rendered pixels. For an image sample they are
 * estimates from sampled colors (labelled `estimate: true`, `contrast_basis: "sampled_wallpaper_estimate"`), not the
 * actual rendered contrast of the app (fade, scaling, blur and the renderer can change it).
 */
object ThemePalette {
    const val SOURCE_THEME = "theme"
    const val SOURCE_USER_WALLPAPER = "user_wallpaper"
    const val SOURCE_THEME_WALLPAPER = "theme_wallpaper"

    private const val SAMPLE_GRID = 32
    private const val TRANSPARENT_CUTOFF = 16
    private const val BUCKET_COUNT = 4096

    sealed class WallpaperResult {
        data class Ok(val palette: JSONObject) : WallpaperResult()
        data class Unavailable(val reason: String) : WallpaperResult()
    }

    private data class Bucket(val index: Int, val weight: Int, val color: Int, val saturation: Float)
    private data class ContrastPair(val foreground: String, val background: String, val minimum: Float)

    /** Text pairs checked on the suggested palette, with their minimum WCAG-style contrast ratios. */
    private val CONTRAST_PAIRS = listOf(
        ContrastPair("on_background", "background", 4.5f),
        ContrastPair("on_surface", "surface", 4.5f),
        ContrastPair("on_surface", "card", 4.5f),
        ContrastPair("on_surface_variant", "surface", 3.0f),
        ContrastPair("text_secondary", "background", 3.0f),
        ContrastPair("on_primary", "primary", 3.0f),
        ContrastPair("primary", "background", 2.5f),
        ContrastPair("on_surface", "user_bubble", 4.5f),
        ContrastPair("code_text", "code_bg", 4.5f),
        ContrastPair("syntax_comment", "code_bg", 2.5f),
        ContrastPair("terminal_fg", "terminal_bg", 4.5f),
        ContrastPair("on_error", "error", 3.0f)
    )

    /** Suggests a seed palette from an existing theme's resolved colors (deterministic, read-only). */
    fun fromTheme(theme: AppTheme): JSONObject {
        val resolved = ThemeManager.resolvedColors(theme)
        val colors = LinkedHashMap<String, Long>()
        ThemeTokens.seeds.forEach { key ->
            colors[key] = resolved[key] ?: theme.colors[key] ?: 0xFF000000L
        }
        return paletteJson(
            source = SOURCE_THEME,
            dark = theme.dark,
            colors = colors,
            estimated = false,
            extra = { put("theme", themeInfo(theme)) }
        )
    }

    /**
     * Suggests a seed palette by sampling the actual picture of a registered theme's own wallpaper
     * ([AppTheme.WALLPAPER_IMAGE]). Uses only the theme's private saved picture through
     * [ChatWallpaper.themeThumbnail], never changes the active wallpaper, cache or selection, and never falls back to
     * token colors for an unavailable image or a drawn wallpaper.
     */
    suspend fun fromThemeWallpaper(theme: AppTheme): WallpaperResult {
        if (ThemeManager.find(theme.id)?.id != theme.id) {
            return WallpaperResult.Unavailable("Theme \"${theme.id}\" is not a registered loaded theme.")
        }
        if (theme.wallpaper != AppTheme.WALLPAPER_IMAGE) {
            val drawn = theme.wallpaper?.startsWith(AppTheme.WALLPAPER_ART) == true || (theme.builtIn && themeHasArt(theme.id))
            return WallpaperResult.Unavailable(
                if (drawn)
                    "Theme \"${theme.name}\" uses a drawn wallpaper, not a picture to sample. Use source=theme to read its token colors."
                else
                    "Theme \"${theme.name}\" has no picture of its own to sample. Use source=theme to read its token colors."
            )
        }
        val image = try {
            ChatWallpaper.themeThumbnail(theme)
        } catch (_: Throwable) {
            null
        } ?: return WallpaperResult.Unavailable(
            "The picture of theme \"${theme.name}\" is not available (missing or unreadable). Use source=theme to read its token colors."
        )
        return withContext(Dispatchers.Default) {
            try {
                when (val result = sampleWallpaper(image, SOURCE_THEME_WALLPAPER)) {
                    is WallpaperResult.Ok -> {
                        result.palette.put("theme", themeInfo(theme))
                        result
                    }
                    is WallpaperResult.Unavailable -> result
                }
            } catch (e: Throwable) {
                WallpaperResult.Unavailable("The picture of theme \"${theme.name}\" could not be sampled: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    private fun themeInfo(theme: AppTheme): JSONObject = JSONObject().apply {
        put("id", theme.id)
        put("name", theme.name)
        put("dark", theme.dark)
        put("built_in", theme.builtIn)
    }

    /**
     * Suggests a seed palette by sampling the user's own wallpaper (the picture [ChatWallpaper] has loaded).
     * Off the main thread; returns [WallpaperResult.Unavailable] when no picture is loaded, has no visible pixels,
     * or cannot be read.
     */
    suspend fun fromUserWallpaper(): WallpaperResult {
        val image = ChatWallpaper.userImage
            ?: return WallpaperResult.Unavailable(
                "No user wallpaper is available to sample. Choose one in Settings → Themes → Chat wallpaper first " +
                    "(current wallpaper mode: ${ChatWallpaper.mode.name.lowercase()})."
            )
        return withContext(Dispatchers.Default) {
            try {
                sampleWallpaper(image.soft, SOURCE_USER_WALLPAPER)
            } catch (e: Throwable) {
                WallpaperResult.Unavailable("The user's wallpaper could not be sampled: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    private fun sampleWallpaper(image: ImageBitmap, source: String): WallpaperResult {
        val bitmap = image.asAndroidBitmap()
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) {
            return WallpaperResult.Unavailable("The user's wallpaper has no pixels to sample.")
        }
        val gridW = min(width, SAMPLE_GRID)
        val gridH = min(height, SAMPLE_GRID)
        val weights = IntArray(BUCKET_COUNT)
        val rSums = IntArray(BUCKET_COUNT)
        val gSums = IntArray(BUCKET_COUNT)
        val bSums = IntArray(BUCKET_COUNT)
        var totalWeight = 0
        var visible = 0
        var transparent = 0
        var sumR = 0L
        var sumG = 0L
        var sumB = 0L
        for (gy in 0 until gridH) {
            val y = (((gy + 0.5f) * height) / gridH).toInt().coerceIn(0, height - 1)
            for (gx in 0 until gridW) {
                val x = (((gx + 0.5f) * width) / gridW).toInt().coerceIn(0, width - 1)
                val pixel = bitmap.getPixel(x, y)
                val alpha = (pixel ushr 24) and 0xFF
                if (alpha < TRANSPARENT_CUTOFF) {
                    transparent++
                    continue
                }
                val r = (pixel shr 16) and 0xFF
                val g = (pixel shr 8) and 0xFF
                val b = pixel and 0xFF
                visible++
                totalWeight += alpha
                sumR += r.toLong() * alpha
                sumG += g.toLong() * alpha
                sumB += b.toLong() * alpha
                val index = ((r shr 4) shl 8) or ((g shr 4) shl 4) or (b shr 4)
                weights[index] += alpha
                rSums[index] += r * alpha
                gSums[index] += g * alpha
                bSums[index] += b * alpha
            }
        }
        if (visible == 0 || totalWeight <= 0) {
            return WallpaperResult.Unavailable("The user's wallpaper has no visible (non-transparent) pixels to sample.")
        }
        val average = argb(
            (sumR / totalWeight).toInt(),
            (sumG / totalWeight).toInt(),
            (sumB / totalWeight).toInt()
        )
        val dark = luminance(average) < 0.45f
        val buckets = (0 until BUCKET_COUNT)
            .filter { weights[it] > 0 }
            .map { i ->
                val w = weights[i]
                val color = argb(rSums[i] / w, gSums[i] / w, bSums[i] / w)
                Bucket(i, w, color, saturation(color))
            }
            .sortedWith(compareByDescending<Bucket> { it.weight }.thenBy { it.index })
        val dominant = buckets.first().color

        // Pick up to three distinct saturated colors from the image; fill from the default theme if it is grayscale.
        val minAccentWeight = max(1, totalWeight / 400)
        val accentCandidates = buckets
            .filter { it.weight >= minAccentWeight && it.saturation >= 0.10f }
            .sortedWith(compareByDescending<Bucket> { it.saturation * it.weight }.thenBy { it.index })
        val chosen = ArrayList<Int>()
        for (bucket in accentCandidates) {
            if (chosen.all { colorDistance(it, bucket.color) >= 40 }) chosen += bucket.color
            if (chosen.size >= 3) break
        }
        val fallback = ThemeManager.resolvedColors(BuiltInThemes.default(dark))
        fun fallbackColor(key: String, default: Long): Int = (fallback[key] ?: default).toInt()
        val primarySeed = chosen.getOrNull(0) ?: mix(dominant, fallbackColor("primary", 0xFF8B5CF6L), 0.5f)
        val secondarySeed = chosen.getOrNull(1) ?: mix(dominant, fallbackColor("secondary", 0xFF06B6D4L), 0.5f)
        val tertiarySeed = chosen.getOrNull(2) ?: mix(dominant, fallbackColor("tertiary", 0xFFEC4899L), 0.5f)

        val rawBackground = if (dark) mix(dominant, 0xFF08080A.toInt(), 0.78f) else mix(dominant, 0xFFFFFFFF.toInt(), 0.78f)
        val background = if (dark) forceMaxLuminance(rawBackground, 0.035f) else forceMinLuminance(rawBackground, 0.82f)
        val surface = mix(background, dominant, if (dark) 0.06f else 0.04f)
        val card = mix(background, dominant, if (dark) 0.10f else 0.06f)
        val surfaceVariant = mix(background, dominant, if (dark) 0.16f else 0.10f)
        val onBackground = ensureContrast(if (dark) 0xFFF5F5F4.toInt() else 0xFF171717.toInt(), background, 7.0f)
        val onSurfaceVariant = ensureContrast(mix(onBackground, background, 0.35f), surface, 4.5f)

        val primary = ensureContrast(primarySeed, background, 3.0f)
        val secondary = ensureContrast(secondarySeed, background, 3.0f)
        val tertiary = ensureContrast(tertiarySeed, background, 3.0f)
        val success = ensureContrast(mix(0xFF22C55E.toInt(), dominant, 0.15f), background, 3.0f)
        val warning = ensureContrast(mix(0xFFF59E0B.toInt(), dominant, 0.15f), background, 3.0f)
        val danger = ensureContrast(mix(0xFFEF4444.toInt(), dominant, 0.15f), background, 3.0f)
        val info = ensureContrast(mix(0xFF3B82F6.toInt(), dominant, 0.15f), background, 3.0f)

        val codeBg = if (dark) mix(background, 0xFF000000.toInt(), 0.35f) else mix(background, 0xFF0F172A.toInt(), 0.82f)
        val syntaxKeyword = ensureContrast(primary, codeBg, 4.5f)
        val syntaxType = ensureContrast(warning, codeBg, 4.5f)
        val syntaxString = ensureContrast(success, codeBg, 4.5f)
        val syntaxNumber = ensureContrast(tertiary, codeBg, 4.5f)
        val syntaxComment = ensureContrast(mix(onSurfaceVariant, codeBg, 0.2f), codeBg, 3.0f)
        val syntaxFunction = ensureContrast(info, codeBg, 4.5f)
        val syntaxAnnotation = ensureContrast(secondary, codeBg, 4.5f)
        val syntaxPunctuation = ensureContrast(onBackground, codeBg, 4.5f)

        val colors = linkedMapOf(
            "background" to argbLong(background),
            "surface" to argbLong(surface),
            "card" to argbLong(card),
            "surface_variant" to argbLong(surfaceVariant),
            "on_background" to argbLong(onBackground),
            "on_surface_variant" to argbLong(onSurfaceVariant),
            "primary" to argbLong(primary),
            "secondary" to argbLong(secondary),
            "tertiary" to argbLong(tertiary),
            "success" to argbLong(success),
            "warning" to argbLong(warning),
            "danger" to argbLong(danger),
            "info" to argbLong(info),
            "code_bg" to argbLong(codeBg),
            "syntax_keyword" to argbLong(syntaxKeyword),
            "syntax_type" to argbLong(syntaxType),
            "syntax_string" to argbLong(syntaxString),
            "syntax_number" to argbLong(syntaxNumber),
            "syntax_comment" to argbLong(syntaxComment),
            "syntax_function" to argbLong(syntaxFunction),
            "syntax_annotation" to argbLong(syntaxAnnotation),
            "syntax_punctuation" to argbLong(syntaxPunctuation)
        )
        val sampling = JSONObject().apply {
            put(
                "method",
                if (source == SOURCE_THEME_WALLPAPER)
                    "deterministic ${gridW}x${gridH} grid over the selected theme's own wallpaper picture (ChatWallpaper.themeThumbnail)"
                else
                    "deterministic ${gridW}x${gridH} grid over ChatWallpaper's loaded soft user picture"
            )
            put("image_width", width)
            put("image_height", height)
            put("grid_width", gridW)
            put("grid_height", gridH)
            put("samples", visible + transparent)
            put("visible_samples", visible)
            put("transparent_samples", transparent)
            put("average_color", ThemeTokens.hex(argbLong(average)))
            put("average_luminance", round3(luminance(average)))
            put("distinct_quantized_colors", buckets.size)
        }
        val extraWarnings = if (transparent > 0) listOf("Skipped $transparent transparent sample(s).") else emptyList()
        return WallpaperResult.Ok(
            paletteJson(
                source = source,
                dark = dark,
                colors = colors,
                estimated = true,
                extraWarnings = extraWarnings,
                extra = { put("sampling", sampling) }
            )
        )
    }

    private fun paletteJson(
        source: String,
        dark: Boolean,
        colors: Map<String, Long>,
        estimated: Boolean,
        extraWarnings: List<String> = emptyList(),
        extra: JSONObject.() -> Unit = {}
    ): JSONObject {
        val (contrast, contrastWarnings) = contrastReport(dark, colors, estimated)
        val warnings = extraWarnings + contrastWarnings
        return JSONObject().apply {
            put("source", source)
            put("applied", false)
            put("contrast_basis", if (estimated) "sampled_wallpaper_estimate" else "theme_token_values")
            put("is_rendered_contrast", false)
            put(
                "note",
                if (estimated) {
                    val subject = if (source == SOURCE_THEME_WALLPAPER) "the selected theme's own wallpaper picture" else "the user's wallpaper"
                    "Suggested colors are sampled deterministically from $subject. Contrast ratios are estimates from those sampled colors, not actual rendered contrast (fade, scaling, blur and the renderer change what is shown). Nothing was created or applied; use theme_create with suggested_theme.colors if you want it."
                } else
                    "Suggested colors come from the theme's resolved color tokens. Contrast ratios are computed from token values, not actual rendered contrast (wallpapers, fade and the renderer change what is shown). Nothing was created or applied; use theme_create with suggested_theme.colors if you want it."
            )
            put("suggested_theme", JSONObject().apply {
                put("dark", dark)
                put("colors", JSONObject().apply {
                    ThemeTokens.seeds.forEach { key -> colors[key]?.let { put(key, ThemeTokens.hex(it)) } }
                })
            })
            put("contrast", contrast)
            put("warnings", JSONArray().apply { warnings.forEach { put(it) } })
            extra()
        }
    }

    private fun contrastReport(dark: Boolean, colors: Map<String, Long>, estimated: Boolean): kotlin.Pair<JSONArray, List<String>> {
        val temp = AppTheme(
            id = "",
            name = "palette preview",
            dark = dark,
            base = BuiltInThemes.default(dark).id,
            colors = colors
        )
        val resolved = ThemeManager.resolvedColors(temp)
        val out = JSONArray()
        val warnings = ArrayList<String>()
        for (pair in CONTRAST_PAIRS) {
            val fg = resolved[pair.foreground]
            val bg = resolved[pair.background]
            if (fg == null || bg == null) {
                warnings += "Could not compute contrast for ${pair.foreground} on ${pair.background}"
                continue
            }
            val ratio = ThemeTokens.contrast(Color(fg.toInt()), Color(bg.toInt()))
            val passes = ratio >= pair.minimum
            out.put(JSONObject().apply {
                put("foreground", pair.foreground)
                put("background", pair.background)
                put("ratio", format2(ratio).toDouble())
                put("minimum", pair.minimum.toDouble())
                put("passes", passes)
                put("estimate", estimated)
            })
            if (!passes) {
                val suffix = if (estimated) " (sampled estimate, not rendered contrast)" else " (from theme token values, not rendered contrast)"
                warnings += "${pair.foreground} on ${pair.background}: contrast ${format2(ratio)} is below ${format2(pair.minimum)}$suffix"
            }
        }
        return out to warnings
    }

    // ------------------------------------------------------------------------------------------------ colors

    private fun argb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    private fun argbLong(color: Int): Long = color.toLong() and 0xFFFFFFFFL
    private fun rOf(c: Int) = (c shr 16) and 0xFF
    private fun gOf(c: Int) = (c shr 8) and 0xFF
    private fun bOf(c: Int) = c and 0xFF

    private fun mix(a: Int, b: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        val r = (rOf(a) + (rOf(b) - rOf(a)) * k).roundToInt().coerceIn(0, 255)
        val g = (gOf(a) + (gOf(b) - gOf(a)) * k).roundToInt().coerceIn(0, 255)
        val bl = (bOf(a) + (bOf(b) - bOf(a)) * k).roundToInt().coerceIn(0, 255)
        return argb(r, g, bl)
    }

    private fun luminance(color: Int): Float = Color(color).luminance()
    private fun contrast(a: Int, b: Int): Float = ThemeTokens.contrast(Color(a), Color(b))

    private fun saturation(c: Int): Float {
        val r = rOf(c); val g = gOf(c); val b = bOf(c)
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        return if (max == 0) 0f else (max - min).toFloat() / max
    }

    private fun colorDistance(a: Int, b: Int): Int =
        abs(rOf(a) - rOf(b)) + abs(gOf(a) - gOf(b)) + abs(bOf(a) - bOf(b))

    private fun ensureContrast(color: Int, background: Int, minRatio: Float): Int {
        if (contrast(color, background) >= minRatio) return color
        val target = if (luminance(background) < 0.5f) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
        for (step in 1..20) {
            val candidate = mix(color, target, step / 20f)
            if (contrast(candidate, background) >= minRatio) return candidate
        }
        return target
    }

    private fun forceMaxLuminance(color: Int, maxLum: Float): Int {
        var c = color
        var i = 0
        while (luminance(c) > maxLum && i < 20) {
            c = mix(c, 0xFF000000.toInt(), 0.15f)
            i++
        }
        return c
    }

    private fun forceMinLuminance(color: Int, minLum: Float): Int {
        var c = color
        var i = 0
        while (luminance(c) < minLum && i < 20) {
            c = mix(c, 0xFFFFFFFF.toInt(), 0.15f)
            i++
        }
        return c
    }

    private fun format2(v: Float): String = String.format(Locale.US, "%.2f", v)
    private fun round3(v: Float): Double = (v * 1000).roundToInt() / 1000.0
}
