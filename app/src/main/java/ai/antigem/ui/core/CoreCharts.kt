package ai.antigem.ui.core

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Chart drawings for the Core panel. Everything is plain Compose [Canvas]: no chart library, no new
 * dependency. Each chart takes a [contentDescription] for TalkBack (a readable summary is used when
 * the caller passes none) and sizes itself from the width it is given, so the same chart works in a
 * narrow phone panel and in a wide docked pane.
 */

/** One slice of [DonutRingChart]. Slices share one total, so [value] can be any positive unit (counts, tokens). */
@Immutable
data class RingSegment(val value: Float, val color: Color, val label: String? = null)

/** One series of a [StackedBarChart] day: its [value], its [color] and the harness [label] for TalkBack. */
@Immutable
data class StackedValue(val value: Float, val color: Color, val label: String? = null)

/** One day of [StackedBarChart]: the x-axis [label] and the stacked [values], drawn bottom to top. */
@Immutable
data class StackedDay(val label: String, val values: List<StackedValue>)

/**
 * A small line chart drawn on [Canvas], with an optional gradient fill under the line.
 * Values are normalized to their own min..max, so any unit works. A flat series draws a centered line.
 *
 * @param lineWidth stroke width of the line.
 * @param fill draw the soft gradient under the line.
 * @param contentDescription what TalkBack reads; defaults to a summary of [values].
 */
@Composable
fun SparklineChart(
    values: List<Float>,
    color: Color,
    modifier: Modifier = Modifier,
    lineWidth: Dp = 2.dp,
    fill: Boolean = true,
    contentDescription: String? = null
) {
    val spoken = contentDescription ?: "Trend: " + values.joinToString(", ") { chartValueText(it) }
    Canvas(modifier.clearAndSetSemantics { this.contentDescription = spoken }) {
        if (values.isEmpty()) return@Canvas
        val pad = lineWidth.toPx() / 2f
        val usableHeight = (size.height - pad * 2f).coerceAtLeast(0f)
        val step = if (values.size > 1) (size.width - pad * 2f) / (values.size - 1) else 0f
        val minValue = values.min()
        val maxValue = values.max()
        val span = maxValue - minValue
        fun offsetAt(index: Int): Offset {
            val fraction = if (span <= 0f) 0.5f else (values[index] - minValue) / span
            return Offset(pad + index * step, pad + (1f - fraction) * usableHeight)
        }
        if (values.size == 1) {
            drawCircle(color, radius = pad.coerceAtLeast(1f), center = Offset(size.width / 2f, size.height / 2f))
            return@Canvas
        }
        val line = Path().apply {
            val first = offsetAt(0)
            moveTo(first.x, first.y)
            for (index in 1 until values.size) {
                val point = offsetAt(index)
                lineTo(point.x, point.y)
            }
        }
        if (fill) {
            val area = Path().apply {
                addPath(line)
                lineTo(size.width - pad, size.height)
                lineTo(pad, size.height)
                close()
            }
            drawPath(
                area,
                Brush.verticalGradient(
                    listOf(color.copy(alpha = 0.25f), color.copy(alpha = 0f)),
                    startY = 0f,
                    endY = size.height
                )
            )
        }
        drawPath(line, color, style = Stroke(width = lineWidth.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/**
 * Small rounded bars drawn on [Canvas], one per value, scaled to the largest value.
 * Zero and negative values draw nothing.
 *
 * @param gap space between bars.
 * @param cornerRadius rounding of each bar.
 * @param contentDescription what TalkBack reads; defaults to a summary of [values].
 */
@Composable
fun MiniBarsChart(
    values: List<Float>,
    color: Color,
    modifier: Modifier = Modifier,
    gap: Dp = 3.dp,
    cornerRadius: Dp = 1.5.dp,
    contentDescription: String? = null
) {
    val spoken = contentDescription ?: "Bars: " + values.joinToString(", ") { chartValueText(it) }
    Canvas(modifier.clearAndSetSemantics { this.contentDescription = spoken }) {
        if (values.isEmpty()) return@Canvas
        val maxValue = values.max().takeIf { it > 0f } ?: return@Canvas
        val gapPx = gap.toPx()
        val barWidth = (size.width - gapPx * (values.size - 1)) / values.size
        if (barWidth <= 0f) return@Canvas
        val radius = CornerRadius(cornerRadius.toPx())
        values.forEachIndexed { index, value ->
            val fraction = (value / maxValue).coerceIn(0f, 1f)
            if (fraction <= 0f) return@forEachIndexed
            val barHeight = fraction * size.height
            drawRoundRect(
                color = color,
                topLeft = Offset(index * (barWidth + gapPx), size.height - barHeight),
                size = Size(barWidth, barHeight),
                cornerRadius = radius
            )
        }
    }
}

/**
 * A ring chart drawn on [Canvas] with [centerLabel] and [centerSubLabel] in the middle
 * (Memory: Always / global passive / project around the total).
 * Slices keep a small gap so neighboring colors stay apart.
 *
 * @param ringSize diameter of the ring.
 * @param ringWidth thickness of the ring.
 * @param gapDegrees gap between slices; ignored for a single slice.
 * @param contentDescription what TalkBack reads; defaults to the center labels and each labeled slice.
 */
@Composable
fun DonutRingChart(
    segments: List<RingSegment>,
    centerLabel: String,
    centerSubLabel: String,
    modifier: Modifier = Modifier,
    ringSize: Dp = 96.dp,
    ringWidth: Dp = 9.dp,
    gapDegrees: Float = 3f,
    trackColor: Color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
    centerLabelColor: Color = MaterialTheme.colorScheme.onSurface,
    centerSubLabelColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    contentDescription: String? = null
) {
    val spoken = contentDescription ?: buildString {
        append(centerLabel)
        if (centerSubLabel.isNotBlank()) append(", ").append(centerSubLabel)
        segments.forEach { segment ->
            if (segment.value > 0f) {
                segment.label?.let { append(", ").append(it) }
                append(" ").append(chartValueText(segment.value))
            }
        }
    }
    Box(
        modifier.size(ringSize).clearAndSetSemantics { this.contentDescription = spoken },
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.matchParentSize()) {
            val strokeWidth = ringWidth.toPx()
            val inset = strokeWidth / 2f
            val arcSize = Size(size.width - strokeWidth, size.height - strokeWidth)
            val stroke = Stroke(width = strokeWidth, cap = StrokeCap.Round)
            drawArc(
                color = trackColor,
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = stroke
            )
            val total = segments.sumOf { it.value.coerceAtLeast(0f).toDouble() }.toFloat()
            if (total <= 0f) return@Canvas
            val gap = if (segments.count { it.value > 0f } > 1) gapDegrees else 0f
            var start = -90f
            segments.forEach { segment ->
                if (segment.value <= 0f) return@forEach
                val sweep = segment.value / total * 360f
                drawArc(
                    color = segment.color,
                    startAngle = start + gap / 2f,
                    sweepAngle = (sweep - gap).coerceAtLeast(0.5f),
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = stroke
                )
                start += sweep
            }
        }
        Column(
            Modifier.padding(horizontal = ringWidth + 2.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                centerLabel,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = centerLabelColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (centerSubLabel.isNotBlank()) {
                Text(
                    centerSubLabel,
                    fontSize = 9.5.sp,
                    color = centerSubLabelColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

/**
 * A contributions-style heatmap drawn on [Canvas]: 7 day columns per week row (oldest week first).
 * [days] is indexed as `week * 7 + weekday`, so 28 values fill 4 weeks; missing entries draw as empty.
 * Cell opacity follows the value against the largest one. Cells cap at [maxCellSize], so the grid
 * stays a compact, scannable card instead of stretching to the panel width.
 *
 * @param weeks number of week rows.
 * @param gap space between cells.
 * @param maxCellSize the largest side of one cell; the grid is centered when the row is wider.
 * @param emptyColor color of a day with no activity.
 * @param contentDescription what TalkBack reads; defaults to a summary of [days].
 */
@Composable
fun ActivityHeatmap(
    days: List<Int>,
    accent: Color,
    modifier: Modifier = Modifier,
    weeks: Int = 4,
    gap: Dp = 4.dp,
    cornerRadius: Dp = 3.dp,
    maxCellSize: Dp = 26.dp,
    emptyColor: Color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
    contentDescription: String? = null
) {
    val spoken = contentDescription ?: "Activity, last $weeks weeks: " +
        "${days.count { it > 0 }} active days, ${days.sumOf { it.coerceAtLeast(0) }} total"
    BoxWithConstraints(
        modifier.fillMaxWidth().clearAndSetSemantics { this.contentDescription = spoken },
        contentAlignment = Alignment.Center
    ) {
        val columns = 7
        val rows = weeks.coerceAtLeast(1)
        val widthCell = (maxWidth - gap * (columns - 1).toFloat()) / columns.toFloat()
        val cell = minOf(widthCell, maxCellSize).coerceAtLeast(0.dp)
        val gridWidth = cell * columns.toFloat() + gap * (columns - 1).toFloat()
        val gridHeight = cell * rows.toFloat() + gap * (rows - 1).toFloat()
        Canvas(Modifier.width(gridWidth).height(gridHeight)) {
            if (size.width <= 0f || size.height <= 0f) return@Canvas
            val gapPx = gap.toPx()
            val cellSize = (size.width - gapPx * (columns - 1)) / columns
            if (cellSize <= 0f) return@Canvas
            val maxValue = days.maxOrNull()?.coerceAtLeast(1) ?: 1
            val radius = CornerRadius(cornerRadius.toPx())
            for (row in 0 until rows) {
                for (column in 0 until columns) {
                    val value = days.getOrElse(row * 7 + column) { 0 }
                    val color = if (value <= 0) {
                        emptyColor
                    } else {
                        accent.copy(alpha = 0.18f + 0.82f * (value.toFloat() / maxValue))
                    }
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(column * (cellSize + gapPx), row * (cellSize + gapPx)),
                        size = Size(cellSize, cellSize),
                        cornerRadius = radius
                    )
                }
            }
        }
    }
}

/**
 * Stacked bars drawn on [Canvas], one bar per day (Activity: tokens per harness over 7 days),
 * with the day labels under the chart. Segments are drawn bottom to top in the order given.
 *
 * @param barHeight height of the bars themselves.
 * @param barGapFraction share of each day slot left empty between bars (0..0.9).
 * @param cornerRadius rounding of the top of each bar.
 * @param contentDescription what TalkBack reads; defaults to a summary of every day and series.
 */
@Composable
fun StackedBarChart(
    days: List<StackedDay>,
    modifier: Modifier = Modifier,
    barHeight: Dp = 96.dp,
    barGapFraction: Float = 0.3f,
    cornerRadius: Dp = 3.dp,
    baselineColor: Color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
    labelColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    showLabels: Boolean = true,
    contentDescription: String? = null
) {
    val spoken = contentDescription ?: buildString {
        append("Stacked bars. ")
        days.forEach { day ->
            append(day.label).append(": ")
            append(day.values.joinToString(", ") { (it.label ?: "value") + " " + chartValueText(it.value) })
            append(". ")
        }
    }
    Column(modifier.clearAndSetSemantics { this.contentDescription = spoken }) {
        Canvas(Modifier.fillMaxWidth().height(barHeight)) {
            if (days.isEmpty()) return@Canvas
            val maxTotal = days
                .maxOf { day -> day.values.sumOf { it.value.coerceAtLeast(0f).toDouble() }.toFloat() }
                .takeIf { it > 0f } ?: return@Canvas
            val slot = size.width / days.size
            val barWidth = slot * (1f - barGapFraction.coerceIn(0f, 0.9f))
            if (barWidth <= 0f) return@Canvas
            val radius = CornerRadius(cornerRadius.toPx())
            days.forEachIndexed { index, day ->
                val total = day.values.sumOf { it.value.coerceAtLeast(0f).toDouble() }.toFloat()
                if (total <= 0f) return@forEachIndexed
                val left = index * slot + (slot - barWidth) / 2f
                val totalHeight = total / maxTotal * size.height
                val bar = RoundRect(
                    left = left,
                    top = size.height - totalHeight,
                    right = left + barWidth,
                    bottom = size.height,
                    radiusX = radius.x,
                    radiusY = radius.y
                )
                clipPath(Path().apply { addRoundRect(bar) }) {
                    var bottom = size.height
                    day.values.forEach { value ->
                        val part = value.value.coerceAtLeast(0f)
                        if (part <= 0f) return@forEach
                        val partHeight = part / maxTotal * size.height
                        drawRect(
                            color = value.color,
                            topLeft = Offset(left, bottom - partHeight),
                            size = Size(barWidth, partHeight)
                        )
                        bottom -= partHeight
                    }
                }
            }
            drawLine(
                color = baselineColor,
                start = Offset(0f, size.height),
                end = Offset(size.width, size.height),
                strokeWidth = 1.dp.toPx()
            )
        }
        if (showLabels && days.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                days.forEach { day ->
                    Text(
                        day.label,
                        modifier = Modifier.weight(1f),
                        fontSize = 9.5.sp,
                        color = labelColor,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/** "41", "1.8" for TalkBack and chart summaries: one decimal at most, no locale-dependent separators. */
private fun chartValueText(value: Float): String {
    val rounded = kotlin.math.round(value * 10f) / 10f
    return if (rounded % 1f == 0f) rounded.toLong().toString() else rounded.toString()
}
