package ai.antigem.theme

import android.content.Context
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File

/**
 * Resolves a theme's font choices ([ThemeAppearance.uiFont] / [ThemeAppearance.monoFont]) to Compose [FontFamily]s.
 *
 * Presets map directly: "default" → [FontFamily.Default], "sans" → [FontFamily.SansSerif], "serif" →
 * [FontFamily.Serif], "monospace" → [FontFamily.Monospace]. "font:<id>" loads
 * `context.filesDir/theme-fonts/<id>.ttf` or `.otf` after strict id validation and canonical containment checks, off
 * the main thread with a size and time bound. Anything invalid or missing resolves to null so callers fall back to the
 * existing look (ThemeExtras typography for the UI font, [FontFamily.Monospace] for code).
 */
object ThemeFonts {
    const val FONT_PREFIX = "font:"
    const val FONT_DIR = "theme-fonts"
    const val MAX_FONT_BYTES = 16L * 1024L * 1024L
    private const val LOAD_TIMEOUT_MS = 3_000L

    /**
     * Serializes local font id allocation and the exclusive rename into `filesDir/theme-fonts` across both direct
     * font import ([ThemeFontImport]) and theme bundle import ([ThemeBundleAssets]) so concurrent imports with the
     * same slug can never overwrite each other.
     */
    internal val fontStorageLock = Any()

    /** A safe local font asset id: starts alphanumeric, then letters, digits, '_' or '-', at most 64 chars. */
    private val SAFE_FONT_ID = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,63}")

    /** The font family of a built-in preset value, or null when [value] is not a preset. */
    fun presetFamily(value: String?): FontFamily? = when (value?.trim()?.lowercase()) {
        "default" -> FontFamily.Default
        "sans" -> FontFamily.SansSerif
        "serif" -> FontFamily.Serif
        "monospace" -> FontFamily.Monospace
        else -> null
    }

    /** Whether [id] is a safe local font asset id (same rule as [ThemeAppearance.normalizeFont]). */
    fun isSafeId(id: String): Boolean = SAFE_FONT_ID.matches(id)

    /** The stored theme font value for a safe local font asset id. */
    fun valueForId(id: String): String = FONT_PREFIX + id

    /**
     * The safe local asset id of a "font:<safe local asset id>" value, or null when [value] is not one of those.
     * Raw paths and anything outside the safe id are rejected.
     */
    fun localFontId(value: String?): String? {
        val v = value?.trim().orEmpty()
        if (!v.lowercase().startsWith(FONT_PREFIX)) return null
        val id = v.substring(FONT_PREFIX.length)
        return id.takeIf { SAFE_FONT_ID.matches(it) }
    }

    /**
     * The validated local font file for [id]: `filesDir/theme-fonts/<id>.ttf` or `.otf`. The id must be safe and the
     * canonical file must be a direct child of the canonical `theme-fonts` directory (no symlink escape), readable,
     * within [MAX_FONT_BYTES] and have a known TrueType/OpenType header. Null otherwise.
     */
    fun fontFile(context: Context, id: String): File? {
        if (!SAFE_FONT_ID.matches(id)) return null
        val dir = File(context.filesDir, FONT_DIR).canonicalFile
        for (extension in listOf("ttf", "otf")) {
            val name = "$id.$extension"
            val candidate = File(dir, name).canonicalFile
            if (candidate.parentFile != dir || candidate.name != name) continue
            if (isValidFontFile(candidate)) return candidate
        }
        return null
    }

    /** The sfnt tag at the start of [file] (4 bytes, big-endian), or null if unreadable/out of bounds. */
    internal fun fontTag(file: File): Int? {
        if (!file.isFile || !file.canRead()) return null
        val size = file.length()
        if (size <= 4L || size > MAX_FONT_BYTES) return null
        return try {
            val header = ByteArray(4)
            DataInputStream(BufferedInputStream(file.inputStream())).use { it.readFully(header) }
            ((header[0].toInt() and 0xFF) shl 24) or
                ((header[1].toInt() and 0xFF) shl 16) or
                ((header[2].toInt() and 0xFF) shl 8) or
                (header[3].toInt() and 0xFF)
        } catch (_: Exception) {
            null
        }
    }

    /** Whether [file] is a readable font within [MAX_FONT_BYTES] with a known TrueType/OpenType header. */
    fun isValidFontFile(file: File): Boolean {
        val tag = fontTag(file) ?: return false
        return tag == 0x00010000 || // TrueType
            tag == 0x4F54544F || // "OTTO" (OpenType CFF)
            tag == 0x74727565 || // "true" (Apple TrueType)
            tag == 0x74797031 || // "typ1"
            tag == 0x74746366 // "ttcf" (TrueType collection)
    }

    /**
     * Every valid locally imported font id in `filesDir/theme-fonts` (sorted, safe ids only, canonical direct children
     * with a known header). Reading only, does no loading or writes; call off the main thread.
     */
    fun localFontIds(context: Context): List<String> {
        val dir = runCatching { File(context.filesDir, FONT_DIR).canonicalFile }.getOrNull() ?: return emptyList()
        if (!dir.isDirectory) return emptyList()
        val files = dir.listFiles() ?: return emptyList()
        val ids = LinkedHashSet<String>()
        for (file in files) {
            val name = file.name
            val extension = when {
                name.endsWith(".ttf") -> "ttf"
                name.endsWith(".otf") -> "otf"
                else -> continue
            }
            val id = name.removeSuffix(".$extension")
            if (!SAFE_FONT_ID.matches(id)) continue
            val canonical = runCatching { file.canonicalFile }.getOrNull() ?: continue
            if (canonical.parentFile != dir || canonical.name != name) continue
            if (isValidFontFile(canonical)) ids += id
        }
        return ids.sorted()
    }

    /**
     * Resolves [value] to a font family. Presets resolve immediately; local "font:<id>" files are validated and loaded
     * on [Dispatchers.IO] with a timeout. Returns null for null/invalid/missing values so the caller keeps its
     * existing fallback.
     */
    @OptIn(ExperimentalTextApi::class)
    suspend fun load(context: Context, value: String?): FontFamily? {
        presetFamily(value)?.let { return it }
        val id = localFontId(value) ?: return null
        val appContext = context.applicationContext ?: context
        return withTimeoutOrNull(LOAD_TIMEOUT_MS) {
            withContext(Dispatchers.IO) {
                val file = fontFile(appContext, id) ?: return@withContext null
                try {
                    // validate the font can actually be parsed before handing it to Compose
                    android.graphics.Typeface.createFromFile(file)
                    FontFamily(Font(file))
                } catch (_: Exception) {
                    null
                }
            }
        }
    }

    /**
     * [base] typography with [family] on every text style, keeping every style's weight, size, line height and letter
     * spacing. A null [family] returns [base] untouched (ThemeExtras' typography is preserved).
     */
    fun withFontFamily(base: Typography, family: FontFamily?): Typography {
        if (family == null) return base
        return base.copy(
            displayLarge = base.displayLarge.copy(fontFamily = family),
            displayMedium = base.displayMedium.copy(fontFamily = family),
            displaySmall = base.displaySmall.copy(fontFamily = family),
            headlineLarge = base.headlineLarge.copy(fontFamily = family),
            headlineMedium = base.headlineMedium.copy(fontFamily = family),
            headlineSmall = base.headlineSmall.copy(fontFamily = family),
            titleLarge = base.titleLarge.copy(fontFamily = family),
            titleMedium = base.titleMedium.copy(fontFamily = family),
            titleSmall = base.titleSmall.copy(fontFamily = family),
            bodyLarge = base.bodyLarge.copy(fontFamily = family),
            bodyMedium = base.bodyMedium.copy(fontFamily = family),
            bodySmall = base.bodySmall.copy(fontFamily = family),
            labelLarge = base.labelLarge.copy(fontFamily = family),
            labelMedium = base.labelMedium.copy(fontFamily = family),
            labelSmall = base.labelSmall.copy(fontFamily = family)
        )
    }

    /**
     * The font family for a theme font value, refreshed when [value] changes (including on the same theme id).
     * Returns null when there is no override or it is invalid/missing.
     */
    @Composable
    fun rememberThemeFont(value: String?): FontFamily? {
        val context = LocalContext.current
        val state = remember(context, value) { mutableStateOf(presetFamily(value)) }
        if (presetFamily(value) == null && localFontId(value) != null) {
            LaunchedEffect(context, value) {
                state.value = load(context, value)
            }
        }
        return state.value
    }
}

/**
 * The monospace font used by code blocks and other code surfaces. Set by GeminiTheme from the active theme's
 * [ThemeAppearance.monoFont]; [FontFamily.Monospace] when the theme has no override (or it is invalid/missing).
 */
val LocalMonoFontFamily = staticCompositionLocalOf<FontFamily> { FontFamily.Monospace }
