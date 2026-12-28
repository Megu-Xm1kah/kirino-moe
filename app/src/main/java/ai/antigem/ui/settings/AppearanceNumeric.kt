package ai.antigem.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.sp
import ai.antigem.i18n.L
import java.util.Locale

/** How a slider's stored value is shown and entered by the user. */
internal enum class AppearanceNumericUnit {
    NUMBER,
    PERCENT,
    DP,
    ZOOM
}

/**
 * Metadata for the numeric entry dialog behind a slider's value label. [PERCENT] converts between the stored
 * fraction and the displayed percentage (0.5 ↔ 50%), while the other units display the stored value directly.
 */
internal data class AppearanceNumericSpec(
    val unit: AppearanceNumericUnit = AppearanceNumericUnit.NUMBER,
    val signed: Boolean = false,
    val decimals: Int = 2
) {
    val suffix: String
        get() = when (unit) {
            AppearanceNumericUnit.PERCENT -> "%"
            AppearanceNumericUnit.DP -> "dp"
            AppearanceNumericUnit.ZOOM -> "x"
            AppearanceNumericUnit.NUMBER -> ""
        }

    fun toDisplay(stored: Float): Float = when (unit) {
        AppearanceNumericUnit.PERCENT -> stored * 100f
        else -> stored
    }

    fun fromDisplay(display: Float): Float = when (unit) {
        AppearanceNumericUnit.PERCENT -> display / 100f
        else -> display
    }

    fun formatInitial(stored: Float): String = formatNumber(toDisplay(stored), decimals)

    fun displayNumber(stored: Float): String = formatNumber(toDisplay(stored), decimals)

    fun displayWithUnit(stored: Float): String {
        val number = displayNumber(stored)
        return when (unit) {
            AppearanceNumericUnit.NUMBER -> number
            AppearanceNumericUnit.PERCENT -> "$number%"
            AppearanceNumericUnit.ZOOM -> "${number}x"
            AppearanceNumericUnit.DP -> "$number dp"
        }
    }

    fun rangeText(min: Float, max: Float): String =
        L.settings.themeAppearance.numericRange(displayWithUnit(min), displayWithUnit(max))
}

/** Result of parsing one typed appearance value. */
internal sealed interface AppearanceNumericParse {
    data class Valid(val storedValue: Float, val displayValue: Float) : AppearanceNumericParse
    data object Blank : AppearanceNumericParse
    data object Invalid : AppearanceNumericParse
    data class OutOfRange(val minDisplay: Float, val maxDisplay: Float) : AppearanceNumericParse
}

/**
 * Parses [input] as the slider's displayed value (including an optional typed unit suffix) and converts it back to
 * the stored value. Values outside [range] are reported rather than clamped, so the dialog can show range feedback.
 */
internal fun parseAppearanceNumericInput(
    input: String,
    spec: AppearanceNumericSpec,
    range: ClosedFloatingPointRange<Float>
): AppearanceNumericParse {
    var text = input.trim()
    if (text.isEmpty()) return AppearanceNumericParse.Blank
    val suffix = spec.suffix
    if (suffix.isNotEmpty() && text.endsWith(suffix, ignoreCase = true)) {
        text = text.dropLast(suffix.length).trim()
    }
    if (text.isEmpty()) return AppearanceNumericParse.Invalid
    if (text.startsWith("+")) text = text.substring(1)
    if (text.isEmpty()) return AppearanceNumericParse.Invalid
    if (!NUMBER_PATTERN.matches(text)) return AppearanceNumericParse.Invalid
    val display = text.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return AppearanceNumericParse.Invalid
    val minDisplay = spec.toDisplay(range.start).toDouble()
    val maxDisplay = spec.toDisplay(range.endInclusive).toDouble()
    if (display < minDisplay - RANGE_EPSILON || display > maxDisplay + RANGE_EPSILON) {
        return AppearanceNumericParse.OutOfRange(minDisplay.toFloat(), maxDisplay.toFloat())
    }
    val stored = spec.fromDisplay(display.toFloat())
    if (!stored.isFinite()) return AppearanceNumericParse.Invalid
    return AppearanceNumericParse.Valid(
        storedValue = stored,
        displayValue = display.toFloat()
    )
}

private val NUMBER_PATTERN = Regex("^-?(?:\\d+(?:\\.\\d*)?|\\.\\d+)$")
private const val RANGE_EPSILON = 1e-6

internal fun formatNumber(value: Float, decimals: Int): String {
    if (!value.isFinite()) return "0"
    val safeDecimals = decimals.coerceIn(0, 6)
    val rounded = String.format(Locale.US, "%.${safeDecimals}f", value)
    val trimmed = if (safeDecimals > 0) rounded.trimEnd('0').trimEnd('.') else rounded
    return if (trimmed == "-0" || trimmed.isEmpty()) "0" else trimmed
}

/** Small dialog for typing an exact slider value; invalid or out-of-range input is explained inline. */
@Composable
internal fun AppearanceNumericEntryDialog(
    title: String,
    initialValue: Float,
    spec: AppearanceNumericSpec,
    range: ClosedFloatingPointRange<Float>,
    onDismiss: () -> Unit,
    onConfirm: (Float) -> Unit
) {
    var text by remember(initialValue, spec) { mutableStateOf(spec.formatInitial(initialValue)) }
    val parsed = parseAppearanceNumericInput(text, spec, range)
    val valid = parsed as? AppearanceNumericParse.Valid
    val isError = parsed is AppearanceNumericParse.Invalid || parsed is AppearanceNumericParse.OutOfRange
    val feedback = when (parsed) {
        is AppearanceNumericParse.Valid, AppearanceNumericParse.Blank -> null
        AppearanceNumericParse.Invalid -> L.settings.themeAppearance.numericInvalid
        is AppearanceNumericParse.OutOfRange ->
            L.settings.themeAppearance.numericOutOfRange(
                spec.displayWithUnit(range.start),
                spec.displayWithUnit(range.endInclusive)
            )
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.take(16) },
                    label = { Text(title) },
                    suffix = if (spec.suffix.isNotEmpty()) {
                        { Text(spec.suffix) }
                    } else null,
                    singleLine = true,
                    isError = isError,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (spec.signed) KeyboardType.Text else KeyboardType.Decimal,
                        imeAction = ImeAction.Done
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = { valid?.let { onConfirm(it.storedValue) } }
                    ),
                    supportingText = if (feedback != null) {
                        { Text(feedback) }
                    } else null,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    spec.rangeText(range.start, range.endInclusive),
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { valid?.let { onConfirm(it.storedValue) } },
                enabled = valid != null
            ) { Text(L.common.ok) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(L.common.cancel) } }
    )
}
