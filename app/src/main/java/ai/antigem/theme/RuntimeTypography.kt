package ai.antigem.theme

import androidx.compose.material3.Typography
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp

const val UI_FONT_TUNING_KEY = "ui"
const val CHAT_FONT_TUNING_KEY = "chat"
const val CODE_FONT_TUNING_KEY = "code"

/** Resolved chat body typography (font family) for the current window. */
val LocalChatFontFamily = staticCompositionLocalOf<FontFamily?> { null }

/** Resolved chat body typography tuning for the current window. */
val LocalChatFontTuning = staticCompositionLocalOf<FontTuning?> { null }

/** Resolved code typography tuning for the current window. */
val LocalCodeFontTuning = staticCompositionLocalOf<FontTuning?> { null }

/**
 * Applies [tuning] to this text style without touching any field the tuning leaves null or any
 * accessibility font scaling: sizes keep their original unit (sp stays sp, em stays em), so the
 * system font scale is still applied once by Compose. An optional [family] replaces the family
 * only when non-null.
 */
fun TextStyle.withFontTuning(tuning: FontTuning?, family: FontFamily? = null): TextStyle {
    var result = if (family != null) copy(fontFamily = family) else this
    if (tuning == null) return result
    val bounded = tuning.bounded()
    bounded.weight?.let { result = result.copy(fontWeight = FontWeight(it)) }
    bounded.italic?.let {
        result = result.copy(fontStyle = if (it) FontStyle.Italic else FontStyle.Normal)
    }
    bounded.scale
        ?.takeIf { it != 1f && result.fontSize.isSpecified }
        ?.let { result = result.copy(fontSize = result.fontSize.multiplyPreservingUnit(it)) }
    bounded.letterSpacingSp?.let { result = result.copy(letterSpacing = it.sp) }
    bounded.lineHeightScale
        ?.takeIf { it != 1f && result.lineHeight.isSpecified }
        ?.let { result = result.copy(lineHeight = result.lineHeight.multiplyPreservingUnit(it)) }
    return result
}

/** Multiplies a TextUnit in its own unit instead of converting em to sp. */
private fun TextUnit.multiplyPreservingUnit(factor: Float): TextUnit = when (type) {
    TextUnitType.Sp -> (value * factor).sp
    TextUnitType.Em -> (value * factor).em
    else -> this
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
