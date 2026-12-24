package ai.antigem.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ComponentMaterialTest {
    private val delta = 0.0001f
    private val fallback = Color(0xFF336699)

    @Test
    fun componentFillUsesTintColorAndTintOpacity() {
        val fill = resolveComponentFill(
            tintColor = "#112233",
            tintOpacity = 0.5f,
            fallbackFill = fallback
        )
        assertEquals(Color(0xFF112233).copy(alpha = 0.5f), fill)
        assertEquals(0.5f, fill.alpha, delta)

        val opaque = resolveComponentFill(
            tintColor = "#FF0000",
            tintOpacity = null,
            fallbackFill = fallback
        )
        assertEquals(Color(0xFFFF0000), opaque)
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
        assertEquals(
            0f,
            resolveComponentFill(tintColor = "#112233", tintOpacity = 0f, fallbackFill = fallback)
                .alpha,
            delta
        )
        assertEquals(
            0f,
            resolveComponentFill(tintColor = "#112233", tintOpacity = -2f, fallbackFill = fallback)
                .alpha,
            delta
        )
        assertEquals(
            1f,
            resolveComponentFill(tintColor = "#112233", tintOpacity = 4f, fallbackFill = fallback)
                .alpha,
            delta
        )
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
    fun componentBorderHonorsExplicitZeroNoneAndAdaptiveOneDpFallback() {
        val fallback = Color(0xFF808080)
        val zero = resolveAppearanceBorderSpec(
            mode = null,
            borderDp = 0f,
            borderColor = "#FF0000",
            borderEndColor = null,
            borderOpacity = 1f,
            edge = AppearanceEdge.COMPONENT,
            fallbackColor = fallback,
            fallbackWidthDp = 1f
        )
        assertNull(zero)

        val none = resolveAppearanceBorderSpec(
            mode = "none",
            borderDp = 2f,
            borderColor = "#FF0000",
            borderEndColor = null,
            borderOpacity = 1f,
            edge = AppearanceEdge.COMPONENT,
            fallbackColor = fallback,
            fallbackWidthDp = 1f
        )
        assertNull(none)

        val adaptiveFallback = resolveAppearanceBorderSpec(
            mode = null,
            borderDp = null,
            borderColor = null,
            borderEndColor = null,
            borderOpacity = null,
            edge = AppearanceEdge.COMPONENT,
            fallbackColor = fallback,
            fallbackWidthDp = 1f
        )
        assertNotNull(adaptiveFallback)
        assertEquals(1f, adaptiveFallback!!.widthDp, delta)
        assertEquals(AppearanceBorderMode.OUTLINE, adaptiveFallback.renderMode)
        assertEquals(fallback, adaptiveFallback.startColor)
    }
}
