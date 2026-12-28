package ai.antigem.ui.settings

import ai.antigem.i18n.L
import ai.antigem.ui.drawer.PanelMode
import ai.antigem.ui.drawer.PanelOptions
import ai.antigem.ui.drawer.panelOptions
import ai.antigem.ui.settings.search.searchableSetting
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlin.math.roundToInt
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
            if (options.history == PanelMode.Floating) {
                PanelHeight(L.workspacePanel.historyHeight, options.historyHeight, Modifier.searchableSetting(
                    SettingsSection.APPEARANCE, L.workspacePanel.historyHeight
                )) { options.position(true, it, options.historyBias) }
                PanelPosition(L.workspacePanel.historyPosition, options.historyBias, Modifier.searchableSetting(
                    SettingsSection.APPEARANCE, L.workspacePanel.historyPosition
                )) { options.position(true, options.historyHeight, it) }
            }
            PanelChoice(L.workspacePanel.layout, options.core, Modifier.searchableSetting(
                SettingsSection.APPEARANCE, L.workspacePanel.layout, keywords = "floating inset right sidebar"
            )) { options.choose(false, it) }
            if (options.core == PanelMode.Floating) {
                PanelHeight(L.workspacePanel.coreHeight, options.coreHeight, Modifier.searchableSetting(
                    SettingsSection.APPEARANCE, L.workspacePanel.coreHeight
                )) { options.position(false, it, options.coreBias) }
                PanelPosition(L.workspacePanel.corePosition, options.coreBias, Modifier.searchableSetting(
                    SettingsSection.APPEARANCE, L.workspacePanel.corePosition
                )) { options.position(false, options.coreHeight, it) }
            }
            Row(Modifier.searchableSetting(SettingsSection.APPEARANCE, L.workspacePanel.swipe),
                verticalAlignment = Alignment.CenterVertically) {
                Text(L.workspacePanel.swipe, Modifier.weight(1f))
                Switch(options.swipe, options::gesture)
            }
            PanelToggle(L.workspacePanel.dense, options.dense, Modifier.searchableSetting(
                SettingsSection.APPEARANCE, L.workspacePanel.dense
            )) { options.chips(it, options.contextFirst) }
            PanelToggle(L.workspacePanel.contextFirst, options.contextFirst, Modifier.searchableSetting(
                SettingsSection.APPEARANCE, L.workspacePanel.contextFirst
            )) { options.chips(options.dense, it) }
            Column(Modifier.searchableSetting(SettingsSection.APPEARANCE, L.workspacePanel.nav,
                hint = L.workspacePanel.navHint, keywords = "mascot gemini chan switcher gestures")) {
                Text(L.workspacePanel.nav)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(L.workspacePanel.switcher, L.workspacePanel.mascot, L.workspacePanel.both,
                        L.workspacePanel.gestures, L.workspacePanel.disabled).forEachIndexed { index, name ->
                        FilterChip(options.navigation == index, { options.navigate(index) }, { Text(name) })
                    }
                }
                Text(L.workspacePanel.navHint, style = MaterialTheme.typography.bodySmall)
            }
            Row(Modifier.searchableSetting(SettingsSection.APPEARANCE, L.workspacePanel.companion,
                keywords = "gemini chan mascot floating window shortcut header"),
                verticalAlignment = Alignment.CenterVertically) {
                Text(L.workspacePanel.companion, Modifier.weight(1f))
                Switch(options.companionShortcut, options::companion)
            }
            PanelToggle(L.workspacePanel.linked, options.linked, Modifier.searchableSetting(
                SettingsSection.APPEARANCE, L.workspacePanel.linked
            ), options::link)
            PanelToggle(L.workspacePanel.eco, options.eco, Modifier.searchableSetting(
                SettingsSection.APPEARANCE, L.workspacePanel.eco
            )) { options.performance(it, options.pause) }
            PanelToggle(L.workspacePanel.pause, options.pause, Modifier.searchableSetting(
                SettingsSection.APPEARANCE, L.workspacePanel.pause
            )) { options.performance(options.eco, it) }
            PanelDetails(options, true, L.workspacePanel.historyPreset, L.workspacePanel.historyFocus,
                Modifier.searchableSetting(SettingsSection.APPEARANCE, L.workspacePanel.historyPreset),
                Modifier.searchableSetting(SettingsSection.APPEARANCE, L.workspacePanel.historyFocus))
            if (!options.linked) PanelDetails(options, false, L.workspacePanel.corePreset, L.workspacePanel.coreFocus,
                Modifier.searchableSetting(SettingsSection.APPEARANCE, L.workspacePanel.corePreset),
                Modifier.searchableSetting(SettingsSection.APPEARANCE, L.workspacePanel.coreFocus))
        }
    }
}

@Composable
private fun PanelToggle(title: String, checked: Boolean, modifier: Modifier, change: (Boolean) -> Unit) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f))
        Switch(checked, change)
    }
}

@Composable
private fun PanelDetails(options: PanelOptions, left: Boolean, preset: String, focus: String,
    presetModifier: Modifier, focusModifier: Modifier) {
    val spec = if (left) options.leftFocus else options.rightFocus
    Column(presetModifier) {
        Text(preset)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(L.workspacePanel.classic, L.workspacePanel.soft, L.workspacePanel.island,
                L.workspacePanel.compact, L.workspacePanel.reach, L.workspacePanel.minimal,
                L.workspacePanel.glass).forEachIndexed { index, name ->
                AssistChip({ options.preset(left, index) }, { Text(name) })
            }
        }
    }
    var expanded by remember { mutableStateOf(false) }
    Column(focusModifier) {
        TextButton({ expanded = !expanded }) {
            Text("$focus  ·  ${spec.radius} dp / ${spec.dim}%  " + if (expanded) "−" else "+")
        }
        if (expanded) {
            PanelScale(Modifier.searchableSetting(SettingsSection.APPEARANCE, L.workspacePanel.width),
                L.workspacePanel.width, spec.width, 68, 92, "%") { options.focus(left, spec.copy(width = it)) }
            PanelScale(Modifier.searchableSetting(SettingsSection.APPEARANCE, L.workspacePanel.radius),
                L.workspacePanel.radius, spec.radius, 0, 32, " dp") { options.focus(left, spec.copy(radius = it)) }
            PanelScale(Modifier.searchableSetting(SettingsSection.APPEARANCE, L.workspacePanel.dim),
                L.workspacePanel.dim, spec.dim, 0, 80, "%") { options.focus(left, spec.copy(dim = it)) }
            Text(L.workspacePanel.tint, Modifier.searchableSetting(SettingsSection.APPEARANCE, L.workspacePanel.tint))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(L.workspacePanel.black, L.workspacePanel.accent, L.workspacePanel.neutral).forEachIndexed { i, name ->
                    FilterChip(spec.tint == i, { options.focus(left, spec.copy(tint = i)) }, { Text(name) })
                }
            }
        }
    }
}

@Composable
private fun PanelScale(modifier: Modifier, title: String, value: Int, min: Int, max: Int, suffix: String, save: (Int) -> Unit) {
    var pending by remember(value) { mutableFloatStateOf(value.toFloat()) }
    Text("$title  ·  ${pending.roundToInt()}$suffix", modifier)
    Slider(pending, { pending = it }, valueRange = min.toFloat()..max.toFloat(),
        onValueChangeFinished = { save(pending.roundToInt()) })
}

@Composable
private fun PanelHeight(title: String, value: Float, modifier: Modifier, save: (Float) -> Unit) {
    var pending by remember(value) { mutableFloatStateOf(value) }
    Column(modifier) {
        Text("$title  ·  ${(pending * 100).roundToInt()}%")
        Slider(pending, { pending = it }, valueRange = 0.72f..0.96f, steps = 11, onValueChangeFinished = { save(pending) })
    }
}

@Composable
private fun PanelPosition(title: String, bias: Float, modifier: Modifier, save: (Float) -> Unit) {
    Column(modifier) {
        Text(title)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(bias < 0f, { save(-.3f) }, { Text(L.workspacePanel.higher) })
            FilterChip(bias == 0f, { save(0f) }, { Text(L.workspacePanel.center) })
            FilterChip(bias > 0f, { save(.3f) }, { Text(L.workspacePanel.lower) })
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
