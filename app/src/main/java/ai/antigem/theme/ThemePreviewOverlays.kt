package ai.antigem.theme

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.i18n.L
import ai.antigem.ui.drawer.panelOptions

import ai.antigem.ui.drawer.PanelFocus
import ai.antigem.ui.drawer.PanelMode
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.graphics.RectangleShape

@Composable
private fun SearchSample(label: String) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().background(c.surfaceContainerHigh, CircleShape).padding(14.dp, 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(Icons.Outlined.Search, null, Modifier.size(18.dp), tint = c.onSurfaceVariant)
        Text(label, style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
    }
}

@Composable
private fun Pill(text: String, active: Boolean = false) {
    val c = MaterialTheme.colorScheme
    Text(text, Modifier.background(if (active) c.primaryContainer else c.surfaceContainerHighest, CircleShape)
        .padding(10.dp, 6.dp), color = if (active) c.onPrimaryContainer else c.onSurfaceVariant,
        style = MaterialTheme.typography.labelMedium, maxLines = 1)
}

@Composable
internal fun BoxScope.FullScreenCoreSample(focus: PanelFocus, style: SurfaceStyle?) {
    val panels = panelOptions()
    val c = MaterialTheme.colorScheme
    val detached = panels.core != PanelMode.Classic
    val floating = panels.core == PanelMode.Floating
    val glass = focus.preset == 6
    val shape = if (detached) RoundedCornerShape(DrawerBackdrop.materialOf(style).cornerDp ?: 24.dp) else RectangleShape
    val fill = if (glass) .68f else DrawerBackdrop.materialOf(style).opacity ?: 1f
    Column(Modifier.align(Alignment.CenterEnd).fillMaxWidth(focus.width / 100f)
        .padding(if (detached) 8.dp else 0.dp)
        .wrapContentHeight(BiasAlignment.Vertical(if (floating) panels.coreBias else 0f))
        .fillMaxHeight(if (floating) panels.coreHeight else 1f)
        .clip(shape).background(c.surface.copy(alpha = fill))
        .appearanceTintBehind(DrawerBackdrop.tintColorOf(style), shape)
        .appearanceBorder(style, AppearanceEdge.DRAWER, shape, c.outlineVariant, if (detached) 1.dp else 0.dp)
        .verticalScroll(rememberScrollState()).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(L.settings.studio.sceneCore, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            Icon(Icons.Outlined.Settings, null)
            Icon(Icons.Outlined.Close, null)
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for (tab in listOf("Files", "Memory", "Commands", "Project")) {
                Text(tab, style = MaterialTheme.typography.labelMedium,
                    color = if (tab == "Files") c.primary else c.onSurfaceVariant)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Pill("Phone", true)
            Pill("Lab")
        }
        SearchSample("Search files")
        for ((group, files) in listOf(
            "Pinned" to listOf("PanelOptions.kt", "Theme.kt"),
            "Project" to listOf("app", "gradle", "README.md"),
            "Instructions" to listOf("AGENTS.md")
        )) {
            Text(group, color = c.primary, style = MaterialTheme.typography.labelMedium)
            for (file in files) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(if ('.' in file) Icons.Outlined.Description else Icons.Outlined.Folder,
                    null, Modifier.size(18.dp), tint = c.onSurfaceVariant)
                Text(file, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
internal fun BoxScope.FullScreenSheetSample(tokens: Map<String, Long>) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.align(Alignment.BottomCenter).widthIn(max = 620.dp).fillMaxWidth().fillMaxHeight(.78f)
        .background(c.surfaceContainerLow, RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
        .verticalScroll(rememberScrollState()).padding(18.dp, 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Spacer(Modifier.align(Alignment.CenterHorizontally).size(38.dp, 4.dp).background(c.outlineVariant, CircleShape))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Select model · 4", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Pill("5h", true)
            Pill("7d")
        }
        SearchSample("Search models")
        for ((index, model) in listOf("GPT-6.3-Astra", "GPT-5.4", "GPT-5.3-Codex", "GPT-5 mini").withIndex()) {
            val active = index == 0
            val shape = RoundedCornerShape(16.dp)
            val remaining = listOf(82, 18, 64, 92)[index]
            val ink = if (remaining < 25) token(tokens, "warning", c.secondary) else token(tokens, "success", c.tertiary)
            Column(Modifier.fillMaxWidth().background(c.surface, shape)
                .then(if (active) Modifier.border(1.dp, c.primary, shape) else Modifier).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(model, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    Text("$remaining%", color = ink, style = MaterialTheme.typography.labelMedium)
                    if (active) Icon(Icons.Outlined.Check, null, Modifier.size(18.dp), tint = c.primary)
                }
                Box(Modifier.fillMaxWidth().height(5.dp).clip(CircleShape).background(c.surfaceVariant)) {
                    Spacer(Modifier.fillMaxHeight().fillMaxWidth(remaining / 100f).background(ink))
                }
                if (active) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (effort in listOf("Low", "Medium", "High", "XHigh")) Pill(effort, effort == "High")
                }
            }
        }
    }
}

@Composable
internal fun BoxScope.FullScreenDialogSample() {
    val c = MaterialTheme.colorScheme
    Column(Modifier.align(Alignment.Center).padding(24.dp).widthIn(max = 360.dp).fillMaxWidth()
        .background(c.surfaceContainerHigh, RoundedCornerShape(24.dp))
        .verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Icon(Icons.Outlined.Palette, null, tint = c.primary)
        Text("Apply theme?", style = MaterialTheme.typography.headlineSmall)
        Text("Use this palette and typography across your workspace. You can switch back in Appearance.",
            color = c.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        Row(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = {}) { Text("Cancel") }
            Button(onClick = {}) { Text("Confirm") }
        }
    }
}

@Composable
internal fun FullScreenSettingsSample(tokens: Map<String, Long>, interactive: Boolean) {
    val c = MaterialTheme.colorScheme
    var scale by remember { mutableFloatStateOf(1f) }
    var selected by remember { mutableStateOf("System") }
    Column(Modifier.fillMaxSize().background(c.background).verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(L.settings.studio.sceneSettings, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
        SearchSample("Search settings")
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((title, value) in listOf("Runtime" to "Phone", "Agents" to "3 ready",
                "Active Theme" to LocalWindowTheme.current.name)) {
                Column(Modifier.weight(1f).background(c.surfaceContainer, RoundedCornerShape(14.dp)).padding(10.dp)) {
                    Text(title, style = MaterialTheme.typography.labelSmall, color = c.onSurfaceVariant)
                    Text(value, style = MaterialTheme.typography.titleSmall, maxLines = 1)
                }
            }
        }
        Column(Modifier.fillMaxWidth().background(c.surfaceContainerLow, RoundedCornerShape(22.dp)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Appearance", style = MaterialTheme.typography.titleLarge)
            val accents = listOf("accent_pink", "accent_alt", "accent_teal")
            val icons = listOf(Icons.Outlined.Palette, Icons.Outlined.AutoAwesome, Icons.Outlined.TextFields)
            for ((index, label) in listOf("Dynamic colors", "Ambient effects", "Text size").withIndex()) {
                val accent = token(tokens, accents[index], listOf(c.primary, c.secondary, c.tertiary)[index])
                var checked by remember { mutableStateOf(index == 0) }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(icons[index], null, Modifier.size(36.dp).background(accent.copy(alpha = .14f), CircleShape)
                        .padding(8.dp), tint = accent)
                    Text(label, Modifier.weight(1f), fontSize = (14 * scale).sp)
                    if (index == 2) Text("${(scale * 100).toInt()}%", color = c.primary)
                    else Switch(checked, onCheckedChange = if (interactive) ({ checked = it }) else null)
                }
            }
            Slider(scale, { if (interactive) scale = it }, valueRange = .8f..1.3f)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (mode in listOf("System", "Light", "Dark")) {
                    FilterChip(selected == mode, { if (interactive) selected = mode }, { Text(mode) })
                }
            }
        }
    }
}

@Composable
fun MultiSceneGridSample(
    theme: AppTheme,
    appearance: ThemeAppearance,
    modifier: Modifier = Modifier,
    scenario: ChatPreviewScenario = ChatPreviewScenario.RICH,
    instantBlur: Boolean = false,
    focusOverride: PreviewFocusOverride? = null
) {
    val scenes = listOf(
        PreviewScene.CHAT to L.settings.studio.sceneChat,
        PreviewScene.SIDEBAR to L.settings.studio.sceneHistory,
        PreviewScene.CORE to L.settings.studio.sceneCore,
        PreviewScene.SETTINGS to L.settings.studio.sceneSettings
    )
    Column(modifier.fillMaxWidth().height(428.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (pair in scenes.chunked(2)) Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((scene, label) in pair) Box(Modifier.weight(1f).fillMaxHeight()) {
                ThemeDraftPreview(theme, appearance, scene, Modifier.fillMaxSize(), scenario = scenario,
                    instantBlur = instantBlur, interactive = false, showDockedBar = false, focusOverride = focusOverride)
                Text(label, Modifier.align(Alignment.TopEnd).padding(5.dp)
                    .background(Color.Black.copy(alpha = .62f), CircleShape).padding(7.dp, 3.dp),
                    color = Color.White, fontSize = 10.sp, lineHeight = 12.sp)
            }
        }
    }
}
