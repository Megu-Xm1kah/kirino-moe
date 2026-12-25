package ai.antigem.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class RuntimeTypographyTest {
    private val delta = 0.0001f
    private val base = TextStyle(
        fontSize = 14.sp,
        lineHeight = 21.sp,
        letterSpacing = 0.5.sp,
        fontWeight = FontWeight.Medium,
        fontStyle = FontStyle.Normal
    )

    @Test
    fun nullTuningPreservesEveryExistingField() {
        val same = base.withFontTuning(null)
        assertSame(base, same)
        assertEquals(14.sp, same.fontSize)
        assertEquals(21.sp, same.lineHeight)
        assertEquals(0.5.sp, same.letterSpacing)
        assertEquals(FontWeight.Medium, same.fontWeight)
        assertEquals(FontStyle.Normal, same.fontStyle)
    }

    @Test
    fun familyCanBeAppliedWithoutTuning() {
        val withFamily = base.withFontTuning(null, FontFamily.Serif)
        assertEquals(FontFamily.Serif, withFamily.fontFamily)
        assertEquals(14.sp, withFamily.fontSize)
        assertEquals(21.sp, withFamily.lineHeight)
        assertEquals(FontWeight.Medium, withFamily.fontWeight)
    }

    @Test
    fun appliesWeightItalicScaleSpacingAndLineHeightInSp() {
        val tuning = FontTuning(
            weight = 650,
            italic = true,
            scale = 1.25f,
            letterSpacingSp = -0.5f,
            lineHeightScale = 1.5f
        )
        val tuned = base.withFontTuning(tuning, FontFamily.SansSerif)
        assertEquals(FontFamily.SansSerif, tuned.fontFamily)
        assertEquals(FontWeight(650), tuned.fontWeight)
        assertEquals(FontStyle.Italic, tuned.fontStyle)
        assertEquals(17.5f, tuned.fontSize.value, delta)
        assertTrue(tuned.fontSize.type == TextUnitType.Sp)
        assertEquals(-0.5f, tuned.letterSpacing.value, delta)
        assertEquals(31.5f, tuned.lineHeight.value, delta)
    }

    @Test
    fun emUnitsStayEmWhenScalingFontSizeAndLineHeight() {
        val emBase = TextStyle(
            fontSize = 1.2.em,
            lineHeight = 1.5.em
        )
        val tuned = emBase.withFontTuning(
            FontTuning(scale = 1.5f, lineHeightScale = 1.2f)
        )
        assertEquals(TextUnitType.Em, tuned.fontSize.type)
        assertEquals(1.8f, tuned.fontSize.value, delta)
        assertEquals(TextUnitType.Em, tuned.lineHeight.type)
        assertEquals(1.8f, tuned.lineHeight.value, delta)
    }

    @Test
    fun nullFieldsPreserveExistingStyleValues() {
        val tuning = FontTuning(scale = 1.2f)
        val tuned = base.withFontTuning(tuning)
        assertEquals(FontWeight.Medium, tuned.fontWeight)
        assertEquals(FontStyle.Normal, tuned.fontStyle)
        assertEquals(0.5f, tuned.letterSpacing.value, delta)
        assertEquals(16.8f, tuned.fontSize.value, delta)
        assertEquals(21.sp, tuned.lineHeight)
    }

    @Test
    fun tuningValuesAreClampedAndNonFiniteValuesIgnored() {
        val clamped = base.withFontTuning(
            FontTuning(
                weight = 5000,
                scale = 9f,
                letterSpacingSp = -9f,
                lineHeightScale = 9f
            )
        )
        assertEquals(FontWeight(900), clamped.fontWeight)
        assertEquals(21f, clamped.fontSize.value, delta)
        assertEquals(-1f, clamped.letterSpacing.value, delta)
        assertEquals(42f, clamped.lineHeight.value, delta)

        val low = base.withFontTuning(
            FontTuning(
                weight = 1,
                scale = 0.1f,
                letterSpacingSp = 9f,
                lineHeightScale = 0.1f
            )
        )
        assertEquals(FontWeight(100), low.fontWeight)
        assertEquals(11.2f, low.fontSize.value, delta)
        assertEquals(3f, low.letterSpacing.value, delta)
        assertEquals(18.9f, low.lineHeight.value, delta)

        val nonFinite = base.withFontTuning(
            FontTuning(
                scale = Float.NaN,
                letterSpacingSp = Float.POSITIVE_INFINITY,
                lineHeightScale = Float.NaN
            )
        )
        assertEquals(14.sp, nonFinite.fontSize)
        assertEquals(0.5.sp, nonFinite.letterSpacing)
        assertEquals(21.sp, nonFinite.lineHeight)
    }

    @Test
    fun italicFalseSetsNormalAndScaleOneKeepsSize() {
        val italicBase = base.copy(fontStyle = FontStyle.Italic)
        val tuned = italicBase.withFontTuning(FontTuning(italic = false, scale = 1f))
        assertEquals(FontStyle.Normal, tuned.fontStyle)
        assertEquals(14.sp, tuned.fontSize)
    }

    @Test
    fun materialTypographyAppliesUiTuningToEveryStyle() {
        val typography = Typography()
        val tuned = typography.withFontTuning(
            FontTuning(
                weight = 700,
                scale = 1.5f,
                letterSpacingSp = 1f
            ),
            FontFamily.Serif
        )
        val styles = listOf(
            tuned.displayLarge,
            tuned.displayMedium,
            tuned.displaySmall,
            tuned.headlineLarge,
            tuned.headlineMedium,
            tuned.headlineSmall,
            tuned.titleLarge,
            tuned.titleMedium,
            tuned.titleSmall,
            tuned.bodyLarge,
            tuned.bodyMedium,
            tuned.bodySmall,
            tuned.labelLarge,
            tuned.labelMedium,
            tuned.labelSmall
        )
        val originals = listOf(
            typography.displayLarge,
            typography.displayMedium,
            typography.displaySmall,
            typography.headlineLarge,
            typography.headlineMedium,
            typography.headlineSmall,
            typography.titleLarge,
            typography.titleMedium,
            typography.titleSmall,
            typography.bodyLarge,
            typography.bodyMedium,
            typography.bodySmall,
            typography.labelLarge,
            typography.labelMedium,
            typography.labelSmall
        )
        styles.forEachIndexed { index, style ->
            assertEquals(FontWeight(700), style.fontWeight)
            assertEquals(FontFamily.Serif, style.fontFamily)
            assertEquals(1f, style.letterSpacing.value, delta)
            val original = originals[index]
            if (original.fontSize != androidx.compose.ui.unit.TextUnit.Unspecified) {
                assertEquals(original.fontSize.value * 1.5f, style.fontSize.value, delta)
            }
        }
    }
}
