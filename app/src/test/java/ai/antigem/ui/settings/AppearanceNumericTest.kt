package ai.antigem.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM-safe tests for slider numeric entry parsing, percent conversion, units and range feedback. */
class AppearanceNumericTest {
    private val percent = AppearanceNumericSpec(AppearanceNumericUnit.PERCENT)
    private val dp = AppearanceNumericSpec(AppearanceNumericUnit.DP)
    private val zoom = AppearanceNumericSpec(AppearanceNumericUnit.ZOOM)
    private val signed = AppearanceNumericSpec(AppearanceNumericUnit.NUMBER, signed = true)

    @Test
    fun percentEntryConvertsDisplayedPercentageToStoredFraction() {
        val parsed = parseAppearanceNumericInput("50", percent, 0f..1f)
        assertTrue(parsed is AppearanceNumericParse.Valid)
        parsed as AppearanceNumericParse.Valid
        assertEquals(0.5f, parsed.storedValue, 0.0001f)
        assertEquals(50f, parsed.displayValue, 0.0001f)

        val brightness = parseAppearanceNumericInput("150%", percent, 0f..2f)
        assertTrue(brightness is AppearanceNumericParse.Valid)
        assertEquals(1.5f, (brightness as AppearanceNumericParse.Valid).storedValue, 0.0001f)
    }

    @Test
    fun percentEntryShowsAndValidatesTheDisplayedScale() {
        assertEquals("50", percent.formatInitial(0.5f))
        assertEquals("50%", percent.displayWithUnit(0.5f))
        assertEquals("0%", percent.displayWithUnit(0f))
        assertEquals("100%", percent.displayWithUnit(1f))

        val parsed = parseAppearanceNumericInput("125", percent, 0f..1f)
        assertTrue(parsed is AppearanceNumericParse.OutOfRange)
        parsed as AppearanceNumericParse.OutOfRange
        assertEquals(0f, parsed.minDisplay, 0.0001f)
        assertEquals(100f, parsed.maxDisplay, 0.0001f)
    }

    @Test
    fun unitSuffixesAreAcceptedAndStoredDirectlyForDpAndZoom() {
        val blur = parseAppearanceNumericInput("12.5 dp", dp, 0f..32f)
        assertTrue(blur is AppearanceNumericParse.Valid)
        assertEquals(12.5f, (blur as AppearanceNumericParse.Valid).storedValue, 0.0001f)

        val scale = parseAppearanceNumericInput("1.75x", zoom, 1f..4f)
        assertTrue(scale is AppearanceNumericParse.Valid)
        assertEquals(1.75f, (scale as AppearanceNumericParse.Valid).storedValue, 0.0001f)

        assertEquals("12.5", dp.formatInitial(12.5f))
        assertEquals("32 dp", dp.displayWithUnit(32f))
        assertEquals("1.5x", zoom.displayWithUnit(1.5f))
    }

    @Test
    fun signedOffsetsAcceptPlusMinusAndNegativeDecimals() {
        val negative = parseAppearanceNumericInput("-0.25", signed, -1f..1f)
        assertTrue(negative is AppearanceNumericParse.Valid)
        assertEquals(-0.25f, (negative as AppearanceNumericParse.Valid).storedValue, 0.0001f)

        val plus = parseAppearanceNumericInput("+0.5", signed, -1f..1f)
        assertTrue(plus is AppearanceNumericParse.Valid)
        assertEquals(0.5f, (plus as AppearanceNumericParse.Valid).storedValue, 0.0001f)

        assertEquals("-0.25", signed.formatInitial(-0.25f))
        assertTrue(parseAppearanceNumericInput("-1.5", signed, -1f..1f) is AppearanceNumericParse.OutOfRange)
    }

    @Test
    fun invalidAndOutOfRangeInputIsReported() {
        assertTrue(parseAppearanceNumericInput("", percent, 0f..1f) is AppearanceNumericParse.Blank)
        assertTrue(parseAppearanceNumericInput("abc", percent, 0f..1f) is AppearanceNumericParse.Invalid)
        assertTrue(parseAppearanceNumericInput("1.2.3", percent, 0f..1f) is AppearanceNumericParse.Invalid)
        assertTrue(parseAppearanceNumericInput("%", percent, 0f..1f) is AppearanceNumericParse.Invalid)
        assertTrue(parseAppearanceNumericInput("-5", percent, 0f..1f) is AppearanceNumericParse.OutOfRange)
        assertTrue(parseAppearanceNumericInput("33", dp, 0f..32f) is AppearanceNumericParse.OutOfRange)
        assertTrue(parseAppearanceNumericInput("4.5", zoom, 1f..4f) is AppearanceNumericParse.OutOfRange)
    }

    @Test
    fun numericEntryCoalescingEndsAfterEachTypedValue() {
        val a = ai.antigem.theme.ThemeAppearance()
        val b = a.copy(chat = ai.antigem.theme.SurfaceStyle(fade = 0.2f))
        val c = a.copy(chat = ai.antigem.theme.SurfaceStyle(fade = 0.6f))
        val d = a.copy(chat = ai.antigem.theme.SurfaceStyle(fade = 0.8f))
        val history = AppearanceUndoHistory(a)
        val key = "slider:CHAT:fade"
        history.record(a, b, key)
        history.endCoalescing()
        history.record(b, c, key)
        history.endCoalescing()
        assertEquals(2, history.undoCount)
        // A drag without a finish keeps coalescing into one step.
        history.record(c, d, key)
        assertEquals(3, history.undoCount)
        assertEquals(b, history.undo()?.let { history.undo() })
    }
}
