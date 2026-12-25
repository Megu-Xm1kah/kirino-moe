package ai.antigem.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ComponentMaterialTest {
    private val delta = 0.0001f
    private val fallback = Color(0xFF336699)

    @Test
    fun componentFillUsesTintColorAndRespectsTintAlpha() {
        val fill = resolveComponentFill(
            tintColor = "#112233",
            tintOpacity = 0.5f,
            fallbackFill = Color.Transparent
        )
        assertEquals(0x11 / 255f, fill.red, delta)
        assertEquals(0x22 / 255f, fill.green, delta)
        assertEquals(0x33 / 255f, fill.blue, delta)
        assertEquals(0.5f, fill.alpha, delta)

        val opaque = resolveComponentFill(
            tintColor = "#FF0000",
            tintOpacity = null,
            fallbackFill = Color.Transparent
        )
        assertEquals(Color(0xFFFF0000), opaque)
    }

    @Test
    fun componentFillCompositesOverFallbackToRetainExistingStyle() {
        val base = Color(0xFF0000FF)
        val tint = Color(0xFFFF0000)
        val expected = tint.copy(alpha = 0.5f).compositeOver(base)
        val fill = resolveComponentFill(
            tintColor = "#FF0000",
            tintOpacity = 0.5f,
            fallbackFill = base
        )
        assertEquals(expected, fill)
        assertEquals(1f, fill.alpha, delta)
        assertTrue(fill != base)
        assertTrue(fill != tint)
    }

    @Test
    fun componentFillFallsBackOnMissingOrInvalidTintAndClampsOpacity() {
        assertEquals(
            fallback,
            resolveComponentFill(tintColor = null, tintOpacity = 0.5f, fallbackFill = fallback)
        )
        assertEquals(
            fallback,
            resolveComponentFill(tintColor = "not-a-color", tintOpacity = 0.5f, fallbackFill = fallback)
        )
        // Zero or negative tint opacity leaves the fallback (existing bubble style) intact.
        assertEquals(
            fallback,
            resolveComponentFill(tintColor = "#112233", tintOpacity = 0f, fallbackFill = fallback)
        )
        assertEquals(
            fallback,
            resolveComponentFill(tintColor = "#112233", tintOpacity = -2f, fallbackFill = fallback)
        )
        assertEquals(
            1f,
            resolveComponentFill(
                tintColor = "#112233",
                tintOpacity = 4f,
                fallbackFill = Color.Transparent
            ).alpha,
            delta
        )
    }

    @Test
    fun componentMaterialActivatesForRawOverrideOrChatTint() {
        assertFalse(shouldApplyComponentMaterial(hasRawOverride = false, tintColor = null))
        assertFalse(shouldApplyComponentMaterial(hasRawOverride = false, tintColor = "not-a-color"))
        assertTrue(shouldApplyComponentMaterial(hasRawOverride = false, tintColor = "#112233"))
        assertTrue(shouldApplyComponentMaterial(hasRawOverride = true, tintColor = null))
        assertTrue(shouldApplyComponentMaterial(hasRawOverride = true, tintColor = "#112233"))
    }

    @Test
    fun componentSurfaceFollowsKeyPrefix() {
        assertEquals(SurfaceKind.CHAT, resolveComponentSurface("composer"))
        assertEquals(SurfaceKind.CHAT, resolveComponentSurface("bubbles"))
        assertEquals(SurfaceKind.CHAT, resolveComponentSurface("statusbar"))
        assertEquals(SurfaceKind.SIDEBAR, resolveComponentSurface("sidebar"))
        assertEquals(SurfaceKind.SIDEBAR, resolveComponentSurface("SidebarPanel"))
        assertEquals(SurfaceKind.TERMINAL, resolveComponentSurface("terminal"))
        assertEquals(SurfaceKind.TERMINAL, resolveComponentSurface("TerminalOutput"))
    }

    @Test
    fun componentShapeUsesStyleCornerDpWhenProvided() {
        val shapeFallback = RoundedCornerShape(24.dp)
        assertSame(shapeFallback, resolveComponentShape(null, shapeFallback))
        assertSame(shapeFallback, resolveComponentShape(Float.NaN, shapeFallback))
        assertEquals(RoundedCornerShape(12.dp), resolveComponentShape(12f, shapeFallback))
        assertEquals(RoundedCornerShape(0.dp), resolveComponentShape(-5f, shapeFallback))
        assertEquals(RoundedCornerShape(48.dp), resolveComponentShape(99f, shapeFallback))
    }

    @Test
    fun bubbleFallbackFillPreservesBubbleStyleFamilies() {
        val base = Color(0xFF101010)
        val primaryContainer = Color(0xFFFF0000)

        fun fallbackFor(style: BubbleStyle): Color = chatBubbleFallbackFill(
            material = ChatBubbleMaterial(style = style),
            base = base,
            primaryContainer = primaryContainer
        )

        assertEquals(base, fallbackFor(BubbleStyle.SOLID))
        assertEquals(base.copy(alpha = base.alpha * 0.55f), fallbackFor(BubbleStyle.GLASS))
        assertEquals(base.copy(alpha = base.alpha * 0.25f), fallbackFor(BubbleStyle.OUTLINED))
        assertEquals(primaryContainer, fallbackFor(BubbleStyle.GRADIENT))
    }

    @Test
    fun outlinedBubbleKeepsOneDpFallbackAndExplicitZeroOverridesIt() {
        assertEquals(
            1.dp,
            SurfaceMaterial.borderWidth(ChatBubbleMaterial(style = BubbleStyle.OUTLINED))
        )
        assertEquals(
            0.dp,
            SurfaceMaterial.borderWidth(ChatBubbleMaterial(style = BubbleStyle.SOLID))
        )
        assertEquals(
            0.dp,
            SurfaceMaterial.borderWidth(
                ChatBubbleMaterial(style = BubbleStyle.OUTLINED, borderDp = 0.dp)
            )
        )
        assertEquals(
            2.dp,
            SurfaceMaterial.borderWidth(
                ChatBubbleMaterial(style = BubbleStyle.SOLID, borderDp = 2.dp)
            )
        )
        assertEquals(
            RoundedCornerShape(18.dp),
            SurfaceMaterial.bubbleShape(
                ChatBubbleMaterial(cornerDp = 18.dp)
            )
        )
    }

    @Test
    fun componentBorderHonorsZeroNoneAndFallbackWidth() {
        val borderFallback = Color(0xFF808080)
        assertNull(
            resolveAppearanceBorderSpec(
                mode = null,
                borderDp = 0f,
                borderColor = "#FF0000",
                borderEndColor = null,
                borderOpacity = 1f,
                edge = AppearanceEdge.COMPONENT,
                fallbackColor = borderFallback,
                fallbackWidthDp = 1f
            )
        )
        assertNull(
            resolveAppearanceBorderSpec(
                mode = "none",
                borderDp = 2f,
                borderColor = "#FF0000",
                borderEndColor = null,
                borderOpacity = 1f,
                edge = AppearanceEdge.COMPONENT,
                fallbackColor = borderFallback,
                fallbackWidthDp = 1f
            )
        )
        // Default componentMaterial fallbackWidth is 0 dp: a tint-only override adds no border.
        assertNull(
            resolveAppearanceBorderSpec(
                mode = null,
                borderDp = null,
                borderColor = null,
                borderEndColor = null,
                borderOpacity = null,
                edge = AppearanceEdge.COMPONENT,
                fallbackColor = borderFallback,
                fallbackWidthDp = 0f
            )
        )
        // Composer/outlined bubbles pass their original width explicitly.
        val originalWidth = resolveAppearanceBorderSpec(
            mode = null,
            borderDp = null,
            borderColor = null,
            borderEndColor = null,
            borderOpacity = null,
            edge = AppearanceEdge.COMPONENT,
            fallbackColor = borderFallback,
            fallbackWidthDp = 1f
        )
        assertNotNull(originalWidth)
        assertEquals(1f, originalWidth!!.widthDp, delta)
        assertEquals(AppearanceBorderMode.OUTLINE, originalWidth.renderMode)
        assertEquals(borderFallback, originalWidth.startColor)
    }
}
