package ai.antigem.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.ui.drawer.FocusDialog as Dialog
import androidx.compose.ui.window.DialogProperties
import ai.antigem.i18n.L
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/** HSV color with hue in degrees (0..360), saturation and value/brightness in 0..1. */
internal data class HsvColor(
    val hue: Float,
    val saturation: Float,
    val value: Float
)

private const val DEFAULT_COLOR_HEX = "#FFFFFF"

/** A compact current-color button that opens the localized HSV color wheel dialog. */
@Composable
internal fun AppearanceColorWheel(
    value: String?,
    label: String,
    onChange: (String) -> Unit
) {
    var dialogOpen by remember { mutableStateOf(false) }
    val normalized = normalizeHexColor(value)
    val swatch = parseHexColor(normalized) ?: Color.Transparent
    val outline = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.25f)
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(
                onClickLabel = L.settings.themeAppearance.colorWheelPick
            ) { dialogOpen = true }
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = if (normalized != null) "$label, $normalized" else label
            }
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(swatch)
                .border(1.dp, outline, CircleShape)
        )
        Text(
            text = label,
            fontSize = 12.5.sp,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (normalized != null) {
            Text(
                text = normalized,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                maxLines = 1
            )
        }
    }
    if (dialogOpen) {
        AppearanceColorWheelDialog(
            initialHex = normalized,
            label = label,
            onChange = onChange,
            onDismiss = { dialogOpen = false }
        )
    }
}

@Composable
private fun AppearanceColorWheelDialog(
    initialHex: String?,
    label: String,
    onChange: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val startHex = initialHex ?: DEFAULT_COLOR_HEX
    val startHsv = remember(startHex) { hsvForHex(startHex) }
    var hue by remember(startHex) { mutableFloatStateOf(startHsv.hue) }
    var saturation by remember(startHex) { mutableFloatStateOf(startHsv.saturation) }
    var brightness by remember(startHex) { mutableFloatStateOf(startHsv.value) }
    var hexText by remember(startHex) { mutableStateOf(startHex) }
    val validHex = normalizeHexColor(hexText)
    val oldColor = parseHexColor(startHex) ?: Color.Transparent
    val newColor = validHex?.let { parseHexColor(it) } ?: hsvToColor(HsvColor(hue, saturation, brightness))
    val brightnessPercent = (brightness * 100f).roundToInt().coerceIn(0, 100)
    val pickFromWheel: (HsvColor) -> Unit = { picked ->
        hue = picked.hue
        saturation = picked.saturation
        hexText = hsvToHex(HsvColor(picked.hue, picked.saturation, brightness))
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            contentAlignment = Alignment.Center
        ) {
            val maxDialogHeight = maxHeight
            val compact = maxDialogHeight < 520.dp
            val preferredWheel = minOf(
                maxWidth,
                maxDialogHeight * 0.42f,
                if (compact) 136.dp else 184.dp
            )
            val wheelSize = preferredWheel.coerceAtLeast(minOf(96.dp, maxWidth))
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                tonalElevation = 2.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = maxDialogHeight)
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ColorPreviewSample(
                            label = L.settings.themeAppearance.colorWheelCurrent,
                            color = oldColor,
                            hex = startHex,
                            modifier = Modifier.weight(1f)
                        )
                        ColorPreviewSample(
                            label = L.settings.themeAppearance.colorWheelNew,
                            color = newColor,
                            hex = validHex ?: "--",
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        ColorWheelCanvas(
                            hue = hue,
                            saturation = saturation,
                            brightness = brightness,
                            wheelSize = wheelSize,
                            onPick = pickFromWheel
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = L.settings.themeAppearance.colorWheelBrightness,
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "$brightnessPercent%",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr)
                            )
                        }
                        Slider(
                            value = brightness,
                            onValueChange = { next ->
                                brightness = next.coerceIn(0f, 1f)
                                hexText = hsvToHex(HsvColor(hue, saturation, brightness))
                            },
                            valueRange = 0f..1f,
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics {
                                    contentDescription =
                                        L.settings.themeAppearance.colorWheelBrightnessValue(brightnessPercent)
                                    stateDescription = "$brightnessPercent%"
                                }
                        )
                    }
                    OutlinedTextField(
                        value = hexText,
                        onValueChange = { raw ->
                            val next = raw.take(7)
                            hexText = next
                            val normalized = normalizeHexColor(next)
                            if (normalized != null) {
                                val parsed = hsvForHex(normalized, fallbackHue = hue)
                                hue = parsed.hue
                                saturation = parsed.saturation
                                brightness = parsed.value
                            }
                        },
                        label = { Text(L.settings.themeAppearance.colorWheelHex) },
                        singleLine = true,
                        isError = hexText.isNotEmpty() && validHex == null,
                        supportingText = if (hexText.isNotEmpty() && validHex == null) {
                            { Text(L.settings.themeAppearance.colorWheelHexInvalid) }
                        } else null,
                        textStyle = LocalTextStyle.current.copy(
                            textAlign = TextAlign.Start,
                            textDirection = TextDirection.Ltr
                        ),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics {
                                contentDescription = L.settings.themeAppearance.colorWheelHex
                            }
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(onClick = onDismiss) {
                            Text(L.common.cancel)
                        }
                        Spacer(Modifier.width(8.dp))
                        Button(
                            onClick = {
                                val chosen = validHex ?: return@Button
                                onChange(chosen)
                                onDismiss()
                            },
                            enabled = validHex != null
                        ) {
                            Text(L.common.ok)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ColorPreviewSample(
    label: String,
    color: Color,
    hex: String,
    modifier: Modifier = Modifier
) {
    val textColor = if (color.luminance() > 0.5f) Color.Black else Color.White
    val outline = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.2f)
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(color)
            .border(1.dp, outline, RoundedCornerShape(10.dp))
            .padding(horizontal = 8.dp, vertical = 5.dp)
    ) {
        Text(
            text = label,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            color = textColor.copy(alpha = 0.85f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = hex,
            fontSize = 9.5.sp,
            color = textColor,
            maxLines = 1,
            style = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr)
        )
    }
}

@Composable
private fun ColorWheelCanvas(
    hue: Float,
    saturation: Float,
    brightness: Float,
    wheelSize: Dp,
    onPick: (HsvColor) -> Unit
) {
    val currentHue by rememberUpdatedState(hue)
    val currentOnPick by rememberUpdatedState(onPick)
    Canvas(
        modifier = Modifier
            .size(wheelSize)
            .clip(CircleShape)
            .semantics {
                contentDescription = L.settings.themeAppearance.colorWheelHueSaturationWheel
                stateDescription = "${hue.roundToInt()}° · ${(saturation * 100f).roundToInt()}%"
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val radius = minOf(size.width, size.height) / 2f
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val down = awaitFirstDown(requireUnconsumed = false)
                    currentOnPick(
                        hueSaturationAt(
                            position = down.position,
                            center = center,
                            radius = radius,
                            fallbackHue = currentHue
                        )
                    )
                    down.consume()
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        currentOnPick(
                            hueSaturationAt(
                                position = change.position,
                                center = center,
                                radius = radius,
                                fallbackHue = currentHue
                            )
                        )
                        change.consume()
                    }
                }
            }
    ) {
        val radius = minOf(size.width, size.height) / 2f
        val center = Offset(size.width / 2f, size.height / 2f)
        drawCircle(
            brush = Brush.sweepGradient(
                colors = listOf(
                    Color.Red,
                    Color.Yellow,
                    Color.Green,
                    Color.Cyan,
                    Color.Blue,
                    Color.Magenta,
                    Color.Red
                )
            ),
            radius = radius,
            center = center
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color.White, Color.White.copy(alpha = 0f)),
                center = center,
                radius = radius
            ),
            radius = radius,
            center = center
        )
        val marker = center + wheelPosition(hue, saturation, radius)
        drawCircle(
            color = Color.White,
            radius = 5.5.dp.toPx(),
            center = marker,
            style = Stroke(width = 2.dp.toPx())
        )
        drawCircle(
            color = Color.Black.copy(alpha = 0.35f),
            radius = 5.5.dp.toPx(),
            center = marker,
            style = Stroke(width = 1.dp.toPx())
        )
        drawCircle(
            color = hsvToColor(HsvColor(hue, saturation, brightness)),
            radius = 3.dp.toPx(),
            center = marker
        )
    }
}

/** Validates and normalizes a #RRGGBB value to uppercase; null when malformed. */
internal fun normalizeHexColor(value: String?): String? {
    val raw = value?.trim().orEmpty()
    if (raw.length != 7 || raw[0] != '#') return null
    for (index in 1 until raw.length) {
        val c = raw[index]
        val valid = (c in '0'..'9') || (c in 'a'..'f') || (c in 'A'..'F')
        if (!valid) return null
    }
    return raw.uppercase(Locale.ROOT)
}

/** Parses a #RRGGBB value into an opaque Compose color, or null when malformed. */
internal fun parseHexColor(value: String?): Color? {
    val normalized = normalizeHexColor(value) ?: return null
    val rgb = normalized.substring(1).toLong(16)
    return Color((0xFF000000L or rgb).toInt())
}

/** Normalizes an angle in degrees to the 0..360 range (360 maps to 0). */
internal fun normalizeHue(hue: Float): Float {
    if (!hue.isFinite()) return 0f
    val wrapped = hue % 360f
    return if (wrapped < 0f) wrapped + 360f else wrapped
}

/** Converts RGB components (0..1) to HSV, keeping [fallbackHue] when the color is gray or black. */
internal fun rgbToHsv(
    red: Float,
    green: Float,
    blue: Float,
    fallbackHue: Float = 0f
): HsvColor {
    val r = red.coerceIn(0f, 1f)
    val g = green.coerceIn(0f, 1f)
    val b = blue.coerceIn(0f, 1f)
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val delta = max - min
    val fallback = normalizeHue(fallbackHue)
    if (delta <= 1e-6f) {
        return HsvColor(hue = fallback, saturation = 0f, value = max)
    }
    val rawHue = when (max) {
        r -> 60f * (((g - b) / delta) % 6f)
        g -> 60f * (((b - r) / delta) + 2f)
        else -> 60f * (((r - g) / delta) + 4f)
    }
    val saturation = if (max <= 1e-6f) 0f else (delta / max).coerceIn(0f, 1f)
    return HsvColor(
        hue = normalizeHue(rawHue),
        saturation = saturation,
        value = max.coerceIn(0f, 1f)
    )
}

/** Converts HSV to RGB components in 0..1. */
internal fun hsvToRgb(hsv: HsvColor): FloatArray {
    val h = normalizeHue(hsv.hue)
    val s = hsv.saturation.coerceIn(0f, 1f)
    val v = hsv.value.coerceIn(0f, 1f)
    val c = v * s
    val hPrime = h / 60f
    val x = c * (1f - abs((hPrime % 2f) - 1f))
    val m = v - c
    val (r1, g1, b1) = when {
        hPrime < 1f -> Triple(c, x, 0f)
        hPrime < 2f -> Triple(x, c, 0f)
        hPrime < 3f -> Triple(0f, c, x)
        hPrime < 4f -> Triple(0f, x, c)
        hPrime < 5f -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    return floatArrayOf(
        (r1 + m).coerceIn(0f, 1f),
        (g1 + m).coerceIn(0f, 1f),
        (b1 + m).coerceIn(0f, 1f)
    )
}

internal fun hsvToColor(hsv: HsvColor): Color {
    val rgb = hsvToRgb(hsv)
    return Color(rgb[0], rgb[1], rgb[2], 1f)
}

/** Uppercase #RRGGBB for [hsv], rounded to 8-bit channels. */
internal fun hsvToHex(hsv: HsvColor): String {
    val rgb = hsvToRgb(hsv)
    val r = (rgb[0] * 255f).roundToInt().coerceIn(0, 255)
    val g = (rgb[1] * 255f).roundToInt().coerceIn(0, 255)
    val b = (rgb[2] * 255f).roundToInt().coerceIn(0, 255)
    return String.format(Locale.ROOT, "#%02X%02X%02X", r, g, b)
}

/** Converts a #RRGGBB value to HSV, preserving [fallbackHue] for grays and black. */
internal fun hsvForHex(hex: String?, fallbackHue: Float = 0f): HsvColor {
    val color = parseHexColor(hex) ?: return HsvColor(normalizeHue(fallbackHue), 0f, 0f)
    return rgbToHsv(color.red, color.green, color.blue, fallbackHue)
}

/** Offset of a hue/saturation point from the wheel center. */
internal fun wheelPosition(hue: Float, saturation: Float, radius: Float): Offset {
    val r = if (radius.isFinite() && radius > 0f) radius else 0f
    val s = saturation.coerceIn(0f, 1f)
    val angle = Math.toRadians(normalizeHue(hue).toDouble())
    return Offset(
        (cos(angle) * s * r).toFloat(),
        (sin(angle) * s * r).toFloat()
    )
}

/**
 * Converts a wheel touch position into hue/saturation, clamping outside touches to the rim and keeping
 * [fallbackHue] at the gray center.
 */
internal fun hueSaturationAt(
    position: Offset,
    center: Offset,
    radius: Float,
    fallbackHue: Float
): HsvColor {
    val fallback = normalizeHue(fallbackHue)
    if (!radius.isFinite() || radius <= 0f) return HsvColor(fallback, 0f, 1f)
    val dx = position.x - center.x
    val dy = position.y - center.y
    val distance = hypot(dx, dy)
    val saturation = (distance / radius).coerceIn(0f, 1f)
    val hue = if (distance <= 0.001f) fallback
    else normalizeHue(Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat())
    return HsvColor(hue, saturation, 1f)
}
