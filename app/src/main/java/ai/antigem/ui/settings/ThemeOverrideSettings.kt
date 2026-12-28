package ai.antigem.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.i18n.L
import ai.antigem.theme.AppTheme
import ai.antigem.theme.LocalThemeScope
import ai.antigem.theme.LocalWindowColors
import ai.antigem.theme.ThemeManager
import ai.antigem.theme.ThemeOverrides
import ai.antigem.theme.ThemeScope
import ai.antigem.ui.settings.search.SearchableSetting

private enum class OverrideKind { CHAT, PROJECT }

private data class PickerTarget(val kind: OverrideKind, val dark: Boolean, val scopeId: String)

/**
 * Settings → Themes: per-chat and per-project light/dark theme overrides for this window.
 *
 * Reads the window's scope from [LocalThemeScope] (never a global active scope), only lists themes whose dark/light
 * side matches, and writes only through [ThemeOverrides.setChat] / [ThemeOverrides.setProject] when the user picks
 * a theme. It never changes the global theme selection or the appearance/font drafts, and merely opening Settings
 * changes nothing.
 */
@Composable
fun ThemeOverrideSettings(cardBg: Color) {
    val scope = LocalThemeScope.current
    val chatId = scope.chatId?.takeIf { it.isNotBlank() }
    val projectKey = scope.projectKey?.takeIf { it.isNotBlank() }
    val allThemes = ThemeManager.all()
    var picker by remember { mutableStateOf<PickerTarget?>(null) }
    // A picker opened for another chat/project must never apply to the newly active scope.
    LaunchedEffect(scope.chatId, scope.projectKey) { picker = null }

    // Subscribe to ThemeOverrides' StateFlows through its existing reactive resolve() read (which collects both
    // with collectAsStateWithLifecycle) so external updates (another window, forgetChat/forgetProject, remap)
    // recompose these rows and the open picker. The exact-id getters below are then read from that current snapshot.
    ThemeOverrides.resolve(
        scope = ThemeScope(chatId = chatId, projectKey = projectKey),
        dark = false,
        fallback = ThemeManager.themeFor(false)
    )

    fun idOf(kind: OverrideKind): String? = if (kind == OverrideKind.CHAT) chatId else projectKey
    fun storedOf(kind: OverrideKind, dark: Boolean): String? = idOf(kind)?.let { id ->
        if (kind == OverrideKind.CHAT) ThemeOverrides.chatIdFor(id, dark)
        else ThemeOverrides.projectIdFor(id, dark)
    }
    fun choose(kind: OverrideKind, dark: Boolean, themeId: String?) {
        val id = idOf(kind) ?: return
        if (kind == OverrideKind.CHAT) ThemeOverrides.setChat(id, dark, themeId)
        else ThemeOverrides.setProject(id, dark, themeId)
        picker = null
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = cardBg,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Column {
                Text(
                    L.settings.themeOverrides.title,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    L.settings.themeOverrides.hint,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                )
            }

            SearchableSetting(
                SettingsSection.THEMES,
                L.settings.themeOverrides.chatLight,
                hint = L.settings.themeOverrides.rowHint,
                keywords = "chat theme light override"
            ) {
                OverrideRow(
                    title = L.settings.themeOverrides.chatLight,
                    kind = OverrideKind.CHAT,
                    dark = false,
                    scopeId = chatId,
                    storedId = storedOf(OverrideKind.CHAT, false),
                    themes = allThemes,
                    onOpen = { idOf(OverrideKind.CHAT)?.let { picker = PickerTarget(OverrideKind.CHAT, false, it) } }
                )
            }

            SearchableSetting(
                SettingsSection.THEMES,
                L.settings.themeOverrides.chatDark,
                hint = L.settings.themeOverrides.rowHint,
                keywords = "chat theme dark override"
            ) {
                OverrideRow(
                    title = L.settings.themeOverrides.chatDark,
                    kind = OverrideKind.CHAT,
                    dark = true,
                    scopeId = chatId,
                    storedId = storedOf(OverrideKind.CHAT, true),
                    themes = allThemes,
                    onOpen = { idOf(OverrideKind.CHAT)?.let { picker = PickerTarget(OverrideKind.CHAT, true, it) } }
                )
            }

            SearchableSetting(
                SettingsSection.THEMES,
                L.settings.themeOverrides.projectLight,
                hint = L.settings.themeOverrides.rowHint,
                keywords = "project theme light override"
            ) {
                OverrideRow(
                    title = L.settings.themeOverrides.projectLight,
                    kind = OverrideKind.PROJECT,
                    dark = false,
                    scopeId = projectKey,
                    storedId = storedOf(OverrideKind.PROJECT, false),
                    themes = allThemes,
                    onOpen = { idOf(OverrideKind.PROJECT)?.let { picker = PickerTarget(OverrideKind.PROJECT, false, it) } }
                )
            }

            SearchableSetting(
                SettingsSection.THEMES,
                L.settings.themeOverrides.projectDark,
                hint = L.settings.themeOverrides.rowHint,
                keywords = "project theme dark override"
            ) {
                OverrideRow(
                    title = L.settings.themeOverrides.projectDark,
                    kind = OverrideKind.PROJECT,
                    dark = true,
                    scopeId = projectKey,
                    storedId = storedOf(OverrideKind.PROJECT, true),
                    themes = allThemes,
                    onOpen = { idOf(OverrideKind.PROJECT)?.let { picker = PickerTarget(OverrideKind.PROJECT, true, it) } }
                )
            }
        }
    }

    val target = picker
    val activeId = target?.let { if (it.kind == OverrideKind.CHAT) chatId else projectKey }
    if (target != null && activeId != null && target.scopeId == activeId) {
        val dark = target.dark
        val globalTheme = ThemeManager.themeFor(dark)
        val currentStored = if (target.kind == OverrideKind.CHAT) {
            ThemeOverrides.chatIdFor(target.scopeId, dark)
        } else {
            ThemeOverrides.projectIdFor(target.scopeId, dark)
        }
        val choices = allThemes.filter { it.dark == dark }
        val dialogTitle = when (target.kind) {
            OverrideKind.CHAT -> if (dark) L.settings.themeOverrides.pickerChatDark else L.settings.themeOverrides.pickerChatLight
            OverrideKind.PROJECT -> if (dark) L.settings.themeOverrides.pickerProjectDark else L.settings.themeOverrides.pickerProjectLight
        }
        AlertDialog(
            onDismissRequest = { picker = null },
            title = { Text(dialogTitle, fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    Text(
                        L.settings.themeOverrides.pickerHint,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
                    )
                    Spacer(Modifier.height(8.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        PickerItem(
                            label = L.settings.themeOverrides.inheritGlobalValue(globalTheme.name),
                            selected = currentStored == null
                        ) { choose(target.kind, dark, null) }
                        choices.forEach { theme ->
                            PickerItem(label = theme.name, selected = currentStored == theme.id) {
                                choose(target.kind, dark, theme.id)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { picker = null }) { Text(L.common.close) }
            }
        )
    }
}

@Composable
private fun OverrideRow(
    title: String,
    kind: OverrideKind,
    dark: Boolean,
    scopeId: String?,
    storedId: String?,
    themes: List<AppTheme>,
    onOpen: () -> Unit
) {
    val available = scopeId != null
    val globalTheme = ThemeManager.themeFor(dark)
    val scopedTheme = storedId?.let { id -> themes.firstOrNull { it.id == id && it.dark == dark } }
    val fallbackLabel = if (kind == OverrideKind.CHAT) L.settings.themeOverrides.noChat else L.settings.themeOverrides.noProject
    val buttonLabel = when {
        !available -> fallbackLabel
        storedId == null -> L.settings.themeOverrides.inheritGlobal
        scopedTheme != null -> scopedTheme.name
        else -> L.settings.themeOverrides.missingThemeShort
    }
    val status = when {
        !available -> fallbackLabel
        storedId == null -> L.settings.themeOverrides.globalTheme(globalTheme.name)
        scopedTheme != null -> L.settings.themeOverrides.scopedTheme(scopedTheme.name)
        else -> L.settings.themeOverrides.missingTheme(globalTheme.name)
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (available) 1f else 0.45f)
            )
            Text(
                status,
                fontSize = 11.5.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (available) 0.65f else 0.4f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(8.dp))
        OutlinedButton(
            onClick = onOpen,
            enabled = available,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.widthIn(min = 96.dp, max = 150.dp)
        ) {
            Text(
                buttonLabel,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun PickerItem(label: String, selected: Boolean, onClick: () -> Unit) {
    val windowColors = LocalWindowColors.current
    Text(
        text = label,
        fontSize = 13.sp,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
        color = if (selected) windowColors.primary else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) windowColors.primary.copy(alpha = 0.14f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp)
    )
}
