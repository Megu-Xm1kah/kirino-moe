package ai.antigem.theme

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppearanceBorderTest {
    private val delta = 0.0001f
    private val fallback = Color(0xFF336699)

    @Test
    fun modeTokensResolveAndUnknownOrDefaultToAdaptive() {
        assertEquals(AppearanceBorderMode.ADAPTIVE, resolveAppearanceBorderMode(null))
        assertEquals(AppearanceBorderMode.ADAPTIVE, resolveAppearanceBorderMode(""))
        assertEquals(AppearanceBorderMode.ADAPTIVE, resolveAppearanceBorderMode("unknown"))
        assertEquals(AppearanceBorderMode.NONE, resolveAppearanceBorderMode("none"))
        assertEquals(AppearanceBorderMode.NONE, resolveAppearanceBorderMode(" NONE "))
        assertEquals(AppearanceBorderMode.SEPARATOR, resolveAppearanceBorderMode("separator"))
        assertEquals(AppearanceBorderMode.OUTLINE, resolveAppearanceBorderMode("Outline"))
        assertEquals(AppearanceBorderMode.INNER_GLOW, resolveAppearanceBorderMode("inner_glow"))
        assertEquals(AppearanceBorderMode.INNER_GLOW, resolveAppearanceBorderMode("inner-glow"))
        assertEquals(AppearanceBorderMode.GRADIENT, resolveAppearanceBorderMode("gradient"))
        assertEquals(AppearanceBorderMode.ADAPTIVE, resolveAppearanceBorderMode("adaptive"))
    }

    @Test
    fun adaptiveOutlinesComponentsAndSeparatesEdges() {
        assertEquals(
            AppearanceBorderMode.OUTLINE,
            resolveAppearanceBorderRenderMode(AppearanceBorderMode.ADAPTIVE, AppearanceEdge.COMPONENT)
        )
        assertEquals(
            AppearanceBorderMode.SEPARATOR,
            resolveAppearanceBorderRenderMode(AppearanceBorderMode.ADAPTIVE, AppearanceEdge.HEADER)
        )
        assertEquals(
            AppearanceBorderMode.SEPARATOR,
            resolveAppearanceBorderRenderMode(AppearanceBorderMode.ADAPTIVE, AppearanceEdge.DRAWER)
        )
        assertEquals(
            AppearanceBorderMode.GRADIENT,
            resolveAppearanceBorderRenderMode(AppearanceBorderMode.GRADIENT, AppearanceEdge.COMPONENT)
        )
    }

    @Test
    fun noneAndExplicitZeroWidthDisableAllDrawing() {
        assertNull(
            resolveAppearanceBorderSpec(
                mode = "none",
                borderDp = 2f,
                borderColor = "#FF0000",
                borderEndColor = "#00FF00",
                borderOpacity = 1f,
                edge = AppearanceEdge.COMPONENT,
                fallbackColor = fallback,
                fallbackWidthDp = 1f
            )
        )
        assertNull(
            resolveAppearanceBorderSpec(
                mode = "outline",
                borderDp = 0f,
                borderColor = "#FF0000",
                borderEndColor = null,
                borderOpacity = 1f,
                edge = AppearanceEdge.COMPONENT,
                fallbackColor = fallback,
                fallbackWidthDp = 3f
            )
        )
        assertNull(
            resolveAppearanceBorderSpec(
                mode = "gradient",
                borderDp = 0f,
                borderColor = null,
                borderEndColor = null,
                borderOpacity = null,
                edge = AppearanceEdge.HEADER,
                fallbackColor = fallback,
                fallbackWidthDp = 2f
            )
        )
    }

    @Test
    fun missingWidthUsesFallbackThenOneDpForExplicitActiveMode() {
        val explicit = resolveAppearanceBorderSpec(
            mode = "outline",
            borderDp = null,
            borderColor = null,
            borderEndColor = null,
            borderOpacity = null,
            edge = AppearanceEdge.COMPONENT,
            fallbackColor = fallback,
            fallbackWidthDp = 0f
        )
        assertNotNull(explicit)
        assertEquals(1f, explicit!!.widthDp, delta)

        val fallbackWidth = resolveAppearanceBorderSpec(
            mode = null,
            borderDp = null,
            borderColor = null,
            borderEndColor = null,
            borderOpacity = null,
            edge = AppearanceEdge.COMPONENT,
            fallbackColor = fallback,
            fallbackWidthDp = 2.5f
        )
        assertNotNull(fallbackWidth)
        assertEquals(2.5f, fallbackWidth!!.widthDp, delta)
        assertEquals(AppearanceBorderMode.OUTLINE, fallbackWidth.renderMode)

        val noWidth = resolveAppearanceBorderSpec(
            mode = null,
            borderDp = null,
            borderColor = null,
            borderEndColor = null,
            borderOpacity = null,
            edge = AppearanceEdge.COMPONENT,
            fallbackColor = fallback,
            fallbackWidthDp = 0f
        )
        assertNull(noWidth)

        val override = resolveAppearanceBorderSpec(
            mode = "outline",
            borderDp = 2f,
            borderColor = null,
            borderEndColor = null,
            borderOpacity = null,
            edge = AppearanceEdge.COMPONENT,
            fallbackColor = fallback,
            fallbackWidthDp = 3f
        )
        assertEquals(2f, override!!.widthDp, delta)

        val bounded = resolveAppearanceBorderSpec(
            mode = "outline",
            borderDp = 9f,
            borderColor = null,
            borderEndColor = null,
            borderOpacity = null,
            edge = AppearanceEdge.COMPONENT,
            fallbackColor = fallback,
            fallbackWidthDp = 0f
        )
        assertEquals(SurfaceStyle.BORDER_DP_MAX, bounded!!.widthDp, delta)
    }

    @Test
    fun colorsParseFromHexAndFallBackWithOpacityAndGradientEnd() {
        assertEquals(Color(0xFFFF0000), parseAppearanceBorderColor("#FF0000"))
        assertNull(parseAppearanceBorderColor("#80123456"))
        assertNull(parseAppearanceBorderColor(null))
        assertNull(parseAppearanceBorderColor("FF0000"))
        assertNull(parseAppearanceBorderColor("#FFF"))
        assertNull(parseAppearanceBorderColor("#GGGGGG"))
        assertNull(parseAppearanceBorderColor("#FF00001"))

        val solid = resolveAppearanceBorderSpec(
            mode = "outline",
            borderDp = 1f,
            borderColor = "#FF0000",
            borderEndColor = "#0000FF",
            borderOpacity = 0.5f,
            edge = AppearanceEdge.COMPONENT,
            fallbackColor = fallback,
            fallbackWidthDp = 0f
        )!!
        val expectedStart = Color(0xFFFF0000).copy(alpha = 0.5f)
        val expectedEnd = Color(0xFF0000FF).copy(alpha = 0.5f)
        assertEquals(expectedStart.alpha, solid.startColor.alpha, 0f)
        assertEquals(expectedStart, solid.startColor)
        assertEquals(expectedEnd, solid.endColor)

        val fallbackColor = resolveAppearanceBorderSpec(
            mode = "gradient",
            borderDp = 1f,
            borderColor = "not-a-color",
            borderEndColor = null,
            borderOpacity = 1f,
            edge = AppearanceEdge.COMPONENT,
            fallbackColor = fallback,
            fallbackWidthDp = 0f
        )!!
        val expectedFallback = fallback.copy(alpha = fallback.alpha * 1f)
        assertEquals(expectedFallback, fallbackColor.startColor)
        assertEquals(expectedFallback, fallbackColor.endColor)

        val transparent = resolveAppearanceBorderSpec(
            mode = "outline",
            borderDp = 1f,
            borderColor = null,
            borderEndColor = null,
            borderOpacity = 0f,
            edge = AppearanceEdge.COMPONENT,
            fallbackColor = fallback,
            fallbackWidthDp = 0f
        )
        assertNull(transparent)
    }

    @Test
    fun headerLineIsOnlyAnInsetBottomEdge() {
        val line = appearanceBorderLine(
            edge = AppearanceEdge.HEADER,
            viewportWidth = 300f,
            viewportHeight = 64f,
            rtl = false,
            strokeWidth = 4f,
            cornerInsets = AppearanceCornerInsets(12f, 12f, 12f, 12f)
        )
        assertNotNull(line)
        line!!
        assertTrue(line.horizontal)
        assertEquals(Offset(2f, 62f), line.start)
        assertEquals(Offset(298f, 62f), line.end)
        assertEquals(4f, line.strokeWidth, delta)
    }

    @Test
    fun componentSeparatorUsesTheBottomEdge() {
        val line = appearanceBorderLine(
            edge = AppearanceEdge.COMPONENT,
            viewportWidth = 200f,
            viewportHeight = 100f,
            rtl = true,
            strokeWidth = 2f
        )!!
        assertTrue(line.horizontal)
        assertEquals(Offset(1f, 99f), line.start)
        assertEquals(Offset(199f, 99f), line.end)
    }

    @Test
    fun drawerLineUsesExposedEndAndHardwareCornerInsetsInLtrAndRtl() {
        val insets = AppearanceCornerInsets(
            topLeft = 10f,
            topRight = 20f,
            bottomLeft = 30f,
            bottomRight = 40f
        )
        val ltr = appearanceBorderLine(
            edge = AppearanceEdge.DRAWER,
            viewportWidth = 300f,
            viewportHeight = 800f,
            rtl = false,
            strokeWidth = 4f,
            cornerInsets = insets
        )!!
        assertFalse(ltr.horizontal)
        assertEquals(Offset(298f, 20f), ltr.start)
        assertEquals(Offset(298f, 760f), ltr.end)

        val rtl = appearanceBorderLine(
            edge = AppearanceEdge.DRAWER,
            viewportWidth = 300f,
            viewportHeight = 800f,
            rtl = true,
            strokeWidth = 4f,
            cornerInsets = insets
        )!!
        assertFalse(rtl.horizontal)
        assertEquals(Offset(2f, 10f), rtl.start)
        assertEquals(Offset(2f, 770f), rtl.end)

        // Hardware corner radii that consume the whole edge leave no line.
        assertNull(
            appearanceBorderLine(
                edge = AppearanceEdge.DRAWER,
                viewportWidth = 300f,
                viewportHeight = 800f,
                rtl = false,
                strokeWidth = 4f,
                cornerInsets = AppearanceCornerInsets(
                    topLeft = 0f,
                    topRight = 500f,
                    bottomLeft = 0f,
                    bottomRight = 500f
                )
            )
        )
    }

    @Test
    fun invalidGeometryReturnsNull() {
        assertNull(appearanceBorderLine(AppearanceEdge.HEADER, 0f, 100f, false, 2f))
        assertNull(appearanceBorderLine(AppearanceEdge.HEADER, 100f, -1f, false, 2f))
        assertNull(appearanceBorderLine(AppearanceEdge.HEADER, 100f, 100f, false, 0f))
        assertNull(appearanceBorderLine(AppearanceEdge.HEADER, 100f, 100f, false, Float.NaN))
    }
}
