package ai.antigem.ui.settings

import ai.antigem.i18n.L
import ai.antigem.ui.drawer.PanelMode
import ai.antigem.ui.drawer.FocusTarget
import ai.antigem.ui.drawer.SwipeZone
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
import ai.antigem.theme.*
import ai.antigem.ui.settings.search.SettingsSearchNav
import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.graphics.Color

@Composable
internal fun AppearanceCard(cardBg: Color, cardBorder: BorderStroke, content: @Composable ColumnScope.() -> Unit) {
    Surface(shape = RoundedCornerShape(16.dp), color = cardBg, border = cardBorder) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content)
    }
}

@Composable
internal fun <T> PreviewChoices(selected: T, choices: List<Pair<T, String>>, choose: (T) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        choices.forEach { (value, label) ->
            FilterChip(selected == value, { choose(value) }, { Text(label) })
        }
    }
}

@Composable
internal fun WorkspacePanelSettings() {
    val colors = MaterialTheme.colorScheme
    val bg = colors.surfaceVariant.copy(alpha = .35f)
    val border = BorderStroke(1.dp, colors.outlineVariant)
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        WorkspaceOverlaysSection(bg, border)
        AppearanceCard(bg, border) { ChatPillPreferencesRows() }
        AppearanceCard(bg, border) { FloatingNavigationRows() }
    }
}

@Composable
internal fun WorkspaceOverlaysSection(cardBg: Color, cardBorder: BorderStroke) {
    val options = panelOptions()
    var scene by remember { mutableStateOf(PreviewScene.SIDEBAR) }
    AppearanceCard(cardBg, cardBorder) {
        Text(L.settings.studio.overlaysPreviewTitle, style = MaterialTheme.typography.titleMedium)
        val theme = ThemeManager.current
        var source by remember { mutableStateOf(ai.antigem.ui.studio.StudioDataSource.LIVE_CHAT) }
        AppearancePreview(theme, theme.appearance ?: ThemeAppearance(), scene,
            ChatPreviewScenario.RICH, source, { source = it })
        PreviewChoices(scene, listOf(
            PreviewScene.SIDEBAR to L.settings.studio.sceneHistory,
            PreviewScene.CORE to L.settings.studio.sceneCore,
            PreviewScene.SHEET to L.settings.studio.sceneSheet,
            PreviewScene.DIALOG to L.settings.studio.sceneDialog
        )) { scene = it }
    }
    AppearanceCard(cardBg, cardBorder) { OverlaySettings() }
    AppearanceCard(cardBg, cardBorder) {
        PanelToggle(L.workspacePanel.linked, options.linked, Modifier.searchableSetting(
            SettingsSection.APPEARANCE, L.workspacePanel.linked
        ), options::link)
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
        PanelDetails(options, true, L.workspacePanel.historyPreset, L.workspacePanel.historyFocus,
            Modifier.searchableSetting(SettingsSection.APPEARANCE, L.workspacePanel.historyPreset),
            Modifier.searchableSetting(SettingsSection.APPEARANCE, L.workspacePanel.historyFocus))
        if (!options.linked) {
            HorizontalDivider()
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
            PanelDetails(options, false, L.workspacePanel.corePreset, L.workspacePanel.coreFocus,
                Modifier.searchableSetting(SettingsSection.APPEARANCE, L.workspacePanel.corePreset),
                Modifier.searchableSetting(SettingsSection.APPEARANCE, L.workspacePanel.coreFocus))
        }
    }
    AppearanceCard(cardBg, cardBorder) {
        ZoneChoice(L.workspacePanel.historyZone, options.historyZone, Modifier.searchableSetting(
            SettingsSection.APPEARANCE, L.workspacePanel.historyZone, keywords = "gesture left drawer anywhere"
        )) { options.gesture(true, it) }
        ZoneChoice(L.workspacePanel.coreZone, options.coreZone, Modifier.searchableSetting(
            SettingsSection.APPEARANCE, L.workspacePanel.coreZone, keywords = "gesture right drawer anywhere"
        )) { options.gesture(false, it) }
        Text(L.workspacePanel.zoneHint, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun ChatPillPreferencesRows() {
    val options = panelOptions()
    PanelToggle(L.workspacePanel.dense, options.dense, Modifier.searchableSetting(
        SettingsSection.APPEARANCE, L.workspacePanel.dense
    )) { options.chips(it, options.contextFirst) }
    PanelToggle(L.workspacePanel.contextFirst, options.contextFirst, Modifier.searchableSetting(
        SettingsSection.APPEARANCE, L.workspacePanel.contextFirst
    )) { options.chips(options.dense, it) }
}

@Composable
internal fun FloatingNavigationRows() {
    val options = panelOptions()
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
}

@Composable
private fun ZoneChoice(title: String, value: SwipeZone, modifier: Modifier, save: (SwipeZone) -> Unit) {
    Column(modifier) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        val labels = listOf(L.workspacePanel.edgeZone, L.workspacePanel.wideZone, L.workspacePanel.halfZone,
            L.workspacePanel.anyZone, L.workspacePanel.disabled)
        SwipeZone.values().toList().chunked(3).forEach { group ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                group.forEach { zone ->
                    FilterChip(zone == value, { save(zone) }, { Text(labels[zone.ordinal]) }, Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
internal fun OverlaySettings() {
    val options = panelOptions()
    var target by remember { mutableStateOf(FocusTarget.Global) }
    LaunchedEffect(options.linked) {
        if (options.linked && target == FocusTarget.Core) target = FocusTarget.History
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(L.workspacePanel.overlayFocus, Modifier.searchableSetting(SettingsSection.APPEARANCE,
            L.workspacePanel.overlayFocus, hint = L.workspacePanel.focusHint, keywords = "global blur dim background darken"),
            style = MaterialTheme.typography.titleMedium)
        Text(L.workspacePanel.focusHint, style = MaterialTheme.typography.bodySmall)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(target == FocusTarget.Global, { target = FocusTarget.Global }, { Text(L.workspacePanel.base) },
                Modifier.searchableSetting(SettingsSection.APPEARANCE, L.workspacePanel.base))
            FilterChip(target == FocusTarget.History, { target = FocusTarget.History }, { Text(L.workspacePanel.history) })
            if (!options.linked) {
                FilterChip(target == FocusTarget.Core, { target = FocusTarget.Core }, { Text(L.workspacePanel.layout) })
            }
            FilterChip(target == FocusTarget.Sheet, { target = FocusTarget.Sheet }, { Text(L.workspacePanel.sheetFocus) },
                Modifier.searchableSetting(SettingsSection.APPEARANCE, L.workspacePanel.sheetFocus))
            FilterChip(target == FocusTarget.Dialog, { target = FocusTarget.Dialog }, { Text(L.workspacePanel.dialogFocus) },
                Modifier.searchableSetting(SettingsSection.APPEARANCE, L.workspacePanel.dialogFocus))
            FilterChip(target == FocusTarget.Menu, { target = FocusTarget.Menu }, { Text(L.workspacePanel.menuFocus) },
                Modifier.searchableSetting(SettingsSection.APPEARANCE, L.workspacePanel.menuFocus))
        }
        key(target) { FocusFields(options, target) }
        FocusExitScale(
            Modifier.searchableSetting(
                SettingsSection.APPEARANCE,
                L.workspacePanel.exitDuration,
                keywords = "blur exit speed duration out animation fade instant"
            ),
            options.exitMs
        ) { options.exitDuration(it) }
        PanelToggle(L.workspacePanel.eco, options.eco, Modifier.searchableSetting(
                SettingsSection.APPEARANCE, L.workspacePanel.eco
            )) { options.performance(it, options.pause) }
            PanelToggle(L.workspacePanel.pause, options.pause, Modifier.searchableSetting(
                SettingsSection.APPEARANCE, L.workspacePanel.pause
            )) { options.performance(options.eco, it) }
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
    val search = SettingsSearchNav.target
    LaunchedEffect(search?.token) {
        if (search?.section == SettingsSection.APPEARANCE && search.title in listOf(
                focus, L.workspacePanel.width, L.workspacePanel.radius, L.workspacePanel.dim,
                L.workspacePanel.tint, L.workspacePanel.resetFocus, L.workspacePanel.restoreFocus
            )) expanded = true
    }
    Column(focusModifier) {
        TextButton({ expanded = !expanded }) {
            Text("$focus  ·  ${spec.radius} dp / ${spec.dim}%  " + if (expanded) "−" else "+")
        }
        if (expanded) {
            val target = if (left) FocusTarget.History else FocusTarget.Core
            PanelScale(Modifier.searchableSetting(SettingsSection.APPEARANCE, L.workspacePanel.width),
                L.workspacePanel.width, spec.width, 68, 92, "%") {
                options.update(target, spec.copy(width = it), options.mask(target))
            }
            FocusFields(options, target)
        }
    }
}

@Composable
private fun FocusFields(options: PanelOptions, target: FocusTarget) {
    val spec = options.resolved(target)
    val global = target == FocusTarget.Global
    val bits = if (global) 7 else options.mask(target)
    @Composable fun source(bit: Int) {
        if (!global) {
            if (bits and bit == 0) Text(L.workspacePanel.base, style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary)
            else TextButton({ options.update(target, spec, bits and bit.inv()) },
                Modifier.searchableSetting(SettingsSection.APPEARANCE, L.workspacePanel.base)) {
                Text(L.workspacePanel.customValue + "  →  " + L.workspacePanel.base)
            }
        }
    }
    source(1)
    PanelScale(Modifier.searchableSetting(SettingsSection.APPEARANCE, L.workspacePanel.radius),
        L.workspacePanel.radius, spec.radius, 0, 32, " dp") { options.update(target, spec.copy(radius = it), bits or 1) }
    source(2)
    PanelScale(Modifier.searchableSetting(SettingsSection.APPEARANCE, L.workspacePanel.dim),
        L.workspacePanel.dim, spec.dim, 0, 80, "%") { options.update(target, spec.copy(dim = it), bits or 2) }
    source(4)
    Text(L.workspacePanel.tint, Modifier.searchableSetting(SettingsSection.APPEARANCE, L.workspacePanel.tint))
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(L.workspacePanel.black, L.workspacePanel.accent, L.workspacePanel.neutral).forEachIndexed { i, name ->
            FilterChip(spec.tint == i, { options.update(target, spec.copy(tint = i), bits or 4) }, { Text(name) })
        }
    }
    if (global) TextButton({ options.update(target, ai.antigem.ui.drawer.PanelFocus(24, 45), 7) },
        Modifier.searchableSetting(SettingsSection.APPEARANCE, L.workspacePanel.resetFocus)) {
        Text(L.workspacePanel.resetFocus)
    } else if (bits != 0) TextButton({ options.update(target, spec, 0) },
        Modifier.searchableSetting(SettingsSection.APPEARANCE, L.workspacePanel.restoreFocus)) {
        Text(L.workspacePanel.restoreFocus)
    }
}

@Composable
private fun FocusExitScale(modifier: Modifier, value: Int, save: (Int) -> Unit) {
    var pending by remember(value) { mutableFloatStateOf(value.toFloat()) }
    val ms = pending.roundToInt()
    Text(
        "${L.workspacePanel.exitDuration}  ·  " + if (ms == 0) L.workspacePanel.instant else "$ms ms",
        modifier
    )
    Slider(pending, { pending = it }, valueRange = 0f..220f, steps = 21,
        onValueChangeFinished = { save(pending.roundToInt()) })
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
