package ai.antigem.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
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
            shape = RoundedCornerShape(12.dp),
            color = cardBg,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(Modifier.weight(1f)) {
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
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.searchableSetting(
                        SettingsSection.THEMES,
                        L.settings.themeAppearance.openEditor,
                        hint = L.settings.themeAppearance.openEditorHint,
                        keywords = "customize appearance editor"
                    )
                ) {
                    Text(L.settings.themeAppearance.openEditor, fontSize = 12.5.sp)
                }
            }
        }
    }
    if (open) {
        AppearanceEditorDialog(
            theme = theme,
            initialAppearance = appearance,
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
            selected -> windowColors.primary
            else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f)
        },
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) windowColors.primary.copy(alpha = 0.14f) else Color.Transparent)
            .border(
                1.dp,
                if (selected) windowColors.primary.copy(alpha = 0.45f) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
                RoundedCornerShape(14.dp)
            )
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    )
}

@Composable
internal fun AppearanceSlider(
    title: String,
    value: Float?,
    inheritedValue: Float,
    range: ClosedFloatingPointRange<Float>,
    format: (Float) -> String,
    enabled: Boolean = true,
    onChange: (Float?) -> Unit,
    onClear: (() -> Unit)? = null,
    onChangeFinished: (() -> Unit)? = null
) {
    val windowColors = LocalWindowColors.current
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
                if (value == null) L.settings.themeAppearance.inherited else format(value),
                fontSize = 11.5.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
            )
            if (value != null) {
                Spacer(Modifier.width(8.dp))
                Text(
                    L.settings.themeAppearance.clearOverride,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = windowColors.primary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { if (onClear != null) onClear() else onChange(null) }
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }
        Slider(
            value = value ?: inheritedValue,
            onValueChange = { if (enabled) onChange(it.coerceIn(range.start, range.endInclusive)) },
            onValueChangeFinished = onChangeFinished,
            valueRange = range,
            enabled = enabled,
            colors = SliderDefaults.colors(thumbColor = windowColors.primary, activeTrackColor = windowColors.primary),
            modifier = Modifier.fillMaxWidth()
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
