package ai.antigem.ui.settings

import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import ai.antigem.ui.components.bouncyVerticalScroll
import ai.antigem.ui.components.mergedIntoRow
import ai.antigem.ui.components.toggleRowSemantics
import android.provider.Settings
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.data.preferences.ExperimentalLayoutSetting
import ai.antigem.ui.chat.experimentalLayoutEnabled
import ai.antigem.theme.*
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.foundation.lazy.items
import ai.antigem.i18n.L
import ai.antigem.ui.settings.search.searchableSetting
import ai.antigem.ui.components.LocalTalkBackOn
import ai.antigem.ui.components.a11yMinTouchTarget

import ai.antigem.ui.drawer.panelOptions
import ai.antigem.ui.settings.search.SettingsSearchNav
import androidx.compose.runtime.saveable.rememberSaveable

internal enum class AppearanceTab { OVERLAYS, TYPOGRAPHY, BARS }

internal fun appearanceTabForSearchTitle(title: String?): AppearanceTab? = when (title) {
    L.workspacePanel.linked,
    L.workspacePanel.history,
    L.workspacePanel.historyHeight,
    L.workspacePanel.historyPosition,
    L.workspacePanel.historyPreset,
    L.workspacePanel.historyFocus,
    L.workspacePanel.layout,
    L.workspacePanel.coreHeight,
    L.workspacePanel.corePosition,
    L.workspacePanel.corePreset,
    L.workspacePanel.coreFocus,
    L.workspacePanel.historyZone,
    L.workspacePanel.coreZone,
    L.workspacePanel.overlayFocus,
    L.workspacePanel.base,
    L.workspacePanel.sheetFocus,
    L.workspacePanel.dialogFocus,
    L.workspacePanel.menuFocus,
    L.workspacePanel.eco,
    L.workspacePanel.pause,
    L.workspacePanel.width,
    L.workspacePanel.radius,
    L.workspacePanel.dim,
    L.workspacePanel.tint,
    L.workspacePanel.resetFocus,
    L.workspacePanel.restoreFocus -> AppearanceTab.OVERLAYS
    L.settings.dialog.appTextSize,
    L.settings.dialog.chatTextSize,
    L.settings.dialog.groupAgentSteps,
    L.settings.dialog.foldAfterStepsInARow,
    L.settings.dialog.experimentalLayout,
    L.settings.dialog.showMessageStats,
    L.settings.dialog.showReplyCost,
    L.workspacePanel.dense,
    L.workspacePanel.contextFirst -> AppearanceTab.TYPOGRAPHY
    L.settings.dialog.floatingAppSwitcher,
    L.settings.dialog.switcherPlacement,
    L.settings.dialog.layoutOrientation,
    L.settings.dialog.collapsedIcon,
    L.settings.dialog.autoCollapseTimeout,
    L.settings.dialog.customizeIconsOrder,
    L.settings.dialog.resetScreenPositionToRightCenter,
    L.settings.dialog.separateTerminalAppIcon,
    L.settings.dialog.launcherIconNameStyle,
    L.settings.dialog.chatHeaderIcons,
    L.workspacePanel.nav,
    L.workspacePanel.companion,
    L.settings.switcherOverviewSettings.pageOverview,
    L.settings.switcherOverviewSettings.openItWith,
    L.settings.switcherOverviewSettings.overviewLayout,
    L.settings.switcherOverviewSettings.keepScrollPosition,
    L.settings.switcherOverviewSettings.twoFingerTap,
    L.settings.switcherOverviewSettings.overviewPillSize,
    L.settings.switcherOverviewSettings.switcherPillSize,
    L.settings.switcherOverviewSettings.keepAboveTheInputBox,
    L.settings.switcherOverviewSettings.lockThePillsInPlace -> AppearanceTab.BARS
    else -> null
}

@Composable
internal fun AppearanceSubScreen(
    chatFontScale: Float,
    switcherDocked: Boolean,
    floatingSwitcherOrientation: String,
    floatingSwitcherItems: List<String>,
    floatingSwitcherAutoCollapseSec: Int,
    cardBg: Color,
    cardBorder: BorderStroke,
    onSetChatFontScale: (Float) -> Unit,
    onApplyAppFontScale: (Float) -> Unit,
    onSetSwitcherDocked: (Boolean) -> Unit,
    onSetFloatingSwitcherOrientation: (String) -> Unit,
    floatingSwitcherHandleIcon: String,
    onSetFloatingSwitcherHandleIcon: (String) -> Unit,
    onSetFloatingSwitcherItems: (List<String>) -> Unit,
    onSetFloatingSwitcherAutoCollapseSec: (Int) -> Unit,
    onResetFloatingSwitcherPosition: () -> Unit,
    chatHeaderItems: List<String>,
    onSetChatHeaderItems: (List<String>) -> Unit,
    chatHeaderHidden: Boolean,
    onSetChatHeaderHidden: (Boolean) -> Unit,
    chatHeaderLabels: Map<String, String>,
    onSetChatHeaderLabels: (Map<String, String>) -> Unit,
    groupAgentSteps: Boolean,
    onToggleGroupAgentSteps: (Boolean) -> Unit,
    groupStepsMin: Int,
    onSetGroupStepsMin: (Int) -> Unit,
    showMessageStats: Boolean,
    onToggleShowMessageStats: (Boolean) -> Unit
) {
    val windowColors = ai.antigem.theme.LocalWindowColors.current
    val target = SettingsSearchNav.target?.takeIf { it.section == SettingsSection.APPEARANCE }
    var selectedTab by rememberSaveable { mutableStateOf(AppearanceTab.OVERLAYS) }
    LaunchedEffect(target?.token) {
        appearanceTabForSearchTitle(target?.title)?.let { selectedTab = it }
    }
    val scrolls = AppearanceTab.entries.map { rememberScrollState() }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            AppearanceTab.entries.forEach { tab ->
                val (title, icon) = when (tab) {
                    AppearanceTab.OVERLAYS -> L.settings.studio.appearanceTabOverlays to Icons.Outlined.Layers
                    AppearanceTab.TYPOGRAPHY -> L.settings.studio.appearanceTabTypography to Icons.Outlined.TextFields
                    AppearanceTab.BARS -> L.settings.studio.appearanceTabBars to Icons.Outlined.Menu
                }
                val active = selectedTab == tab
                Column(Modifier.weight(1f).clip(RoundedCornerShape(20.dp))
                    .background(if (active) windowColors.primary.copy(alpha = .16f) else Color.Transparent)
                    .selectable(active, role = Role.Tab) { selectedTab = tab }.padding(6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(icon, null, Modifier.size(18.dp))
                    Text(title, style = MaterialTheme.typography.labelSmall,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
            }
        }
        Column(Modifier.fillMaxSize().bouncyVerticalScroll(scrolls[selectedTab.ordinal]).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            when (selectedTab) {
                AppearanceTab.OVERLAYS -> WorkspaceOverlaysSection(cardBg, cardBorder)
                AppearanceTab.TYPOGRAPHY -> TypographySettings(chatFontScale, onSetChatFontScale,
                    onApplyAppFontScale, groupAgentSteps, onToggleGroupAgentSteps, groupStepsMin,
                    onSetGroupStepsMin, showMessageStats, onToggleShowMessageStats, cardBg, cardBorder)
                AppearanceTab.BARS -> {
                    // Floating App Switcher Card
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = cardBg,
                        border = cardBorder,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(L.settings.studio.navigationTitle, style = MaterialTheme.typography.titleMedium)
                            FloatingNavigationRows()
                            HorizontalDivider(Modifier.padding(vertical = 12.dp))
                            Column(
                                modifier = Modifier.searchableSetting(
                                    SettingsSection.APPEARANCE, L.settings.dialog.floatingAppSwitcher, hint = L.settings.dialog.theFloatingPillAcrossTheWhole,
                                    keywords = "pill pages overview handle"
                                ).fillMaxWidth()
                            ) {
                                Text(
                                    text = L.settings.dialog.floatingAppSwitcher,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = L.settings.dialog.theFloatingPillAcrossTheWhole,
                                    fontSize = 11.5.sp,
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                                )
                            }

                            Spacer(modifier = Modifier.height(14.dp))
                            HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                            Spacer(modifier = Modifier.height(14.dp))

                            Column(
                                Modifier.searchableSetting(
                                    SettingsSection.APPEARANCE, L.settings.dialog.switcherPlacement,
                                    keywords = "switcher floating docked tabs top bar pill"
                                ).fillMaxWidth()
                            ) {
                                Text(L.settings.dialog.switcherPlacement, fontWeight = FontWeight.Medium)
                                Row(Modifier.fillMaxWidth().selectableGroup()) {
                                    listOf(false to L.settings.dialog.switcherFloating, true to L.settings.dialog.switcherDocked)
                                        .forEach { (docked, label) ->
                                            val selected = switcherDocked == docked
                                            Row(
                                                Modifier.weight(1f).selectable(selected, role = Role.RadioButton) {
                                                    onSetSwitcherDocked(docked)
                                                }.heightIn(min = 48.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                RadioButton(selected = selected, onClick = null)
                                                Spacer(Modifier.width(6.dp))
                                                Text(label, fontSize = 13.sp)
                                            }
                                        }
                                }
                            }

                            if (!switcherDocked) {
                                // The page overview (on/off, which pill opens it, its layout) and the pills' size
                                SwitcherOverviewOptions(handleIcon = floatingSwitcherHandleIcon)
                                // The icon panel's own options only while the switcher pill has one (not when its tap opens the overview)
                                val iconPanelInUse = rememberPageOverviewMode() != "SWITCHER"

                                Spacer(modifier = Modifier.height(14.dp))
                                HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                                Spacer(modifier = Modifier.height(14.dp))

                                if (iconPanelInUse) {
                                    // Layout Orientation Selector
                                    Text(
                                        text = L.settings.dialog.layoutOrientation,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Row(
                                        modifier = Modifier.searchableSetting(
                                            SettingsSection.APPEARANCE, L.settings.dialog.layoutOrientation, keywords = "switcher vertical horizontal direction"
                                        ).fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        val isVert = floatingSwitcherOrientation.equals("VERTICAL", ignoreCase = true)
                                        Surface(
                                            modifier = Modifier
                                                .weight(1f)
                                                .clip(RoundedCornerShape(10.dp))
                                                .selectable(selected = isVert, role = Role.RadioButton) { onSetFloatingSwitcherOrientation("VERTICAL") },
                                            shape = RoundedCornerShape(10.dp),
                                            color = if (isVert) windowColors.primary.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surface,
                                            border = BorderStroke(1.dp, if (isVert) windowColors.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f))
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(vertical = 8.dp, horizontal = 10.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.Center
                                            ) {
                                                Icon(Icons.Outlined.ExpandLess, contentDescription = null, tint = if (isVert) windowColors.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f), modifier = Modifier.size(16.dp))
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Text(L.settings.dialog.vertical, fontSize = 12.sp, fontWeight = if (isVert) FontWeight.Bold else FontWeight.Normal, color = if (isVert) windowColors.primary else MaterialTheme.colorScheme.onSurface)
                                            }
                                        }

                                        Surface(
                                            modifier = Modifier
                                                .weight(1f)
                                                .clip(RoundedCornerShape(10.dp))
                                                .selectable(selected = !isVert, role = Role.RadioButton) { onSetFloatingSwitcherOrientation("HORIZONTAL") },
                                            shape = RoundedCornerShape(10.dp),
                                            color = if (!isVert) windowColors.primary.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surface,
                                            border = BorderStroke(1.dp, if (!isVert) windowColors.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f))
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(vertical = 8.dp, horizontal = 10.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.Center
                                            ) {
                                                Icon(Icons.Outlined.ChevronRight, contentDescription = null, tint = if (!isVert) windowColors.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f), modifier = Modifier.size(16.dp))
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Text(L.settings.dialog.horizontal, fontSize = 12.sp, fontWeight = if (!isVert) FontWeight.Bold else FontWeight.Normal, color = if (!isVert) windowColors.primary else MaterialTheme.colorScheme.onSurface)
                                            }
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(14.dp))
                                }

                                // Collapsed Pill Icon Selector
                                Text(
                                    text = L.settings.dialog.collapsedIcon,
                                    modifier = Modifier.searchableSetting(
                                        SettingsSection.APPEARANCE, L.settings.dialog.collapsedIcon, hint = L.settings.dialog.theIconOnTheSmallHandle,
                                        keywords = "switcher handle pill symbol"
                                    ),
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = L.settings.dialog.theIconOnTheSmallHandle,
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                val handleIcons = ai.antigem.ui.components.FloatingSwitcherHandleIcons
                                // an unknown saved id shows the default icon, so mark that one
                                val selectedHandleIcon = handleIcons.firstOrNull { it.first == floatingSwitcherHandleIcon }?.first
                                    ?: handleIcons.first().first
                                handleIcons.chunked(4).forEach { rowIcons ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 3.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        rowIcons.forEach { (iconId, icon) ->
                                            val isSelected = iconId == selectedHandleIcon
                                            Surface(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .clickable { onSetFloatingSwitcherHandleIcon(iconId) },
                                                shape = RoundedCornerShape(10.dp),
                                                color = if (isSelected) windowColors.primary.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surface,
                                                border = BorderStroke(1.dp, if (isSelected) windowColors.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f))
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(vertical = 10.dp),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Icon(
                                                        imageVector = icon,
                                                        contentDescription = iconId.replaceFirstChar { it.uppercase() },
                                                        tint = if (isSelected) windowColors.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                                                        modifier = Modifier.size(20.dp)
                                                    )
                                                }
                                            }
                                        }
                                        // a short last row keeps the same cell width
                                        repeat(4 - rowIcons.size) { Spacer(modifier = Modifier.weight(1f)) }
                                    }
                                }

                                Spacer(modifier = Modifier.height(14.dp))

                                if (iconPanelInUse) {
                                    // Auto-Collapse Timeout Selector
                                    Text(
                                        text = L.settings.dialog.autoCollapseTimeout,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = L.settings.dialog.automaticallyCollapsesIntoASmallHandle,
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                    val timeouts = listOf(0 to L.common.never, 3 to "3s", 5 to "5s", 10 to "10s", 15 to "15s")
                                    Row(
                                        modifier = Modifier.searchableSetting(
                                            SettingsSection.APPEARANCE, L.settings.dialog.autoCollapseTimeout, hint = L.settings.dialog.automaticallyCollapsesIntoASmallHandle,
                                            keywords = "switcher hide seconds delay"
                                        ).fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        timeouts.forEach { (sec, label) ->
                                            val isSelected = floatingSwitcherAutoCollapseSec == sec
                                            Surface(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .a11yMinTouchTarget(LocalTalkBackOn.current)
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .selectable(selected = isSelected, role = Role.RadioButton) { onSetFloatingSwitcherAutoCollapseSec(sec) },
                                                shape = RoundedCornerShape(8.dp),
                                                color = if (isSelected) windowColors.primary else MaterialTheme.colorScheme.surface,
                                                border = BorderStroke(1.dp, if (isSelected) windowColors.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.15f))
                                            ) {
                                                Box(
                                                    modifier = Modifier.padding(vertical = 6.dp),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Text(
                                                        text = label,
                                                        fontSize = 11.sp,
                                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                                        color = if (isSelected) Color.White else MaterialTheme.colorScheme.onSurface
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(14.dp))
                                }

                            }

                            var pagesOpen by rememberSaveable { mutableStateOf(false) }
                            LaunchedEffect(target?.token) {
                                if (target?.title == L.settings.dialog.customizeIconsOrder) pagesOpen = true
                            }
                            TextButton({ pagesOpen = !pagesOpen }, Modifier.fillMaxWidth()) {
                                Text(L.settings.studio.customizePages)
                                Icon(if (pagesOpen) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null)
                            }
                            if (pagesOpen) {
                                Text(
                                    text = L.settings.dialog.customizeIconsOrder,
                                    modifier = Modifier.searchableSetting(
                                        SettingsSection.APPEARANCE, L.settings.dialog.customizeIconsOrder, keywords = "switcher reorder hide pages items"
                                    ),
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(modifier = Modifier.height(6.dp))

                                val allAvailable = listOf("chat", "ide", "terminal", "browser", "notes", "files", "run", "private", "teams")
                                val visibleItems = floatingSwitcherItems
                                val currentItems = if ("settings" in visibleItems) visibleItems else visibleItems + "settings"
                                val displayedList = currentItems + allAvailable.filterNot { currentItems.contains(it) }

                                displayedList.forEach { itemId ->
                                    val isEnabled = currentItems.contains(itemId)
                                    val itemLabel = when (itemId) {
                                        "chat" -> L.common.chat
                                        "settings" -> L.common.settings
                                        "ide" -> L.settings.dialog.ideCodeEditor
                                        "terminal" -> L.common.terminal
                                        "browser" -> L.settings.dialog.webBrowser
                                        "notes" -> L.common.notesToDos
                                        "files" -> L.settings.dialog.filesFileExplorer
                                        "run" -> L.settings.dialog.runBuildRunCommands
                                        "private" -> L.privateSpace.settings.switcherLabel
                                        "teams" -> L.common.teams
                                        else -> itemId
                                    }
                                    val itemIcon = when (itemId) {
                                        "chat" -> Icons.Outlined.ChatBubbleOutline
                                        "settings" -> Icons.Outlined.Settings
                                        "ide" -> Icons.Outlined.Code
                                        "terminal" -> Icons.Outlined.Terminal
                                        "browser" -> Icons.Outlined.Language
                                        "notes" -> Icons.Outlined.EditNote
                                        "files" -> Icons.Outlined.FolderOpen
                                        "run" -> Icons.Outlined.PlayCircle
                                        "private" -> Icons.Outlined.Shield
                                        "teams" -> Icons.Outlined.Groups
                                        else -> Icons.Outlined.ChatBubbleOutline
                                    }

                                    Surface(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 3.dp),
                                        shape = RoundedCornerShape(8.dp),
                                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.5f),
                                        border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 10.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            val onToggleSwitcherItem: (Boolean) -> Unit = { checked ->
                                                val updated = if (checked) {
                                                    currentItems + itemId
                                                } else {
                                                    if (currentItems.size > 1) currentItems.filter { it != itemId } else currentItems
                                                }
                                                onSetFloatingSwitcherItems(updated)
                                            }
                                            val canToggle = itemId != "settings"
                                            val toggleModifier = if (canToggle) {
                                                Modifier.toggleRowSemantics(isEnabled, onToggleSwitcherItem, role = Role.Checkbox)
                                            } else Modifier
                                            Row(toggleModifier, verticalAlignment = Alignment.CenterVertically) {
                                                Checkbox(
                                                    checked = isEnabled,
                                                    enabled = canToggle,
                                                    onCheckedChange = onToggleSwitcherItem,
                                                    colors = CheckboxDefaults.colors(checkedColor = windowColors.primary),
                                                    modifier = Modifier.size(24.dp).mergedIntoRow()
                                                )
                                                Spacer(modifier = Modifier.width(8.dp))
                                                Icon(itemIcon, contentDescription = null, tint = if (isEnabled) windowColors.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f), modifier = Modifier.size(18.dp))
                                                Spacer(modifier = Modifier.width(8.dp))
                                                Text(
                                                    text = itemLabel,
                                                    fontSize = 12.sp,
                                                    color = if (isEnabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
                                                )
                                            }

                                            if (isEnabled) {
                                                val itemOrderIndex = currentItems.indexOf(itemId)
                                                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                                    IconButton(
                                                        onClick = {
                                                            if (itemOrderIndex > 0) {
                                                                val copy = currentItems.toMutableList()
                                                                val temp = copy[itemOrderIndex]
                                                                copy[itemOrderIndex] = copy[itemOrderIndex - 1]
                                                                copy[itemOrderIndex - 1] = temp
                                                                onSetFloatingSwitcherItems(copy)
                                                            }
                                                        },
                                                        enabled = itemOrderIndex > 0,
                                                        modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(26.dp)
                                                    ) {
                                                        Icon(Icons.Outlined.ExpandLess, contentDescription = L.settings.dialog.moveUp, modifier = Modifier.size(16.dp))
                                                    }
                                                    IconButton(
                                                        onClick = {
                                                            if (itemOrderIndex < currentItems.size - 1) {
                                                                val copy = currentItems.toMutableList()
                                                                val temp = copy[itemOrderIndex]
                                                                copy[itemOrderIndex] = copy[itemOrderIndex + 1]
                                                                copy[itemOrderIndex + 1] = temp
                                                                onSetFloatingSwitcherItems(copy)
                                                            }
                                                        },
                                                        enabled = itemOrderIndex < currentItems.size - 1,
                                                        modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(26.dp)
                                                    ) {
                                                        Icon(Icons.Outlined.ExpandMore, contentDescription = L.settings.dialog.moveDown, modifier = Modifier.size(16.dp))
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.height(10.dp))

                            if (!switcherDocked) {
                                // Reset Position Button
                                OutlinedButton(
                                    onClick = onResetFloatingSwitcherPosition,
                                    modifier = Modifier.searchableSetting(
                                        SettingsSection.APPEARANCE, L.settings.dialog.resetScreenPositionToRightCenter, keywords = "switcher pill move back"
                                    ).fillMaxWidth(),
                                    shape = RoundedCornerShape(8.dp),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = windowColors.primary)
                                ) {
                                    Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(L.settings.dialog.resetScreenPositionToRightCenter, fontSize = 12.sp)
                                }
                            }
                        }
                    }

                    // Chat Header Icons Card: shortcut buttons in the chat's top bar, next to the project
                    ChatHeaderIconsCard(
                        items = chatHeaderItems,
                        hidden = chatHeaderHidden,
                        labels = chatHeaderLabels,
                        cardBg = cardBg,
                        cardBorder = cardBorder,
                        onSetItems = onSetChatHeaderItems,
                        onSetHidden = onSetChatHeaderHidden,
                        onSetLabels = onSetChatHeaderLabels
                    )

                    // Standalone Terminal Launcher Icon & Style Settings (PackageManager as source of truth)
                    val context = LocalContext.current
                    val authPrefs = remember(context) { ai.antigem.data.preferences.AuthPreferences(context) }
                    var isTerminalLauncherEnabled by remember(context) {
                        mutableStateOf(ai.antigem.data.preferences.TerminalLauncherManager.isLauncherEnabled(context))
                    }
                    var terminalLauncherStyle by remember(context) {
                        mutableStateOf(ai.antigem.data.preferences.TerminalLauncherManager.getLauncherStyle(context))
                    }
                    val coroutineScope = rememberCoroutineScope()

                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = cardBg,
                        border = cardBorder,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp)
                        ) {
                            val onToggleTerminalLauncher: (Boolean) -> Unit = { enable ->
                                isTerminalLauncherEnabled = enable
                                ai.antigem.data.preferences.TerminalLauncherManager.applyLauncherSetting(
                                    context = context,
                                    enabled = enable,
                                    style = terminalLauncherStyle
                                )
                                coroutineScope.launch {
                                    authPrefs.setTerminalLauncherEnabled(enable)
                                }
                            }
                            Row(
                                modifier = Modifier.searchableSetting(
                                    SettingsSection.APPEARANCE, L.settings.dialog.separateTerminalAppIcon, hint = L.settings.dialog.showADedicatedTerminalIconOn,
                                    keywords = "launcher home shortcut antiterm"
                                ).fillMaxWidth().toggleRowSemantics(isTerminalLauncherEnabled, onToggleTerminalLauncher),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                    Text(
                                        text = L.settings.dialog.separateTerminalAppIcon,
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = L.settings.dialog.showADedicatedTerminalIconOn,
                                        fontSize = 11.5.sp,
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                                    )
                                }
                                Switch(
                                    checked = isTerminalLauncherEnabled,
                                    modifier = Modifier.mergedIntoRow(),
                                    onCheckedChange = onToggleTerminalLauncher,
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = Color.White,
                                        checkedTrackColor = windowColors.primary
                                    )
                                )
                            }

                            AnimatedVisibility(
                                visible = isTerminalLauncherEnabled,
                                enter = fadeIn() + expandVertically(),
                                exit = fadeOut() + shrinkVertically()
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 12.dp)
                                ) {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(vertical = 8.dp),
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f)
                                    )

                                    Text(
                                        text = L.settings.dialog.launcherIconNameStyle,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
                                        modifier = Modifier.searchableSetting(
                                            SettingsSection.APPEARANCE, L.settings.dialog.launcherIconNameStyle, keywords = "antiterm kiriterm termux terminal classic"
                                        ).padding(bottom = 8.dp)
                                    )

                                    // Option 1: AntiTerm
                                    val isAntiTerm = terminalLauncherStyle == ai.antigem.data.preferences.TerminalLauncherManager.STYLE_ANTITERM
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (isAntiTerm) windowColors.primary.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
                                        border = BorderStroke(
                                            1.dp,
                                            if (isAntiTerm) windowColors.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)
                                        ),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .selectable(selected = isAntiTerm, role = Role.RadioButton) {
                                                terminalLauncherStyle = ai.antigem.data.preferences.TerminalLauncherManager.STYLE_ANTITERM
                                                ai.antigem.data.preferences.TerminalLauncherManager.applyLauncherSetting(
                                                    context = context,
                                                    enabled = true,
                                                    style = ai.antigem.data.preferences.TerminalLauncherManager.STYLE_ANTITERM
                                                )
                                                coroutineScope.launch {
                                                    authPrefs.setTerminalLauncherStyle(ai.antigem.data.preferences.TerminalLauncherManager.STYLE_ANTITERM)
                                                }
                                            }
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(10.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(32.dp)
                                                    .clip(RoundedCornerShape(8.dp)),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                ai.antigem.ui.components.AppIconImage(
                                                    contentDescription = "KiriTerm",
                                                    modifier = Modifier.matchParentSize()
                                                )
                                            }

                                            Spacer(modifier = Modifier.width(10.dp))

                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = "KiriTerm",
                                                    fontSize = 13.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = MaterialTheme.colorScheme.onSurface
                                                )
                                                Text(
                                                    text = L.settings.dialog.modernAntigemStyledIconName,
                                                    fontSize = 10.5.sp,
                                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                                                )
                                            }

                                            RadioButton(
                                                selected = isAntiTerm,
                                                modifier = Modifier.mergedIntoRow(),
                                                onClick = {
                                                    terminalLauncherStyle = ai.antigem.data.preferences.TerminalLauncherManager.STYLE_ANTITERM
                                                    ai.antigem.data.preferences.TerminalLauncherManager.applyLauncherSetting(
                                                        context = context,
                                                        enabled = true,
                                                        style = ai.antigem.data.preferences.TerminalLauncherManager.STYLE_ANTITERM
                                                    )
                                                    coroutineScope.launch {
                                                        authPrefs.setTerminalLauncherStyle(ai.antigem.data.preferences.TerminalLauncherManager.STYLE_ANTITERM)
                                                    }
                                                },
                                                colors = RadioButtonDefaults.colors(selectedColor = windowColors.primary)
                                            )
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(6.dp))

                                    // Option 2: Termux Classic
                                    val isTermux = terminalLauncherStyle == ai.antigem.data.preferences.TerminalLauncherManager.STYLE_TERMUX
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (isTermux) windowColors.primary.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
                                        border = BorderStroke(
                                            1.dp,
                                            if (isTermux) windowColors.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)
                                        ),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .selectable(selected = isTermux, role = Role.RadioButton) {
                                                terminalLauncherStyle = ai.antigem.data.preferences.TerminalLauncherManager.STYLE_TERMUX
                                                ai.antigem.data.preferences.TerminalLauncherManager.applyLauncherSetting(
                                                    context = context,
                                                    enabled = true,
                                                    style = ai.antigem.data.preferences.TerminalLauncherManager.STYLE_TERMUX
                                                )
                                                coroutineScope.launch {
                                                    authPrefs.setTerminalLauncherStyle(ai.antigem.data.preferences.TerminalLauncherManager.STYLE_TERMUX)
                                                }
                                            }
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(10.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(32.dp)
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(Color.Black)
                                                    .padding(3.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                androidx.compose.foundation.Image(
                                                    painter = androidx.compose.ui.res.painterResource(id = ai.antigem.R.drawable.ic_termux_foreground),
                                                    contentDescription = L.common.termux,
                                                    modifier = Modifier.size(24.dp)
                                                )
                                            }

                                            Spacer(modifier = Modifier.width(10.dp))

                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = L.common.termux,
                                                    fontSize = 13.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = MaterialTheme.colorScheme.onSurface
                                                )
                                                Text(
                                                    text = L.settings.dialog.classicPromptIconName,
                                                    fontSize = 10.5.sp,
                                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                                                )
                                            }

                                            RadioButton(
                                                selected = isTermux,
                                                modifier = Modifier.mergedIntoRow(),
                                                onClick = {
                                                    terminalLauncherStyle = ai.antigem.data.preferences.TerminalLauncherManager.STYLE_TERMUX
                                                    ai.antigem.data.preferences.TerminalLauncherManager.applyLauncherSetting(
                                                        context = context,
                                                        enabled = true,
                                                        style = ai.antigem.data.preferences.TerminalLauncherManager.STYLE_TERMUX
                                                    )
                                                    coroutineScope.launch {
                                                        authPrefs.setTerminalLauncherStyle(ai.antigem.data.preferences.TerminalLauncherManager.STYLE_TERMUX)
                                                    }
                                                },
                                                colors = RadioButtonDefaults.colors(selectedColor = windowColors.primary)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun TypographySettings(
    chatFontScale: Float, onSetChatFontScale: (Float) -> Unit, onApplyAppFontScale: (Float) -> Unit,
    groupAgentSteps: Boolean, onToggleGroupAgentSteps: (Boolean) -> Unit, groupStepsMin: Int,
    onSetGroupStepsMin: (Int) -> Unit, showMessageStats: Boolean, onToggleShowMessageStats: (Boolean) -> Unit,
    cardBg: Color, cardBorder: BorderStroke
) {
    val windowColors = LocalWindowColors.current
    val panels = panelOptions()
    val showReplyCost by ai.antigem.data.preferences.ReplyCostSetting.show.collectAsState()
    var scenario by rememberSaveable { mutableStateOf(ChatPreviewScenario.RICH) }
    val appFontScale = ai.antigem.theme.LocalAppFontScale.current
    var pendingAppFontScale by remember(appFontScale) { mutableFloatStateOf(appFontScale) }
    AppearanceCard(cardBg, cardBorder) {
        val theme = ThemeManager.current
        ThemeDraftPreview(theme, theme.appearance ?: ThemeAppearance(), PreviewScene.CHAT,
            Modifier.fillMaxWidth().height(240.dp), fullScreen = false, scenario = scenario,
            interactive = true, chatDisplay = ChatPreviewDisplay(
                fontScale = chatFontScale, appFontScale = pendingAppFontScale,
                appliedAppFontScale = appFontScale,
                // The preview conversation contains three agent steps.
                groupAgentSteps = groupAgentSteps && groupStepsMin <= 3,
                showMessageStats = showMessageStats, showReplyCost = showReplyCost,
                densePills = panels.dense, contextFirst = panels.contextFirst))
        PreviewChoices(scenario, listOf(
            ChatPreviewScenario.RICH to L.settings.studio.scenarioRich,
            ChatPreviewScenario.THINKING to L.settings.studio.scenarioThinking,
            ChatPreviewScenario.TOOLS to L.settings.studio.scenarioTools,
            ChatPreviewScenario.CODE to L.settings.studio.scenarioCode,
            ChatPreviewScenario.CONVERSATION to L.settings.studio.scenarioConversation
        )) { scenario = it }
    }
    AppearanceCard(cardBg, cardBorder) {
        Text(L.settings.studio.textScalingTitle, style = MaterialTheme.typography.titleMedium)
        Column(Modifier.fillMaxWidth().searchableSetting(
            SettingsSection.APPEARANCE, L.settings.dialog.appTextSize, hint = L.settings.dialog.settingsListsMenusAndDialogsChat,
            keywords = "font zoom scale bigger smaller"
        ).padding(vertical = 4.dp)) {
            Text(
                text = L.settings.dialog.appTextSizeValue((pendingAppFontScale * 100).roundToInt()),
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = L.settings.dialog.settingsListsMenusAndDialogsChat,
                fontSize = 11.5.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
            )
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = cardBg),
            border = cardBorder
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("A", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
                    Spacer(modifier = Modifier.width(10.dp))
                    Slider(
                        value = pendingAppFontScale,
                        // 5% steps
                        onValueChange = { pendingAppFontScale = (it * 20).roundToInt() / 20f },
                        valueRange = ai.antigem.theme.AppFontScale.MIN..ai.antigem.theme.AppFontScale.MAX,
                        steps = 10,
                        modifier = Modifier.weight(1f),
                        colors = SliderDefaults.colors(
                            thumbColor = windowColors.primary,
                            activeTrackColor = windowColors.primary
                        )
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text("A", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
                }

                Spacer(modifier = Modifier.height(8.dp))

                // drawn at the slider's size (this page itself still has the size the screen started with)
                Text(
                    text = L.settings.dialog.thisIsHowTheAppsText,
                    fontSize = (14f * pendingAppFontScale / appFontScale).sp,
                    color = MaterialTheme.colorScheme.onSurface
                )

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = { pendingAppFontScale = 1f },
                        enabled = pendingAppFontScale != 1f
                    ) {
                        Text(L.settings.dialog.reset, color = if (pendingAppFontScale != 1f) windowColors.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f))
                    }
                    Button(
                        onClick = { onApplyAppFontScale(pendingAppFontScale) },
                        enabled = pendingAppFontScale != appFontScale,
                        colors = ButtonDefaults.buttonColors(containerColor = windowColors.primary, contentColor = Color.White)
                    ) {
                        Text(L.settings.dialog.apply)
                    }
                }
            }
        }
        HorizontalDivider()
        Row(
            modifier = Modifier.searchableSetting(
                SettingsSection.APPEARANCE, L.settings.dialog.chatTextSize, hint = L.settings.dialog.scalesMessagesMarkdownAndCodeBlocks,
                keywords = "font zoom scale message bigger smaller"
            ).fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = L.settings.dialog.chatTextScalingValue((chatFontScale * 100).toInt()),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = L.settings.dialog.scalesMessagesMarkdownAndCodeBlocks,
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("A", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
            Spacer(modifier = Modifier.width(10.dp))
            Slider(
                value = chatFontScale,
                onValueChange = onSetChatFontScale,
                valueRange = 0.75f..1.60f,
                steps = 16,
                modifier = Modifier.weight(1f),
                colors = SliderDefaults.colors(
                    thumbColor = windowColors.primary,
                    activeTrackColor = windowColors.primary
                )
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text("A", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
        }

        Spacer(modifier = Modifier.height(8.dp))

        val presets = listOf(0.85f to L.settings.dialog.small, 1.00f to L.settings.dialog.normal, 1.15f to L.settings.dialog.medium, 1.30f to L.settings.dialog.large, 1.50f to L.settings.dialog.huge)
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            presets.forEach { (scale, label) ->
                val isSelected = kotlin.math.abs(chatFontScale - scale) < 0.04f
                Surface(
                    modifier = Modifier
                        .widthIn(min = 64.dp)
                        .a11yMinTouchTarget(LocalTalkBackOn.current)
                        .clip(RoundedCornerShape(8.dp))
                        .selectable(selected = isSelected, role = Role.RadioButton) { onSetChatFontScale(scale) },
                    shape = RoundedCornerShape(8.dp),
                    color = if (isSelected) windowColors.primary else MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, if (isSelected) windowColors.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.15f))
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            fontSize = 11.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            color = if (isSelected) Color.White else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }
    }
    AppearanceCard(cardBg, cardBorder) {
        Text(L.settings.studio.chatFeedTitle, style = MaterialTheme.typography.titleMedium)
        Column(
            modifier = Modifier.searchableSetting(
                SettingsSection.APPEARANCE, L.settings.dialog.groupAgentSteps, hint = L.settings.dialog.runsOfThinkingAndToolCalls,
                keywords = "fold collapse tool calls pill"
            ).fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().toggleRowSemantics(groupAgentSteps, onToggleGroupAgentSteps),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = L.settings.dialog.groupAgentSteps,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = L.settings.dialog.runsOfThinkingAndToolCalls,
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                    )
                }
                Switch(
                    checked = groupAgentSteps,
                    modifier = Modifier.mergedIntoRow(),
                    onCheckedChange = onToggleGroupAgentSteps,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = windowColors.primary
                    )
                )
            }
            // Fold after: how many steps in a row fold into a pill (1+ = every run, even a single step)
            if (groupAgentSteps) {
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = L.settings.dialog.foldAfterStepsInARow,
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.searchableSetting(
                        SettingsSection.APPEARANCE, L.settings.dialog.foldAfterStepsInARow,
                        keywords = "group agent minimum pill"
                    ).fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    (1..10).forEach { n ->
                        val isSelected = groupStepsMin == n
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .a11yMinTouchTarget(LocalTalkBackOn.current)
                                .clip(RoundedCornerShape(8.dp))
                                .selectable(selected = isSelected, role = Role.RadioButton) { onSetGroupStepsMin(n) },
                            shape = RoundedCornerShape(8.dp),
                            color = if (isSelected) windowColors.primary else MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, if (isSelected) windowColors.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.15f))
                        ) {
                            Box(
                                modifier = Modifier.padding(vertical = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "$n+",
                                    fontSize = 11.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (isSelected) Color.White else MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            }
        }
        HorizontalDivider()
        val context = LocalContext.current
        val experimental = experimentalLayoutEnabled()
        val setExperimental: (Boolean) -> Unit = { ExperimentalLayoutSetting.set(context, it) }
        Row(
            modifier = Modifier
                .searchableSetting(
                    SettingsSection.APPEARANCE, L.settings.dialog.experimentalLayout,
                    hint = L.settings.dialog.experimentalLayoutHelp, keywords = "chat workers session"
                )
                .fillMaxWidth()
                .padding(16.dp)
                .toggleRowSemantics(experimental, setExperimental),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text(L.settings.dialog.experimentalLayout, fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                Spacer(Modifier.height(2.dp))
                Text(L.settings.dialog.experimentalLayoutHelp, fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
            }
            Switch(
                checked = experimental,
                modifier = Modifier.mergedIntoRow(),
                onCheckedChange = setExperimental,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = windowColors.primary
                )
            )
        }
        HorizontalDivider()
        Row(
            modifier = Modifier
                .searchableSetting(
                    SettingsSection.APPEARANCE, L.settings.dialog.showMessageStats, hint = L.settings.dialog.tokenCountsCachePercentageAndTime,
                    keywords = "tokens usage time"
                )
                .fillMaxWidth()
                .padding(16.dp)
                .toggleRowSemantics(showMessageStats, onToggleShowMessageStats),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text(
                    text = L.settings.dialog.showMessageStats,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = L.settings.dialog.tokenCountsCachePercentageAndTime,
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                )
            }
            Switch(
                checked = showMessageStats,
                modifier = Modifier.mergedIntoRow(),
                onCheckedChange = onToggleShowMessageStats,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = windowColors.primary
                )
            )
        }

        // the reply's cost in those stats too (off by default; the details sheet always has it). Part of the
        // stats: greyed out while they are off
        val setReplyCost: (Boolean) -> Unit = { ai.antigem.data.preferences.ReplyCostSetting.set(it) }
        HorizontalDivider(
            modifier = Modifier.padding(horizontal = 0.dp),
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)
        )
        Row(
            modifier = Modifier
                .searchableSetting(
                    SettingsSection.APPEARANCE, L.settings.dialog.showReplyCost, hint = L.settings.dialog.whatEachReplyCostWhenTheAgent,
                    keywords = "price money dollars reply"
                )
                .fillMaxWidth()
                .alpha(if (showMessageStats) 1f else 0.45f)
                .padding(start = 28.dp, end = 16.dp, top = 12.dp, bottom = 12.dp)
                .toggleRowSemantics(showReplyCost, setReplyCost, enabled = showMessageStats),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text(
                    text = L.settings.dialog.showReplyCost,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = L.settings.dialog.whatEachReplyCostWhenTheAgent,
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                )
            }
            Switch(
                checked = showReplyCost,
                enabled = showMessageStats,
                modifier = Modifier.mergedIntoRow(),
                onCheckedChange = setReplyCost,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = windowColors.primary
                )
            )
        }
        HorizontalDivider()
        ChatPillPreferencesRows()
    }
}

/** Picks which shortcut icons the chat's top bar shows (none is fine) and their order, like the floating switcher. */
@Composable
private fun ChatHeaderIconsCard(
    items: List<String>,
    hidden: Boolean,
    labels: Map<String, String>,
    cardBg: Color,
    cardBorder: BorderStroke,
    onSetItems: (List<String>) -> Unit,
    onSetHidden: (Boolean) -> Unit,
    onSetLabels: (Map<String, String>) -> Unit
) {
    val windowColors = ai.antigem.theme.LocalWindowColors.current
    fun defaultLabel(itemId: String): String = when (itemId) {
        "newchat" -> L.settings.dialog.newChat
        "ide" -> L.settings.dialog.ideCodeEditor
        "terminal" -> L.common.terminal
        "browser" -> L.settings.dialog.webBrowser
        "notes" -> L.common.notesToDos
        "files" -> L.settings.dialog.filesFileExplorer
        "run" -> L.settings.dialog.runBuildRunCommands
        "more" -> L.settings.dialog.chatMenuHeaderItem
        "core" -> L.workspacePanel.core
        else -> itemId
    }
    var renaming by remember { mutableStateOf<String?>(null) }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = cardBg,
        border = cardBorder,
        modifier = Modifier.searchableSetting(
            SettingsSection.APPEARANCE, L.settings.dialog.chatHeaderIcons, hint = L.settings.dialog.shortcutButtonsInTheChatsTop,
            keywords = "top bar toolbar buttons shortcuts core panel right sidebar"
        ).fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = L.settings.dialog.chatHeaderIcons,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = L.settings.dialog.shortcutButtonsInTheChatsTop,
                fontSize = 11.5.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
            )

            Spacer(modifier = Modifier.height(14.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
            Spacer(modifier = Modifier.height(10.dp))

            val allAvailable = listOf("newchat", "ide", "terminal", "browser", "notes", "files", "run", "more", "core")
            val currentItems = items.filter { it in allAvailable }
            val availableItems = allAvailable.filterNot { currentItems.contains(it) }
            fun itemLabel(itemId: String): String = labels[itemId]?.takeIf { it.isNotBlank() } ?: defaultLabel(itemId)
            fun itemIcon(itemId: String): ImageVector = when (itemId) {
                "newchat" -> Icons.Outlined.AddComment
                "ide" -> Icons.Outlined.Code
                "terminal" -> Icons.Outlined.Terminal
                "browser" -> Icons.Outlined.Language
                "notes" -> Icons.Outlined.EditNote
                "files" -> Icons.Outlined.FolderOpen
                "run" -> Icons.Outlined.PlayCircle
                "more" -> Icons.Default.MoreVert
                "core" -> Icons.Outlined.Dashboard
                else -> Icons.Outlined.AddComment
            }

            // one switch hides the whole bar
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = L.settings.dialog.hideTopBar,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = L.settings.dialog.hideTopBarHint,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                    )
                }
                Switch(
                    checked = hidden,
                    onCheckedChange = onSetHidden,
                    colors = SwitchDefaults.colors(checkedTrackColor = windowColors.primary)
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // what the bar looks like right now, in order
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.55f))
                    .border(0.8.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Aa",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                )
                Spacer(modifier = Modifier.weight(1f))
                if (hidden) {
                    Text(
                        text = L.settings.dialog.topBarHidden,
                        fontSize = 10.5.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f)
                    )
                } else if (currentItems.isEmpty()) {
                    Text(
                        text = L.settings.dialog.noShortcuts,
                        fontSize = 10.5.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f)
                    )
                } else {
                    currentItems.forEach { itemId ->
                        Icon(
                            imageVector = itemIcon(itemId),
                            contentDescription = null,
                            tint = windowColors.primary.copy(alpha = 0.85f),
                            modifier = Modifier
                                .padding(start = 8.dp)
                                .size(16.dp)
                        )
                    }
                }
            }

            SectionLabel(L.settings.dialog.inTheBar, currentItems.size)
            currentItems.forEachIndexed { index, itemId ->
                HeaderItemRow(
                    icon = itemIcon(itemId),
                    label = itemLabel(itemId),
                    enabled = true,
                    canUp = index > 0,
                    canDown = index < currentItems.lastIndex,
                    onUp = { moveHeaderItem(currentItems, index, index - 1, onSetItems) },
                    onDown = { moveHeaderItem(currentItems, index, index + 1, onSetItems) },
                    onRename = { renaming = itemId },
                    onRemove = { onSetItems(currentItems - itemId) }
                )
            }
            if (availableItems.isNotEmpty()) {
                Spacer(modifier = Modifier.height(10.dp))
                SectionLabel(L.settings.dialog.availableShortcuts, availableItems.size)
                availableItems.forEach { itemId ->
                    HeaderItemRow(
                        icon = itemIcon(itemId),
                        label = itemLabel(itemId),
                        enabled = false,
                        onAdd = { onSetItems(currentItems + itemId) }
                    )
                }
            }
        }
    }

    // a custom name shows in this list and is read by TalkBack; the bar itself stays icons
    renaming?.let { itemId ->
        var text by remember(itemId, labels[itemId]) { mutableStateOf(labels[itemId].orEmpty()) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = {
                Text(
                    text = L.settings.dialog.renameShortcut,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column {
                    Text(
                        text = L.settings.dialog.renameShortcutHint,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it },
                        singleLine = true,
                        placeholder = { Text(defaultLabel(itemId), fontSize = 13.sp) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onSetLabels(if (text.isBlank()) labels - itemId else labels + (itemId to text.trim()))
                    renaming = null
                }) {
                    Text(L.common.save, fontSize = 13.5.sp)
                }
            },
            dismissButton = {
                Row {
                    if (labels[itemId] != null) {
                        TextButton(onClick = {
                            onSetLabels(labels - itemId)
                            renaming = null
                        }) {
                            Text(L.settings.dialog.resetName, fontSize = 13.5.sp)
                        }
                    }
                    TextButton(onClick = { renaming = null }) {
                        Text(L.common.cancel, fontSize = 13.5.sp)
                    }
                }
            },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(18.dp)
        )
    }
}

/** One shortcut row in the Chat Header Icons card: reorder and remove when in the bar, add when not. */
@Composable
private fun HeaderItemRow(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    canUp: Boolean = false,
    canDown: Boolean = false,
    onUp: (() -> Unit)? = null,
    onDown: (() -> Unit)? = null,
    onRename: (() -> Unit)? = null,
    onRemove: (() -> Unit)? = null,
    onAdd: (() -> Unit)? = null
) {
    val windowColors = ai.antigem.theme.LocalWindowColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(
                if (enabled) windowColors.primary.copy(alpha = 0.06f)
                else MaterialTheme.colorScheme.surface.copy(alpha = 0.4f)
            )
            .padding(start = 10.dp, end = 4.dp, top = 3.dp, bottom = 3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (enabled) windowColors.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f),
            modifier = Modifier.size(17.dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = label,
            fontSize = 12.sp,
            color = if (enabled) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f),
            modifier = Modifier.weight(1f)
        )
        if (enabled) {
            HeaderIconButton(Icons.Outlined.ExpandLess, L.settings.dialog.moveUp, canUp, onUp)
            HeaderIconButton(Icons.Outlined.ExpandMore, L.settings.dialog.moveDown, canDown, onDown)
            HeaderIconButton(Icons.Outlined.Edit, L.settings.dialog.renameShortcut, true, onRename)
            HeaderIconButton(
                Icons.Default.Close,
                L.settings.dialog.removeFromTopBar,
                enabled = true,
                onClick = onRemove,
                tint = windowColors.primary.copy(alpha = 0.7f)
            )
        } else {
            HeaderIconButton(Icons.Default.Add, L.settings.dialog.addToTopBar, enabled = true, onClick = onAdd)
        }
    }
}

@Composable
private fun HeaderIconButton(
    icon: ImageVector,
    description: String,
    enabled: Boolean,
    onClick: (() -> Unit)?,
    tint: Color? = null
) {
    val resolved = tint ?: MaterialTheme.colorScheme.onSurfaceVariant
    IconButton(
        onClick = { onClick?.invoke() },
        enabled = enabled && onClick != null,
        modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(26.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = if (enabled && onClick != null) resolved else resolved.copy(alpha = 0.25f),
            modifier = Modifier.size(16.dp)
        )
    }
}

@Composable
private fun SectionLabel(text: String, count: Int) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 2.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = text,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.3.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = "$count",
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
        )
    }
}

/** Moves an item inside the header list and saves the result. */
private fun moveHeaderItem(items: List<String>, from: Int, to: Int, onSetItems: (List<String>) -> Unit) {
    if (from == to || from !in items.indices || to !in items.indices) return
    val copy = items.toMutableList()
    copy.add(to, copy.removeAt(from))
    onSetItems(copy)
}
