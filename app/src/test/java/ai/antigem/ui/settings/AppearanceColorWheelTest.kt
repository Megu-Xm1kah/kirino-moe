package ai.antigem.ui.settings

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppearanceColorWheelTest {
    @Test
    fun hexValidationNormalizesToUppercaseAndRejectsMalformed() {
        assertEquals("#ABCDEF", normalizeHexColor(" #abcdef "))
        assertEquals("#000000", normalizeHexColor("#000000"))
        assertEquals("#FFFFFF", normalizeHexColor("#ffffff"))
        assertNull(normalizeHexColor(null))
        assertNull(normalizeHexColor(""))
        assertNull(normalizeHexColor("#abc"))
        assertNull(normalizeHexColor("abcdef"))
        assertNull(normalizeHexColor("#ABCDEF0"))
        assertNull(normalizeHexColor("#GGGGGG"))
    }

    @Test
    fun parseHexColorReturnsOpaqueChannelValues() {
        val red = parseHexColor("#FF0000")!!
        assertEquals(1f, red.red, 0.0001f)
        assertEquals(0f, red.green, 0.0001f)
        assertEquals(0f, red.blue, 0.0001f)
        assertEquals(1f, red.alpha, 0.0001f)

        val mixed = parseHexColor("#336699")!!
        assertEquals(0x33 / 255f, mixed.red, 0.0001f)
        assertEquals(0x66 / 255f, mixed.green, 0.0001f)
        assertEquals(0x99 / 255f, mixed.blue, 0.0001f)
        assertNull(parseHexColor("nope"))
    }

    @Test
    fun hsvConvertsPrimariesToHueAngles() {
        assertEquals(0f, rgbToHsv(1f, 0f, 0f).hue, 0.0001f)
        assertEquals(120f, rgbToHsv(0f, 1f, 0f).hue, 0.0001f)
        assertEquals(240f, rgbToHsv(0f, 0f, 1f).hue, 0.0001f)
        val yellow = rgbToHsv(1f, 1f, 0f)
        assertEquals(60f, yellow.hue, 0.0001f)
        assertEquals(1f, yellow.saturation, 0.0001f)
        assertEquals(1f, yellow.value, 0.0001f)
    }

    @Test
    fun grayAndBlackPreserveFallbackHue() {
        val gray = rgbToHsv(0.5f, 0.5f, 0.5f, fallbackHue = 212f)
        assertEquals(212f, gray.hue, 0.0001f)
        assertEquals(0f, gray.saturation, 0.0001f)
        assertEquals(0.5f, gray.value, 0.0001f)

        val black = hsvForHex("#000000", fallbackHue = 327f)
        assertEquals(327f, black.hue, 0.0001f)
        assertEquals(0f, black.saturation, 0.0001f)
        assertEquals(0f, black.value, 0.0001f)

        val grayHex = hsvForHex("#808080", fallbackHue = 45f)
        assertEquals(45f, grayHex.hue, 0.0001f)
        assertEquals(0f, grayHex.saturation, 0.0001f)
    }

    @Test
    fun hsvToHexRoundsClampsAndWrapsHue() {
        assertEquals("#FF0000", hsvToHex(HsvColor(0f, 1f, 1f)))
        assertEquals("#00FF00", hsvToHex(HsvColor(120f, 1f, 1f)))
        assertEquals("#0000FF", hsvToHex(HsvColor(240f, 1f, 1f)))
        assertEquals("#FF0000", hsvToHex(HsvColor(360f, 1f, 1f)))
        assertEquals("#FF0000", hsvToHex(HsvColor(-360f, 2f, 2f)))
        assertEquals("#808080", hsvToHex(HsvColor(200f, 0f, 0.5f)))
        assertEquals("#000000", hsvToHex(HsvColor(200f, 1f, 0f)))
        assertEquals(300f, normalizeHue(-60f), 0.0001f)
    }

    @Test
    fun wheelPositionAndTouchMappingClampBounds() {
        val center = Offset(100f, 100f)
        val atRight = hueSaturationAt(Offset(150f, 100f), center, radius = 50f, fallbackHue = 42f)
        assertEquals(0f, atRight.hue, 0.0001f)
        assertEquals(1f, atRight.saturation, 0.0001f)

        val atBottom = hueSaturationAt(Offset(100f, 125f), center, radius = 50f, fallbackHue = 42f)
        assertEquals(90f, atBottom.hue, 0.0001f)
        assertEquals(0.5f, atBottom.saturation, 0.0001f)

        val atLeft = hueSaturationAt(Offset(50f, 100f), center, radius = 50f, fallbackHue = 42f)
        assertEquals(180f, atLeft.hue, 0.0001f)

        val outside = hueSaturationAt(Offset(300f, 100f), center, radius = 50f, fallbackHue = 42f)
        assertEquals(1f, outside.saturation, 0.0001f)
        assertEquals(0f, outside.hue, 0.0001f)

        val middle = hueSaturationAt(center, center, radius = 50f, fallbackHue = 123f)
        assertEquals(123f, middle.hue, 0.0001f)
        assertEquals(0f, middle.saturation, 0.0001f)

        val invalid = hueSaturationAt(Offset(120f, 100f), center, radius = 0f, fallbackHue = 77f)
        assertEquals(77f, invalid.hue, 0.0001f)
        assertEquals(0f, invalid.saturation, 0.0001f)

        val pos = wheelPosition(hue = 90f, saturation = 1f, radius = 50f)
        assertEquals(0f, pos.x, 0.001f)
        assertEquals(50f, pos.y, 0.001f)
    }
}
