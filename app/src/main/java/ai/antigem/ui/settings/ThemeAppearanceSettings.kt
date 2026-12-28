package ai.antigem.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberSliderState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.i18n.L
import ai.antigem.theme.AppTheme
import ai.antigem.theme.LocalWindowColors
import ai.antigem.theme.ThemeAppearance
import ai.antigem.ui.settings.search.SearchableSetting
import ai.antigem.ui.settings.search.searchableSetting

/**
 * Settings → Themes: a compact launcher for the full-screen appearance editor. The editor edits a local working
 * copy, so closing it keeps the shared font draft untouched and only Save applies the result.
 */
@Composable
fun ThemeAppearanceSettings(
    cardBg: Color,
    theme: AppTheme,
    appearance: ThemeAppearance,
    dirty: Boolean,
    onSave: (ThemeAppearance) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    SearchableSetting(
        SettingsSection.THEMES,
        L.settings.themeAppearance.title,
        hint = L.settings.themeAppearance.hint,
        keywords = "appearance wallpaper material ambient font density bubbles theme editor"
    ) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = cardBg,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                ai.antigem.theme.ThemeDraftPreview(
                    theme = theme,
                    appearance = appearance,
                    surface = ai.antigem.theme.SurfaceKind.CHAT,
                    modifier = Modifier.fillMaxWidth().height(146.dp).clip(RoundedCornerShape(14.dp))
                )
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        L.settings.themeAppearance.title,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        L.settings.themeAppearance.hint,
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                    )
                    if (dirty) {
                        Text(
                            L.settings.themeAppearance.unsavedChanges,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = LocalWindowColors.current.primary
                        )
                    }
                }
                Button(
                    onClick = { open = true },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().height(48.dp).searchableSetting(
                        SettingsSection.THEMES,
                        L.settings.themeAppearance.openEditor,
                        hint = L.settings.themeAppearance.openEditorHint,
                        keywords = "customize appearance editor"
                    )
                ) {
                    Icon(Icons.Outlined.Tune, null, Modifier.size(19.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(L.settings.themeAppearance.openEditor, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
    if (open) {
        AppearanceEditorDialog(
            theme = theme,
            initialAppearance = appearance,
            galleryDirty = dirty,
            onDismiss = { open = false },
            onSave = { updated ->
                open = false
                onSave(updated)
            }
        )
    }
}

@Composable
internal fun AppearanceChoice(label: String, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    val windowColors = LocalWindowColors.current
    Text(
        text = label,
        fontSize = 12.5.sp,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        color = when {
            !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
            selected -> MaterialTheme.colorScheme.onPrimaryContainer
            else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f)
        },
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh)
            .border(
                1.dp,
                if (selected) windowColors.primary.copy(alpha = 0.55f) else Color.Transparent,
                RoundedCornerShape(14.dp)
            )
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 9.dp)
    )
}

@Composable
internal fun AppearanceSlider(
    title: String,
    value: Float?,
    inheritedValue: Float,
    range: ClosedFloatingPointRange<Float>,
    format: (Float) -> String,
    numericSpec: AppearanceNumericSpec = AppearanceNumericSpec(),
    inheritedDisplay: String? = null,
    enabled: Boolean = true,
    onChange: (Float?) -> Unit,
    onClear: (() -> Unit)? = null,
    onChangeFinished: (() -> Unit)? = null
) {
    val windowColors = LocalWindowColors.current
    var editValue by remember { mutableStateOf(false) }
    val muted = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 0.6f else 0.3f)
    val interactionSource = remember { MutableInteractionSource() }
    val currentValue = (value ?: inheritedValue).coerceIn(range.start, range.endInclusive)
    val sliderState = rememberSliderState(value = currentValue, trackRange = range)
    sliderState.value = currentValue
    val sliderColors = SliderDefaults.colors(
        thumbColor = windowColors.primary,
        activeTrackColor = windowColors.primary,
        inactiveTrackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f),
        disabledThumbColor = windowColors.primary.copy(alpha = 0.35f),
        disabledActiveTrackColor = windowColors.primary.copy(alpha = 0.25f),
        disabledInactiveTrackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    )
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                title,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.45f),
                modifier = Modifier.weight(1f)
            )
            Text(
                if (value == null) {
                    L.settings.themeAppearance.inheritedEffective(inheritedDisplay ?: format(currentValue))
                } else format(value),
                fontSize = 11.5.sp,
                fontWeight = if (value == null) FontWeight.Normal else FontWeight.SemiBold,
                color = if (value != null && enabled) windowColors.primary else muted,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(windowColors.primary.copy(alpha = if (value == null) .05f else .12f))
                    .clickable(enabled = enabled, role = Role.Button) { editValue = true }
                    .padding(horizontal = 8.dp, vertical = 6.dp)
            )
            if (value != null) {
                Spacer(Modifier.width(4.dp))
                IconButton(
                    onClick = { if (onClear != null) onClear() else onChange(null) },
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(Icons.Outlined.RestartAlt, L.settings.themeAppearance.clearOverride,
                        tint = windowColors.primary, modifier = Modifier.size(19.dp))
                }
            }
        }
        Slider(
            state = sliderState,
            onValueChange = { if (enabled) onChange(it.coerceIn(range.start, range.endInclusive)) },
            modifier = Modifier.fillMaxWidth().height(48.dp),
            enabled = enabled,
            onValueChangeFinished = onChangeFinished,
            colors = sliderColors,
            interactionSource = interactionSource,
            thumb = {
                Box(
                    Modifier
                        .size(22.dp)
                        .border(3.dp, MaterialTheme.colorScheme.surface, CircleShape)
                        .clip(CircleShape)
                        .background(if (enabled) windowColors.primary else windowColors.primary.copy(alpha = 0.35f))
                )
            },
            track = { state ->
                SliderDefaults.Track(
                    sliderState = state,
                    modifier = Modifier.height(7.dp),
                    enabled = enabled,
                    colors = sliderColors
                )
            }
        )
    }
    if (editValue) {
        AppearanceNumericEntryDialog(
            title = title,
            initialValue = value ?: inheritedValue,
            spec = numericSpec,
            range = range,
            onDismiss = { editValue = false },
            onConfirm = { newValue ->
                editValue = false
                onChange(newValue)
                onChangeFinished?.invoke()
            }
        )
    }
}

/** Named custom copy dialog for built-in themes (shared by the font and appearance save actions). */
@Composable
internal fun AppearanceCopyDialog(theme: AppTheme, onDismiss: () -> Unit, onCreate: (String) -> Unit) {
    var name by remember(theme.id) { mutableStateOf(L.settings.themeFonts.copyDefaultName(theme.name)) }
    var showNameError by remember(theme.id) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(L.settings.themeFonts.builtInCopyTitle, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    L.settings.themeFonts.builtInCopyBody(theme.name),
                    fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f)
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(60); if (it.isNotBlank()) showNameError = false },
                    label = { Text(L.settings.themeFonts.copyNameLabel) },
                    singleLine = true,
                    isError = showNameError,
                    modifier = Modifier.fillMaxWidth()
                )
                if (showNameError) {
                    Text(
                        L.settings.themeFonts.nameRequired,
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val trimmed = name.trim()
                if (trimmed.isBlank()) showNameError = true else onCreate(trimmed)
            }) { Text(L.settings.themeFonts.createCopy) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(L.common.cancel) } }
    )
}
