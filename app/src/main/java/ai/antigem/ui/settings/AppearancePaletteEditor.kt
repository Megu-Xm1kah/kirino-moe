package ai.antigem.ui.settings

import ai.antigem.i18n.L
import ai.antigem.theme.AppTheme
import ai.antigem.theme.ThemeManager
import ai.antigem.theme.ThemeTokens
import ai.antigem.ui.settings.search.searchableSetting
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.util.Locale

internal fun paletteTokenGroups(): Map<String, List<String>> = linkedMapOf(
    "core" to listOf("background", "surface", "card", "surface_variant", "on_background",
        "on_surface", "on_surface_variant", "border", "outline"),
    "accents" to listOf("primary", "secondary", "tertiary", "primary_container",
        "accent_alt", "accent_indigo", "accent_teal", "accent_pink"),
    "chat" to listOf("user_bubble", "thinking_bg", "success", "warning", "danger", "info"),
    "syntax" to listOf("code_bg", "code_text", "syntax_keyword", "syntax_control", "syntax_type",
        "syntax_string", "syntax_number", "syntax_comment", "syntax_function", "syntax_annotation", "syntax_punctuation"),
    "editor" to listOf("editor_bg", "editor_panel", "editor_text", "editor_added_bg", "editor_added_text",
        "editor_removed_bg", "editor_removed_text", "terminal_bg", "terminal_fg", "terminal_cursor")
)

@Composable
internal fun AppearancePaletteEditor(
    baseTheme: AppTheme,
    workingColors: Map<String, Long>,
    onChange: (Map<String, Long>) -> Unit
) {
    val groups = remember { paletteTokenGroups() }
    var group by remember { mutableStateOf("core") }
    val resolved = remember(baseTheme, workingColors) {
        ThemeManager.resolvedColors(baseTheme.copy(colors = workingColors))
    }
    val warnings = remember(resolved) { ThemeTokens.check(resolved) }
    EditorCard {
        Text(L.settings.studio.paletteHint, style = MaterialTheme.typography.bodySmall)
        if (warnings.isNotEmpty()) {
            Text(warnings.joinToString("\n"), color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.labelSmall)
        }
        if (workingColors != baseTheme.colors) {
            TextButton(
                onClick = { onChange(baseTheme.colors) },
                modifier = Modifier.searchableSetting(SettingsSection.THEMES, L.settings.studio.paletteResetAll)
            ) { Text(L.settings.studio.paletteResetAll) }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            listOf(
                "core" to L.settings.studio.paletteGroupCore,
                "accents" to L.settings.studio.paletteGroupAccents,
                "chat" to L.settings.studio.paletteGroupChat,
                "syntax" to L.settings.studio.paletteGroupSyntax,
                "editor" to L.settings.studio.paletteGroupEditor
            ).forEach { (id, label) -> AppearanceChoice(label, group == id) { group = id } }
        }
    }
    groups.getValue(group).forEach { id ->
        key(id) {
            val token = ThemeTokens.all.first { it.key == id }
            val hex = String.format(Locale.ROOT, "#%06X", resolved.getValue(id) and 0xFFFFFFL)
            val original = baseTheme.colors[id]
            val overridden = if (baseTheme.builtIn) workingColors[id] != original else id in workingColors
            EditorCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val name = id.replace('_', ' ').replaceFirstChar { it.uppercaseChar() }
                    Box(Modifier.weight(1f)) {
                        AppearanceColorWheel(hex, name) { value ->
                            onChange(workingColors + (id to (0xFF000000L or value.removePrefix("#").toLong(16))))
                        }
                    }
                    if (overridden) {
                        IconButton(onClick = {
                            onChange(if (baseTheme.builtIn && original != null) workingColors + (id to original)
                                else workingColors - id)
                        }) { Icon(Icons.Outlined.RestartAlt, L.settings.studio.paletteResetToken) }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(when {
                        overridden -> L.settings.studio.custom
                        baseTheme.builtIn && original != null -> L.settings.studio.filterBuiltIn
                        else -> L.settings.themeAppearance.inherited
                    }, Modifier.background(MaterialTheme.colorScheme.secondaryContainer, CircleShape)
                        .padding(horizontal = 8.dp, vertical = 3.dp), style = MaterialTheme.typography.labelSmall)
                    Text(token.about, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
