package ai.antigem.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.i18n.L
import ai.antigem.theme.ComponentStyles
import ai.antigem.theme.LocalWindowColors
import ai.antigem.theme.SurfaceStyle
import ai.antigem.theme.ThemeAppearance
import ai.antigem.theme.componentOverride
import ai.antigem.theme.componentStyle
import ai.antigem.ui.settings.search.SearchableSetting

/** The components belonging to each surface tab, in display order. */
internal fun componentKeysForSurface(surface: AppearanceSurface): List<String> = when (surface) {
    AppearanceSurface.GLOBAL -> emptyList()
    AppearanceSurface.CHAT -> listOf(
        ComponentStyles.TOP_BAR,
        ComponentStyles.COMPOSER,
        ComponentStyles.BUBBLES,
        ComponentStyles.THINKING,
        ComponentStyles.TOOLS,
        ComponentStyles.SWITCHER,
        ComponentStyles.CODE,
        ComponentStyles.SETTINGS
    )
    AppearanceSurface.SIDEBAR -> listOf(
        ComponentStyles.SIDEBAR_HEADER,
        ComponentStyles.SIDEBAR_ROW,
        ComponentStyles.SIDEBAR_FOOTER
    )
    AppearanceSurface.TERMINAL -> listOf(ComponentStyles.TERMINAL)
}

/**
 * Replaces [key]'s raw component override with [style], or removes it when [style] is null or has no allowed
 * fields left. Other components and surface styles are untouched.
 */
internal fun ThemeAppearance.withComponentOverride(key: String, style: SurfaceStyle?): ThemeAppearance {
    val canonical = ComponentStyles.normalizeKey(key) ?: return this
    val out = LinkedHashMap(components)
    val restricted = style?.let { ComponentStyles.restrict(it).bounded().takeUnless { s -> s.isEmpty() } }
    if (restricted == null) out.remove(canonical) else out[canonical] = restricted
    return copy(components = out)
}

internal fun componentLabel(key: String): String = when (ComponentStyles.normalizeKey(key)) {
    ComponentStyles.TOP_BAR -> L.settings.themeAppearance.componentTopBar
    ComponentStyles.COMPOSER -> L.settings.themeAppearance.componentComposer
    ComponentStyles.BUBBLES -> L.settings.themeAppearance.componentBubbles
    ComponentStyles.THINKING -> L.settings.themeAppearance.componentThinking
    ComponentStyles.TOOLS -> L.settings.themeAppearance.componentTools
    ComponentStyles.SIDEBAR_HEADER -> L.settings.themeAppearance.componentSidebarHeader
    ComponentStyles.SIDEBAR_ROW -> L.settings.themeAppearance.componentSidebarRow
    ComponentStyles.SIDEBAR_FOOTER -> L.settings.themeAppearance.componentSidebarFooter
    ComponentStyles.SWITCHER -> L.settings.themeAppearance.componentSwitcher
    ComponentStyles.CODE -> L.settings.themeAppearance.componentCode
    ComponentStyles.SETTINGS -> L.settings.themeAppearance.componentSettings
    ComponentStyles.TERMINAL -> L.settings.themeAppearance.componentTerminal
    else -> key
}

private fun componentSurfaceLabel(surface: AppearanceSurface): String = when (surface) {
    AppearanceSurface.GLOBAL -> L.settings.themeAppearance.chat
    AppearanceSurface.CHAT -> L.settings.themeAppearance.chat
    AppearanceSurface.SIDEBAR -> L.settings.themeAppearance.sidebar
    AppearanceSurface.TERMINAL -> L.settings.themeAppearance.terminal
}

/**
 * Compact per-surface component selector plus the raw override editor for the selected component. The editor
 * reuses the surface material/border/tint controls; inherited labels show the effective values from the surface.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AppearanceComponentSection(
    surface: AppearanceSurface,
    appearance: ThemeAppearance,
    selectedKey: String?,
    onSelect: (String?) -> Unit,
    onStyleUpdate: (componentKey: String, coalesceKey: String?, transform: (SurfaceStyle) -> SurfaceStyle) -> Unit,
    onClear: (componentKey: String) -> Unit,
    onCoalesceFinished: () -> Unit,
    blurSupported: Boolean
) {
    val keys = remember(surface) { componentKeysForSurface(surface) }
    val selected = selectedKey?.let { ComponentStyles.normalizeKey(it) }?.takeIf { it in keys }
    EditorCard {
        EditorSectionHeader(
            L.settings.themeAppearance.componentTitle,
            L.settings.themeAppearance.componentHint
        )
        SearchableSetting(
            SettingsSection.THEMES,
            L.settings.themeAppearance.componentTitle,
            hint = L.settings.themeAppearance.componentHint,
            keywords = "component override material tint topBar composer bubbles thinking tools sidebar header row footer switcher code settings terminal"
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                keys.forEach { key ->
                    AppearanceComponentChoice(
                        label = componentLabel(key),
                        selected = selected == key,
                        overridden = appearance.componentOverride(key) != null,
                        onClick = { onSelect(if (selected == key) null else key) }
                    )
                }
            }
        }

        if (selected != null) {
            val raw = appearance.componentOverride(selected) ?: SurfaceStyle()
            val effective = appearance.componentStyle(selected)
            HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        componentLabel(selected),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        L.settings.themeAppearance.componentInheritedFrom(componentSurfaceLabel(surface)),
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                    )
                }
                if (appearance.componentOverride(selected) != null) {
                    TextButton(onClick = { onClear(selected) }) {
                        Text(
                            L.settings.themeAppearance.clearComponent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            AppearanceMaterialSliders(
                style = raw,
                effectiveStyle = effective,
                prefix = "component:${surface.name}:$selected",
                blurSupported = blurSupported,
                blurTriState = true,
                onStyleUpdate = { coalesceKey, transform ->
                    onStyleUpdate(selected, coalesceKey, transform)
                },
                onCoalesceFinished = onCoalesceFinished
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
            AppearanceBorderControls(
                style = raw,
                effectiveStyle = effective,
                prefix = "component:${surface.name}:$selected",
                onStyleUpdate = { coalesceKey, transform ->
                    onStyleUpdate(selected, coalesceKey, transform)
                },
                onCoalesceFinished = onCoalesceFinished
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
            AppearanceTintControls(
                style = raw,
                effectiveStyle = effective,
                prefix = "component:${surface.name}:$selected",
                onStyleUpdate = { coalesceKey, transform ->
                    onStyleUpdate(selected, coalesceKey, transform)
                },
                onCoalesceFinished = onCoalesceFinished
            )
        }
    }
}

@Composable
private fun AppearanceComponentChoice(
    label: String,
    selected: Boolean,
    overridden: Boolean,
    onClick: () -> Unit
) {
    val windowColors = LocalWindowColors.current
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) windowColors.primary.copy(alpha = 0.14f) else Color.Transparent)
            .border(
                1.dp,
                if (selected) windowColors.primary.copy(alpha = 0.45f) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
                RoundedCornerShape(14.dp)
            )
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            fontSize = 12.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) windowColors.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f)
        )
        if (overridden) {
            Spacer(Modifier.width(5.dp))
            Box(
                Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(windowColors.primary)
            )
        }
    }
}
