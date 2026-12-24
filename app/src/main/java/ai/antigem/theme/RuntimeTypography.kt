package ai.antigem.theme

import androidx.compose.material3.Typography
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp

const val UI_FONT_TUNING_KEY = "ui"
const val CHAT_FONT_TUNING_KEY = "chat"
const val CODE_FONT_TUNING_KEY = "code"

/**
 * Runtime typography adjustments for one of the `ui`, `chat` or `code` typography roles.
 * Every field is optional; null keeps the existing typography value.
 */
@Immutable
data class FontTuning(
    /** Font weight, clamped to 100..900. */
    val weight: Int? = null,
    /** Italic on/off; null keeps the existing style. */
    val italic: Boolean? = null,
    /** Multiplier for the font size, clamped to 0.8..1.5. */
    val scale: Float? = null,
    /** Letter spacing in sp, clamped to -1..3. */
    val letterSpacingSp: Float? = null,
    /** Multiplier for the line height, clamped to 0.9..2. */
    val lineHeightScale: Float? = null
) {
    companion object {
        const val WEIGHT_MIN = 100
        const val WEIGHT_MAX = 900
        const val SCALE_MIN = 0.8f
        const val SCALE_MAX = 1.5f
        const val LETTER_SPACING_MIN = -1f
        const val LETTER_SPACING_MAX = 3f
        const val LINE_HEIGHT_SCALE_MIN = 0.9f
        const val LINE_HEIGHT_SCALE_MAX = 2f
    }
}

/** Resolved chat body typography (font family) for the current window. */
val LocalChatFontFamily = staticCompositionLocalOf<FontFamily?> { null }

/** Resolved chat body typography tuning for the current window. */
val LocalChatFontTuning = staticCompositionLocalOf<FontTuning?> { null }

/** Resolved code typography tuning for the current window. */
val LocalCodeFontTuning = staticCompositionLocalOf<FontTuning?> { null }

/**
 * Applies [tuning] to this text style without touching any field the tuning leaves null or any
 * accessibility font scaling: sizes stay in sp, so the system font scale is still applied once by
 * Compose. An optional [family] replaces the family only when non-null.
 */
fun TextStyle.withFontTuning(tuning: FontTuning?, family: FontFamily? = null): TextStyle {
    var result = if (family != null) copy(fontFamily = family) else this
    if (tuning == null) return result
    tuning.weight
        ?.coerceIn(FontTuning.WEIGHT_MIN, FontTuning.WEIGHT_MAX)
        ?.let { result = result.copy(fontWeight = FontWeight(it)) }
    tuning.italic?.let {
        result = result.copy(fontStyle = if (it) FontStyle.Italic else FontStyle.Normal)
    }
    tuning.scale
        ?.takeIf { it.isFinite() }
        ?.coerceIn(FontTuning.SCALE_MIN, FontTuning.SCALE_MAX)
        ?.takeIf { it != 1f && result.fontSize.isSpecified }
        ?.let { result = result.copy(fontSize = (result.fontSize.value * it).sp) }
    tuning.letterSpacingSp
        ?.takeIf { it.isFinite() }
        ?.coerceIn(FontTuning.LETTER_SPACING_MIN, FontTuning.LETTER_SPACING_MAX)
        ?.let { result = result.copy(letterSpacing = it.sp) }
    tuning.lineHeightScale
        ?.takeIf { it.isFinite() }
        ?.coerceIn(FontTuning.LINE_HEIGHT_SCALE_MIN, FontTuning.LINE_HEIGHT_SCALE_MAX)
        ?.takeIf { it != 1f && result.lineHeight.isSpecified }
        ?.let { result = result.copy(lineHeight = (result.lineHeight.value * it).sp) }
    return result
}

/** Applies the same [tuning] and optional [family] to every Material typography style. */
internal fun Typography.withFontTuning(
    tuning: FontTuning?,
    family: FontFamily? = null
): Typography {
    if (tuning == null && family == null) return this
    return copy(
        displayLarge = displayLarge.withFontTuning(tuning, family),
        displayMedium = displayMedium.withFontTuning(tuning, family),
        displaySmall = displaySmall.withFontTuning(tuning, family),
        headlineLarge = headlineLarge.withFontTuning(tuning, family),
        headlineMedium = headlineMedium.withFontTuning(tuning, family),
        headlineSmall = headlineSmall.withFontTuning(tuning, family),
        titleLarge = titleLarge.withFontTuning(tuning, family),
        titleMedium = titleMedium.withFontTuning(tuning, family),
        titleSmall = titleSmall.withFontTuning(tuning, family),
        bodyLarge = bodyLarge.withFontTuning(tuning, family),
        bodyMedium = bodyMedium.withFontTuning(tuning, family),
        bodySmall = bodySmall.withFontTuning(tuning, family),
        labelLarge = labelLarge.withFontTuning(tuning, family),
        labelMedium = labelMedium.withFontTuning(tuning, family),
        labelSmall = labelSmall.withFontTuning(tuning, family)
    )
}
