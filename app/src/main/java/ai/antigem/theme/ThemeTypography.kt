package ai.antigem.theme

import org.json.JSONObject

/**
 * Optional per-role typography tuning for the ui, chat and code roles. Every field is nullable and null inherits
 * the theme's normal look; explicit false and zero values are preserved.
 */
data class FontTuning(
    /** Font weight, 100..900. Null inherits the default. */
    val weight: Int? = null,
    /** Whether the text is italic. Null inherits; false explicitly keeps it upright. */
    val italic: Boolean? = null,
    /** Text size multiplier, 0.8..1.5. Null inherits. */
    val scale: Float? = null,
    /** Extra letter spacing in sp, -1..3. Null inherits. */
    val letterSpacingSp: Float? = null,
    /** Line height multiplier, 0.9..2. Null inherits. */
    val lineHeightScale: Float? = null
) {
    /** Whether every tuning field is unset. */
    fun isEmpty(): Boolean =
        weight == null && italic == null && scale == null && letterSpacingSp == null && lineHeightScale == null

    /** This tuning with every numeric field inside its allowed range (non-finite numbers dropped). */
    fun bounded(): FontTuning = copy(
        weight = weight?.coerceIn(WEIGHT_MIN, WEIGHT_MAX),
        italic = italic,
        scale = scale?.takeIf { it.isFinite() }?.coerceIn(SCALE_MIN, SCALE_MAX),
        letterSpacingSp = letterSpacingSp?.takeIf { it.isFinite() }?.coerceIn(LETTER_SPACING_MIN, LETTER_SPACING_MAX),
        lineHeightScale = lineHeightScale?.takeIf { it.isFinite() }?.coerceIn(LINE_HEIGHT_MIN, LINE_HEIGHT_MAX)
    )

    /** Only the fields that are set, under the same keys as this class's properties. */
    fun toJson(): JSONObject = JSONObject().apply {
        weight?.let { put(KEY_WEIGHT, it) }
        italic?.let { put(KEY_ITALIC, it) }
        scale?.let { put(KEY_SCALE, it.toDouble()) }
        letterSpacingSp?.let { put(KEY_LETTER_SPACING_SP, it.toDouble()) }
        lineHeightScale?.let { put(KEY_LINE_HEIGHT_SCALE, it.toDouble()) }
    }

    companion object {
        const val KEY_WEIGHT = "weight"
        const val KEY_ITALIC = "italic"
        const val KEY_SCALE = "scale"
        const val KEY_LETTER_SPACING_SP = "letterSpacingSp"
        const val KEY_LINE_HEIGHT_SCALE = "lineHeightScale"

        const val WEIGHT_MIN = 100
        const val WEIGHT_MAX = 900
        const val SCALE_MIN = 0.8f
        const val SCALE_MAX = 1.5f
        const val LETTER_SPACING_MIN = -1f
        const val LETTER_SPACING_MAX = 3f
        const val LINE_HEIGHT_MIN = 0.9f
        const val LINE_HEIGHT_MAX = 2f

        private const val KEY_LETTER_SPACING_SP_ALT = "letter_spacing_sp"
        private const val KEY_LINE_HEIGHT_SCALE_ALT = "line_height_scale"

        /** Reads tuning from JSON, clamped to bounds; null when no field is set. */
        fun fromJson(o: JSONObject?): FontTuning? {
            if (o == null) return null
            val tuning = FontTuning(
                weight = integer(o, KEY_WEIGHT),
                italic = if (o.has(KEY_ITALIC) && !o.isNull(KEY_ITALIC)) o.optBoolean(KEY_ITALIC) else null,
                scale = number(o, KEY_SCALE),
                letterSpacingSp = number(o, KEY_LETTER_SPACING_SP) ?: number(o, KEY_LETTER_SPACING_SP_ALT),
                lineHeightScale = number(o, KEY_LINE_HEIGHT_SCALE) ?: number(o, KEY_LINE_HEIGHT_SCALE_ALT)
            ).bounded()
            return tuning.takeUnless { it.isEmpty() }
        }

        private fun number(o: JSONObject, key: String): Float? {
            if (!o.has(key) || o.isNull(key)) return null
            val d = o.optDouble(key, Double.NaN)
            return if (d.isFinite()) d.toFloat() else null
        }

        private fun integer(o: JSONObject, key: String): Int? {
            if (!o.has(key) || o.isNull(key)) return null
            val d = o.optDouble(key, Double.NaN)
            if (!d.isFinite()) return null
            val value = d.toInt()
            return if (d == value.toDouble()) value else null
        }
    }
}

/** The allowlisted typography roles and normalization for [ThemeAppearance.typography]. */
object ThemeTypography {
    const val ROLE_UI = "ui"
    const val ROLE_CHAT = "chat"
    const val ROLE_CODE = "code"

    /** Allowlisted typography roles, in deterministic order. */
    val ROLES = listOf(ROLE_UI, ROLE_CHAT, ROLE_CODE)

    /** The canonical role for [rawKey] (case-insensitive), or null when it is not one of [ROLES]. */
    fun normalizeRoleKey(rawKey: String?): String? {
        val v = rawKey?.trim()?.lowercase().orEmpty()
        return v.takeIf { it in ROLES }
    }

    /**
     * Canonicalizes, bounds and removes empty tuning entries. Unknown roles are dropped; explicit false and zero
     * values stay because they are non-null.
     */
    fun normalize(typography: Map<String, FontTuning>): Map<String, FontTuning> {
        if (typography.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, FontTuning>()
        typography.forEach { (rawKey, rawTuning) ->
            val role = normalizeRoleKey(rawKey) ?: return@forEach
            val tuning = rawTuning.bounded().takeUnless { it.isEmpty() } ?: return@forEach
            out[role] = tuning
        }
        return out
    }

    /** Reads the typography role map from JSON, rejecting unknown roles and invalid/empty entries. */
    fun fromJson(o: JSONObject?): Map<String, FontTuning> {
        if (o == null) return emptyMap()
        val raw = LinkedHashMap<String, FontTuning>()
        val keys = o.keys()
        while (keys.hasNext()) {
            val rawKey = keys.next()
            val role = normalizeRoleKey(rawKey) ?: continue
            val tuning = FontTuning.fromJson(o.optJSONObject(rawKey)) ?: continue
            raw[role] = tuning
        }
        return normalize(raw)
    }
}

/** The typeface value for [role] (ui, chat or code), or null when that role inherits. */
fun ThemeAppearance.fontForRole(role: String): String? = when (ThemeTypography.normalizeRoleKey(role)) {
    ThemeTypography.ROLE_UI -> uiFont
    ThemeTypography.ROLE_CHAT -> chatFont
    ThemeTypography.ROLE_CODE -> monoFont
    else -> null
}

/** The tuning for [role] (ui, chat or code), or an all-null [FontTuning] when the role inherits. */
fun ThemeAppearance.tuningForRole(role: String): FontTuning =
    ThemeTypography.normalizeRoleKey(role)?.let { typography[it] } ?: FontTuning()

/** This appearance with [role]'s typeface set to [value] (null clears it); unrelated fields are preserved. */
fun ThemeAppearance.withFontForRole(role: String, value: String?): ThemeAppearance = when (ThemeTypography.normalizeRoleKey(role)) {
    ThemeTypography.ROLE_UI -> copy(uiFont = value)
    ThemeTypography.ROLE_CHAT -> copy(chatFont = value)
    ThemeTypography.ROLE_CODE -> copy(monoFont = value)
    else -> this
}

/** This appearance with [role]'s tuning set to [tuning] (null/empty removes it); unrelated fields are preserved. */
fun ThemeAppearance.withFontTuning(role: String, tuning: FontTuning?): ThemeAppearance {
    val canonical = ThemeTypography.normalizeRoleKey(role) ?: return this
    val out = LinkedHashMap(typography)
    val normalized = tuning?.bounded()?.takeUnless { it.isEmpty() }
    if (normalized == null) out.remove(canonical) else out[canonical] = normalized
    return copy(typography = out)
}

/** Every font value used by this appearance draft (for protecting imported fonts from deletion). */
fun ThemeAppearance.draftFontValues(): Set<String> =
    listOfNotNull(uiFont, chatFont, monoFont).map { it.trim() }.filter { it.isNotEmpty() }.toSet()
