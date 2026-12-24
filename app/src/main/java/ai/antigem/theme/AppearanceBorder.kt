package ai.antigem.theme

import android.os.Build
import android.view.RoundedCorner
import android.view.View
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.max

/** Which part of a surface an appearance border is decorating. */
enum class AppearanceEdge { HEADER, DRAWER, COMPONENT }

/** The resolved border drawing mode. Null style mode defaults to [ADAPTIVE]. */
internal enum class AppearanceBorderMode {
    NONE,
    SEPARATOR,
    OUTLINE,
    INNER_GLOW,
    GRADIENT,
    ADAPTIVE
}

/** Rounded corner radii (px) reported by the platform, used to keep drawer-end lines off hardware corners. */
internal data class AppearanceCornerInsets(
    val topLeft: Float = 0f,
    val topRight: Float = 0f,
    val bottomLeft: Float = 0f,
    val bottomRight: Float = 0f
)

/** One inset border line in local coordinates. */
internal data class AppearanceBorderLine(
    val start: Offset,
    val end: Offset,
    val strokeWidth: Float,
    val horizontal: Boolean
)

/** Resolved visual parameters for one appearance border. */
internal data class AppearanceBorderSpec(
    val mode: AppearanceBorderMode,
    val renderMode: AppearanceBorderMode,
    val widthDp: Float,
    val startColor: Color,
    val endColor: Color
)

private val HEX_COLOR = Regex("^#[0-9a-fA-F]{6}$")
private val ACTIVE_MODE_TOKENS = setOf(
    "separator",
    "outline",
    "inner_glow",
    "gradient",
    "adaptive"
)

/**
 * Reusable border drawn after the content of a surface, clipped to [shape] with an inset stroke.
 *
 * No line is ever drawn on a physical screen edge: [AppearanceEdge.HEADER] draws only its bottom
 * line, [AppearanceEdge.DRAWER] draws only its exposed end (right in LTR, left in RTL), and
 * [AppearanceEdge.COMPONENT] draws an inset outline (or its bottom separator). Adaptive mode uses
 * an outline for components and a separator for header/drawer edges. `style.borderDp == 0` or
 * mode `none` disables the border; a missing width falls back to [fallbackWidth], or 1 dp when an
 * active mode is explicitly set. Only the border is drawn: no layout or content is changed.
 */
@Composable
fun Modifier.appearanceBorder(
    style: SurfaceStyle?,
    edge: AppearanceEdge,
    shape: Shape,
    fallbackColor: Color,
    fallbackWidth: Dp = 0.dp
): Modifier {
    val view = LocalView.current
    val spec = resolveAppearanceBorderSpec(
        mode = style?.borderMode,
        borderDp = style?.borderDp,
        borderColor = style?.borderColor,
        borderEndColor = style?.borderEndColor,
        borderOpacity = style?.borderOpacity,
        edge = edge,
        fallbackColor = fallbackColor,
        fallbackWidthDp = fallbackWidth.value
    ) ?: return this
    return this.drawWithContent {
        drawContent()
        drawAppearanceBorder(
            spec = spec,
            edge = edge,
            shape = shape,
            cornerInsets = readHardwareCornerInsets(view)
        )
    }
}

/** Resolves the border mode token; null, blank and unknown tokens default to [AppearanceBorderMode.ADAPTIVE]. */
internal fun resolveAppearanceBorderMode(value: String?): AppearanceBorderMode =
    when (value?.trim()?.lowercase()) {
        "none" -> AppearanceBorderMode.NONE
        "separator" -> AppearanceBorderMode.SEPARATOR
        "outline" -> AppearanceBorderMode.OUTLINE
        "inner_glow", "inner-glow" -> AppearanceBorderMode.INNER_GLOW
        "gradient" -> AppearanceBorderMode.GRADIENT
        else -> AppearanceBorderMode.ADAPTIVE
    }

/** Adaptive resolves to an outline on components and a separator on header/drawer edges. */
internal fun resolveAppearanceBorderRenderMode(
    mode: AppearanceBorderMode,
    edge: AppearanceEdge
): AppearanceBorderMode = when (mode) {
    AppearanceBorderMode.ADAPTIVE ->
        if (edge == AppearanceEdge.COMPONENT) AppearanceBorderMode.OUTLINE
        else AppearanceBorderMode.SEPARATOR
    else -> mode
}

/** Parses a `#RRGGBB` border color, or returns null for anything else. */
internal fun parseAppearanceBorderColor(value: String?): Color? {
    val text = value?.trim() ?: return null
    if (!HEX_COLOR.matches(text)) return null
    val rgb = text.substring(1).toLong(16)
    return Color((0xFF000000L or rgb).toInt())
}

/**
 * Resolves all border fields (mode, width, start/end color and opacity) into a drawable spec, or
 * null when the border is disabled or fully transparent.
 */
internal fun resolveAppearanceBorderSpec(
    mode: String?,
    borderDp: Float?,
    borderColor: String?,
    borderEndColor: String?,
    borderOpacity: Float?,
    edge: AppearanceEdge,
    fallbackColor: Color,
    fallbackWidthDp: Float
): AppearanceBorderSpec? {
    val resolvedMode = resolveAppearanceBorderMode(mode)
    if (resolvedMode == AppearanceBorderMode.NONE) return null
    val widthDp = when {
        borderDp != null && borderDp.isFinite() ->
            borderDp.coerceIn(SurfaceStyle.BORDER_DP_MIN, SurfaceStyle.BORDER_DP_MAX)
        fallbackWidthDp.isFinite() && fallbackWidthDp > 0f -> fallbackWidthDp
        mode?.trim()?.lowercase() in ACTIVE_MODE_TOKENS -> 1f
        else -> 0f
    }
    if (widthDp <= 0f) return null
    val opacity = borderOpacity
        ?.takeIf { it.isFinite() }
        ?.coerceIn(0f, 1f)
        ?: 1f
    if (opacity <= 0f) return null
    val baseStart = parseAppearanceBorderColor(borderColor) ?: fallbackColor
    val baseEnd = parseAppearanceBorderColor(borderEndColor) ?: baseStart
    val startColor = baseStart.copy(alpha = baseStart.alpha * opacity)
    val endColor = baseEnd.copy(alpha = baseEnd.alpha * opacity)
    if (startColor.alpha <= 0f && endColor.alpha <= 0f) return null
    return AppearanceBorderSpec(
        mode = resolvedMode,
        renderMode = resolveAppearanceBorderRenderMode(resolvedMode, edge),
        widthDp = widthDp,
        startColor = startColor,
        endColor = endColor
    )
}

/**
 * Pure geometry for the single line of a header, drawer or component separator, kept fully inside
 * the viewport (inset by half the stroke). A drawer's exposed end is right in LTR and left in RTL,
 * and its ends are additionally inset by the hardware corner radius on that physical side.
 */
internal fun appearanceBorderLine(
    edge: AppearanceEdge,
    viewportWidth: Float,
    viewportHeight: Float,
    rtl: Boolean,
    strokeWidth: Float,
    cornerInsets: AppearanceCornerInsets = AppearanceCornerInsets()
): AppearanceBorderLine? {
    if (!viewportWidth.isFinite() || viewportWidth <= 0f) return null
    if (!viewportHeight.isFinite() || viewportHeight <= 0f) return null
    if (!strokeWidth.isFinite() || strokeWidth <= 0f) return null
    val half = strokeWidth / 2f
    return when (edge) {
        AppearanceEdge.HEADER, AppearanceEdge.COMPONENT -> {
            val left = half.coerceAtMost(viewportWidth / 2f)
            val right = viewportWidth - left
            val y = (viewportHeight - half).coerceAtLeast(0f)
            if (right <= left) null
            else AppearanceBorderLine(
                start = Offset(left, y),
                end = Offset(right, y),
                strokeWidth = strokeWidth,
                horizontal = true
            )
        }
        AppearanceEdge.DRAWER -> {
            val x = if (rtl) half else viewportWidth - half
            val topCorner = if (rtl) cornerInsets.topLeft else cornerInsets.topRight
            val bottomCorner = if (rtl) cornerInsets.bottomLeft else cornerInsets.bottomRight
            val top = max(half, topCorner)
            val bottom = viewportHeight - max(half, bottomCorner)
            if (bottom <= top) null
            else AppearanceBorderLine(
                start = Offset(x, top),
                end = Offset(x, bottom),
                strokeWidth = strokeWidth,
                horizontal = false
            )
        }
    }
}

private fun DrawScope.drawAppearanceBorder(
    spec: AppearanceBorderSpec,
    edge: AppearanceEdge,
    shape: Shape,
    cornerInsets: AppearanceCornerInsets
) {
    if (size.width <= 0f || size.height <= 0f) return
    val strokePx = spec.widthDp.dp.toPx()
    if (!strokePx.isFinite() || strokePx <= 0f) return
    val outline = shape.createOutline(size, layoutDirection, this)
    val path = Path().apply { addOutline(outline) }
    val gradient = spec.mode == AppearanceBorderMode.GRADIENT
    when (spec.renderMode) {
        AppearanceBorderMode.NONE -> return
        AppearanceBorderMode.INNER_GLOW -> {
            if (edge == AppearanceEdge.COMPONENT) {
                drawShapeInnerGlow(path, strokePx, spec.startColor)
            } else {
                drawEdgeInnerGlow(
                    path = path,
                    edge = edge,
                    strokePx = strokePx,
                    color = spec.startColor,
                    cornerInsets = cornerInsets
                )
            }
        }
        AppearanceBorderMode.OUTLINE,
        AppearanceBorderMode.GRADIENT,
        AppearanceBorderMode.SEPARATOR -> {
            if (edge == AppearanceEdge.COMPONENT &&
                spec.renderMode != AppearanceBorderMode.SEPARATOR
            ) {
                drawShapeOutline(
                    path = path,
                    strokePx = strokePx,
                    color = spec.startColor,
                    gradient = if (gradient) {
                        Brush.linearGradient(
                            colors = listOf(spec.startColor, spec.endColor),
                            start = Offset(0f, 0f),
                            end = Offset(size.width, size.height)
                        )
                    } else null
                )
            } else {
                drawEdgeLine(
                    path = path,
                    edge = edge,
                    strokePx = strokePx,
                    startColor = spec.startColor,
                    endColor = spec.endColor,
                    gradient = gradient,
                    cornerInsets = cornerInsets
                )
            }
        }
        AppearanceBorderMode.ADAPTIVE -> Unit
    }
}

private fun DrawScope.drawShapeOutline(
    path: Path,
    strokePx: Float,
    color: Color,
    gradient: Brush?
) {
    val stroke = Stroke(
        width = strokePx * 2f,
        cap = StrokeCap.Butt,
        join = StrokeJoin.Round
    )
    // The path follows the shape edge; clipping to the shape keeps only the inner half of the
    // doubled stroke, so the visible stroke is inset by exactly strokePx.
    clipPath(path) {
        if (gradient != null) {
            drawPath(path = path, brush = gradient, style = stroke)
        } else {
            drawPath(path = path, color = color, style = stroke)
        }
    }
}

private fun DrawScope.drawEdgeLine(
    path: Path,
    edge: AppearanceEdge,
    strokePx: Float,
    startColor: Color,
    endColor: Color,
    gradient: Boolean,
    cornerInsets: AppearanceCornerInsets
) {
    val line = appearanceBorderLine(
        edge = edge,
        viewportWidth = size.width,
        viewportHeight = size.height,
        rtl = layoutDirection == LayoutDirection.Rtl,
        strokeWidth = strokePx,
        cornerInsets = cornerInsets
    ) ?: return
    clipPath(path) {
        if (gradient) {
            val brush = if (line.horizontal) {
                Brush.horizontalGradient(
                    colors = listOf(startColor, endColor),
                    startX = line.start.x,
                    endX = line.end.x
                )
            } else {
                Brush.verticalGradient(
                    colors = listOf(startColor, endColor),
                    startY = line.start.y,
                    endY = line.end.y
                )
            }
            drawLine(
                brush = brush,
                start = line.start,
                end = line.end,
                strokeWidth = strokePx,
                cap = StrokeCap.Butt
            )
        } else {
            drawLine(
                color = startColor,
                start = line.start,
                end = line.end,
                strokeWidth = strokePx,
                cap = StrokeCap.Butt
            )
        }
    }
}

private fun DrawScope.drawShapeInnerGlow(path: Path, strokePx: Float, color: Color) {
    // A constant number of inset strokes: soft falloff without saveLayer or blur.
    val bands = arrayOf(
        floatArrayOf(3f, 0.16f),
        floatArrayOf(2f, 0.28f),
        floatArrayOf(1f, 0.55f)
    )
    clipPath(path) {
        for ((scale, alpha) in bands) {
            drawPath(
                path = path,
                color = color.copy(alpha = color.alpha * alpha),
                style = Stroke(
                    width = strokePx * scale * 2f,
                    cap = StrokeCap.Butt,
                    join = StrokeJoin.Round
                )
            )
        }
    }
}

private fun DrawScope.drawEdgeInnerGlow(
    path: Path,
    edge: AppearanceEdge,
    strokePx: Float,
    color: Color,
    cornerInsets: AppearanceCornerInsets
) {
    val line = appearanceBorderLine(
        edge = edge,
        viewportWidth = size.width,
        viewportHeight = size.height,
        rtl = layoutDirection == LayoutDirection.Rtl,
        strokeWidth = strokePx,
        cornerInsets = cornerInsets
    ) ?: return
    val glow = (strokePx * 4f).coerceAtLeast(1f)
    clipPath(path) {
        if (line.horizontal) {
            val band = glow.coerceAtMost(size.height)
            val top = size.height - band
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(Color.Transparent, color),
                    startY = top,
                    endY = size.height
                ),
                topLeft = Offset(line.start.x, top),
                size = Size((line.end.x - line.start.x).coerceAtLeast(0f), band)
            )
        } else {
            val band = glow.coerceAtMost(size.width)
            val onLeft = line.start.x <= size.width / 2f
            if (onLeft) {
                drawRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(color, Color.Transparent),
                        startX = 0f,
                        endX = band
                    ),
                    topLeft = Offset(0f, line.start.y),
                    size = Size(band, (line.end.y - line.start.y).coerceAtLeast(0f))
                )
            } else {
                val left = size.width - band
                drawRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(Color.Transparent, color),
                        startX = left,
                        endX = size.width
                    ),
                    topLeft = Offset(left, line.start.y),
                    size = Size(band, (line.end.y - line.start.y).coerceAtLeast(0f))
                )
            }
        }
    }
}

private fun readHardwareCornerInsets(view: View): AppearanceCornerInsets {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return AppearanceCornerInsets()
    return readHardwareCornerInsetsApi31(view)
}

@RequiresApi(Build.VERSION_CODES.S)
private fun readHardwareCornerInsetsApi31(view: View): AppearanceCornerInsets {
    return try {
        val insets = view.rootWindowInsets ?: return AppearanceCornerInsets()
        AppearanceCornerInsets(
            topLeft = insets.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)
                ?.radius?.toFloat() ?: 0f,
            topRight = insets.getRoundedCorner(RoundedCorner.POSITION_TOP_RIGHT)
                ?.radius?.toFloat() ?: 0f,
            bottomLeft = insets.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_LEFT)
                ?.radius?.toFloat() ?: 0f,
            bottomRight = insets.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_RIGHT)
                ?.radius?.toFloat() ?: 0f
        )
    } catch (_: Throwable) {
        AppearanceCornerInsets()
    }
}
