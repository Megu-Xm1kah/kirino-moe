package ai.antigem.theme

import java.io.File

/** Local font file formats and the pure helpers used by font import, loading and cleanup. */
internal object ThemeFontFiles {
    const val TTF = "ttf"
    const val OTF = "otf"
    const val TTC = "ttc"

    /** Every supported on-disk extension. A legacy `.ttf` may still contain a `ttcf` collection. */
    val EXTENSIONS: List<String> = listOf(TTF, OTF, TTC)

    const val TAG_TRUETYPE = 0x00010000
    const val TAG_OTTO = 0x4F54544F
    const val TAG_TRUE = 0x74727565
    const val TAG_TYP1 = 0x74797031
    const val TAG_TTC = 0x74746366

    fun isKnownTag(tag: Int?): Boolean =
        tag == TAG_TRUETYPE || tag == TAG_OTTO || tag == TAG_TRUE || tag == TAG_TYP1 || tag == TAG_TTC

    /** The extension to store a validated font under: OpenType CFF, TrueType collection, else TrueType. */
    fun extensionForTag(tag: Int?): String = when (tag) {
        TAG_OTTO -> OTF
        TAG_TTC -> TTC
        else -> TTF
    }

    /** The safe id of a local font file name in any supported extension, or null for anything else. */
    fun idFromFileName(name: String): String? {
        val extension = EXTENSIONS.firstOrNull { name.endsWith(".$it") } ?: return null
        return name.removeSuffix(".$extension").takeIf { ThemeFonts.isSafeId(it) }
    }

    /** Whether any supported extension of [id] already exists in [dir]. */
    fun isIdTaken(dir: File, id: String): Boolean =
        EXTENSIONS.any { File(dir, "$id.$it").exists() }
}

internal const val MIN_FONT_WEIGHT = 100
internal const val MAX_FONT_WEIGHT = 900
internal const val FONT_VARIATION_API_LEVEL = 26

/** Clamp a requested font weight to the OpenType variable-weight range, or null when not requested. */
internal fun normalizeFontWeight(weight: Int?): Int? = weight?.coerceIn(MIN_FONT_WEIGHT, MAX_FONT_WEIGHT)

/** Variable font axes (`wght`, `ital`) are supported from Android 8.0 (API 26). */
internal fun supportsFontVariations(sdkInt: Int): Boolean = sdkInt >= FONT_VARIATION_API_LEVEL

/** Whether [value] refers to the local font [id], accepting either a theme font value or the bare id. */
internal fun referencesLocalFont(value: String?, id: String): Boolean {
    if (value == null) return false
    val trimmed = value.trim()
    return trimmed == id || ThemeFonts.localFontId(trimmed) == id
}

/** Whether [id] is referenced by any saved theme or by one of the supplied draft values. */
internal fun isLocalFontProtected(id: String, themes: Iterable<AppTheme>, draftValues: Iterable<String?>): Boolean {
    if (draftValues.any { referencesLocalFont(it, id) }) return true
    return themes.any { theme ->
        val appearance = theme.appearance ?: return@any false
        referencesLocalFont(appearance.uiFont, id) ||
            referencesLocalFont(appearance.monoFont, id) ||
            referencesLocalFont(appearance.chatFont, id)
    }
}
