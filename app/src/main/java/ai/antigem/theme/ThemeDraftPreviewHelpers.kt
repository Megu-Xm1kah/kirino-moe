package ai.antigem.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Preview-only resolution helpers. They read the unsaved draft [ThemeAppearance] and never touch ThemeManager or
 * the active window theme.
 */
internal data class PreviewComponent(
    /** Effective style to draw for this component, or null when it has nothing to show. */
    val style: SurfaceStyle?,
    val material: SurfaceMaterialSpec,
    val tint: Color?
)

/**
 * Resolves a component style from a draft appearance.
 *
 * Top bar, composer, bubbles and terminal inherit their base surface through [ThemeAppearance.componentStyle].
 * Sidebar child components (header/row/footer) are layered over the already-materialized drawer surface, so
 * [rawOnly] keeps them transparent unless their raw component override actually exists.
 */
internal fun resolvePreviewComponent(
    appearance: ThemeAppearance?,
    key: String,
    rawOnly: Boolean = false
): PreviewComponent {
    if (appearance == null) return PreviewComponent(null, SurfaceMaterialSpec(), null)
    val raw = appearance.componentOverride(key)
    if (rawOnly && raw == null) return PreviewComponent(null, SurfaceMaterialSpec(), null)
    val style = if (rawOnly) raw else appearance.componentStyle(key)
    return PreviewComponent(
        style = style,
        material = DrawerBackdrop.materialOf(style),
        tint = DrawerBackdrop.tintColorOf(style)
    )
}

/** Bubble drawing values for the preview, with border drawing left to [appearanceBorder]. */
internal fun previewBubbleMaterial(theme: AppTheme, bubblesStyle: SurfaceStyle?): ChatBubbleMaterial {
    val base = SurfaceMaterial.chatOf(theme)
    return base.copy(
        opacity = bubblesStyle?.opacity?.coerceIn(0f, 1f) ?: base.opacity,
        // Border is drawn by appearanceBorder so mode/colors/width stay identical to the real UI.
        borderDp = 0.dp,
        cornerDp = bubblesStyle?.cornerDp?.coerceIn(0f, 48f)?.dp ?: base.cornerDp
    )
}

/** Fill color requested by a preview component's material, or null when it should stay transparent. */
internal fun previewComponentFill(material: SurfaceMaterialSpec, fallbackFill: Color): Color? = when {
    material.opacity != null -> SurfaceMaterial.withOpacity(fallbackFill, material.opacity.coerceIn(0f, 1f))
    (material.blurDp ?: 0.dp) > 0.dp -> fallbackFill.copy(alpha = fallbackFill.alpha * 0.80f)
    else -> null
}

/** Paints a preview component's material fill then tint behind its content, clipped to [shape]. */
internal fun Modifier.previewComponentBackground(
    style: SurfaceStyle?,
    shape: Shape,
    fallbackFill: Color
): Modifier {
    if (style == null) return this
    val material = DrawerBackdrop.materialOf(style)
    val fill = previewComponentFill(material, fallbackFill)
    val tint = DrawerBackdrop.tintColorOf(style)
    if (fill == null && tint == null) return this
    return this.drawWithCache {
        val path = Path().apply { addOutline(shape.createOutline(size, layoutDirection, this@drawWithCache)) }
        onDrawBehind {
            if (fill != null) drawPath(path, fill)
            if (tint != null) drawPath(path, tint)
        }
    }
}

/**
 * Preview-only component material plus an adaptive component border. A null [component] style is a complete no-op
 * so transparent defaults and selected-row tints are preserved.
 */
@Composable
internal fun Modifier.previewAppearanceComponent(
    component: PreviewComponent,
    shape: Shape,
    fallbackFill: Color,
    borderFallbackColor: Color,
    fallbackBorderWidth: Dp = 0.dp
): Modifier {
    val style = component.style ?: return this
    return this
        .previewComponentBackground(style, shape, fallbackFill)
        .appearanceBorder(
            style = style,
            edge = AppearanceEdge.COMPONENT,
            shape = shape,
            fallbackColor = borderFallbackColor,
            fallbackWidth = fallbackBorderWidth
        )
}

/** Resolved font families and typography tuning for the preview's three text roles. */
internal data class PreviewFonts(
    val uiFamily: FontFamily?,
    val chatFamily: FontFamily?,
    val codeFamily: FontFamily,
    val uiTuning: FontTuning?,
    val chatTuning: FontTuning?,
    val codeTuning: FontTuning?
) {
    fun ui(style: TextStyle): TextStyle = style.withFontTuning(uiTuning, uiFamily)
    fun chat(style: TextStyle): TextStyle = style.withFontTuning(chatTuning, chatFamily)
    fun code(style: TextStyle): TextStyle = style.withFontTuning(codeTuning, codeFamily)
}
