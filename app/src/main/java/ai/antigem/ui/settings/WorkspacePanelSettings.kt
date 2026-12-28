package ai.antigem.ui.settings

import ai.antigem.i18n.L
import ai.antigem.ui.drawer.PanelMode
import ai.antigem.ui.drawer.panelOptions
import ai.antigem.ui.settings.search.searchableSetting
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun WorkspacePanelSettings() {
    val options = panelOptions()
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .35f)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PanelChoice(L.workspacePanel.history, options.history, Modifier.searchableSetting(
                SettingsSection.APPEARANCE, L.workspacePanel.history, keywords = "floating inset left sidebar"
            )) { options.choose(true, it) }
            PanelChoice(L.workspacePanel.layout, options.core, Modifier.searchableSetting(
                SettingsSection.APPEARANCE, L.workspacePanel.layout, keywords = "floating inset right sidebar"
            )) { options.choose(false, it) }
            Row(Modifier.searchableSetting(SettingsSection.APPEARANCE, L.workspacePanel.swipe),
                verticalAlignment = Alignment.CenterVertically) {
                Text(L.workspacePanel.swipe, Modifier.weight(1f))
                Switch(options.swipe, options::gesture)
            }
            Row(Modifier.searchableSetting(SettingsSection.APPEARANCE, L.workspacePanel.companion,
                keywords = "gemini chan mascot floating window shortcut header"),
                verticalAlignment = Alignment.CenterVertically) {
                Text(L.workspacePanel.companion, Modifier.weight(1f))
                Switch(options.companionShortcut, options::companion)
            }
            Column(Modifier.searchableSetting(SettingsSection.APPEARANCE, L.workspacePanel.blur,
                keywords = "focus blur drawer sidebar")) {
                Text(L.workspacePanel.blur)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (dp in listOf(0, 8, 12, 16, 24)) {
                        FilterChip(options.blur == dp, { options.focus(dp) }, { Text("$dp dp") })
                    }
                }
            }
        }
    }
}

@Composable
private fun PanelChoice(title: String, selected: PanelMode, modifier: Modifier, choose: (PanelMode) -> Unit) {
    Column(modifier) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (mode in PanelMode.values()) {
                FilterChip(selected == mode, { choose(mode) }, { Text(when (mode) {
                    PanelMode.Classic -> L.workspacePanel.classic
                    PanelMode.Inset -> L.workspacePanel.inset
                    PanelMode.Floating -> L.workspacePanel.floating
                }) })
            }
        }
    }
}
