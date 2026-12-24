package ai.antigem.ui.settings

import ai.antigem.i18n.L
import ai.antigem.ui.settings.search.searchableSetting
import ai.antigem.theme.ChatWallpaper
import ai.antigem.theme.LocalWindowColors
import ai.antigem.theme.LocalWindowTheme
import ai.antigem.theme.SurfaceKind
import ai.antigem.theme.SurfaceWallpaper
import ai.antigem.theme.surfaceAmbient
import ai.antigem.theme.themeHasWallpaper
import ai.antigem.theme.themeWallpaperPreview
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.ui.components.mergedIntoRow
import ai.antigem.ui.settings.search.SearchableSetting
import ai.antigem.ui.settings.search.SettingsSearchNav
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private const val DEFAULT_PICTURE_FADE = 0.55f

internal enum class ChatWallpaperSource { THEME, NONE, PICTURE }

private fun sourceOf(mode: ChatWallpaper.Mode): ChatWallpaperSource = when (mode) {
    ChatWallpaper.Mode.THEME -> ChatWallpaperSource.THEME
    ChatWallpaper.Mode.NONE -> ChatWallpaperSource.NONE
    ChatWallpaper.Mode.PICTURE -> ChatWallpaperSource.PICTURE
}

internal data class ChatWallpaperCardState(
    val showThemeHasNone: Boolean,
    val showNoneSuppressesThemePictures: Boolean,
    val showChatOverrideSupersedesDefaults: Boolean,
    val showPictureDefaults: Boolean
)

/**
 * What the global wallpaper card should explain for the current source:
 * - None suppresses theme pictures and per-surface wallpaper overrides ([ai.antigem.theme.hasSurfaceWallpaper] returns
 *   false first), so it takes precedence over a Chat override.
 * - Otherwise a non-empty Chat surface wallpaper override supersedes these global defaults in
 *   [ai.antigem.theme.themeWallpaperPreview] / [ai.antigem.theme.themeHasWallpaper].
 */
internal fun chatWallpaperCardState(
    source: ChatWallpaperSource,
    hasThemeWallpaper: Boolean,
    chatOverrideWallpaper: String?
): ChatWallpaperCardState {
    val hasChatOverride = chatOverrideWallpaper?.trim()?.isNotEmpty() == true
    return ChatWallpaperCardState(
        showThemeHasNone = source == ChatWallpaperSource.THEME && !hasThemeWallpaper && !hasChatOverride,
        showNoneSuppressesThemePictures = source == ChatWallpaperSource.NONE,
        showChatOverrideSupersedesDefaults = source != ChatWallpaperSource.NONE && hasChatOverride,
        showPictureDefaults = source == ChatWallpaperSource.PICTURE
    )
}

/**
 * Settings → Themes: the global source behind the chat and the sidebar: the theme's own wallpaper (themes that have
 * one), none, or the user's picture. Changes apply immediately. When My picture is selected, the fade and soften
 * defaults stay behind a labeled expander; the fade never drops below what keeps the text readable (see
 * [ChatWallpaper.minFade]).
 */
@Composable
fun ChatWallpaperCard(cardBg: Color) {
    val context = LocalContext.current
    val windowColors = LocalWindowColors.current
    val scope = rememberCoroutineScope()
    val mode = ChatWallpaper.mode
    val source = sourceOf(mode)
    val activeTheme = LocalWindowTheme.current
    val chatOverrideWallpaper = SurfaceWallpaper.styleOf(activeTheme, SurfaceKind.CHAT)?.wallpaper
    val cardState = chatWallpaperCardState(
        source = source,
        hasThemeWallpaper = themeHasWallpaper(activeTheme),
        chatOverrideWallpaper = chatOverrideWallpaper
    )
    val fade = ChatWallpaper.fade
    var pictureDefaultsExpanded by remember(mode) { mutableStateOf(false) }
    val searchTarget = SettingsSearchNav.target
    LaunchedEffect(searchTarget?.token, mode) {
        if (mode == ChatWallpaper.Mode.PICTURE && searchTarget?.section == SettingsSection.THEMES &&
            (searchTarget.title == L.settings.chatWallpaper.fade || searchTarget.title == L.settings.chatWallpaper.soften)
        ) {
            pictureDefaultsExpanded = true
        }
    }
    val choosePicture = rememberWallpaperPicker { uri ->
        scope.launch {
            if (!ChatWallpaper.setPicture(context, uri)) {
                android.widget.Toast.makeText(context, L.settings.chatWallpaper.couldNotOpen, android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = cardBg,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
        modifier = Modifier.searchableSetting(
            SettingsSection.THEMES, L.settings.chatWallpaper.title, hint = L.settings.chatWallpaper.hint,
            keywords = "background picture image photo"
        ).fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(L.settings.chatWallpaper.title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
            Text(L.settings.chatWallpaper.hint, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
            Spacer(Modifier.height(4.dp))
            Text(
                L.settings.chatWallpaper.appliesImmediately,
                fontSize = 11.5.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
            )
            Spacer(Modifier.height(10.dp))

            // Theme's · None · My picture
            Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                @Composable
                fun Choice(label: String, selected: Boolean, onClick: () -> Unit) {
                    Text(
                        text = label,
                        fontSize = 12.5.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (selected) windowColors.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (selected) windowColors.primary.copy(alpha = 0.14f) else Color.Transparent)
                            .border(1.dp, if (selected) windowColors.primary.copy(alpha = 0.45f) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f), RoundedCornerShape(14.dp))
                            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
                Choice(L.settings.chatWallpaper.theme, mode == ChatWallpaper.Mode.THEME) { ChatWallpaper.select(ChatWallpaper.Mode.THEME) }
                Choice(L.settings.chatWallpaper.none, mode == ChatWallpaper.Mode.NONE) { ChatWallpaper.select(ChatWallpaper.Mode.NONE) }
                Choice(L.settings.chatWallpaper.picture, mode == ChatWallpaper.Mode.PICTURE) {
                    // no picture yet: pick one first (the mode switches once it is saved)
                    if (ChatWallpaper.pictureReady) ChatWallpaper.select(ChatWallpaper.Mode.PICTURE) else choosePicture()
                }
            }

            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.Top) {
                // the active source in miniature: picture under its fade, theme art, or a plain theme background
                ChatWallpaperPreview(
                    modifier = if (mode == ChatWallpaper.Mode.PICTURE)
                        Modifier.clickable(onClickLabel = L.settings.chatWallpaper.changePicture) { choosePicture() }
                    else Modifier
                )
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = when (source) {
                            ChatWallpaperSource.THEME -> L.settings.chatWallpaper.theme
                            ChatWallpaperSource.NONE -> L.settings.chatWallpaper.none
                            ChatWallpaperSource.PICTURE -> L.settings.chatWallpaper.picture
                        },
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (cardState.showThemeHasNone) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            L.settings.chatWallpaper.themeHasNone,
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                        )
                    }
                    if (cardState.showNoneSuppressesThemePictures) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            L.settings.chatWallpaper.noneSuppressesThemePictures,
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                        )
                    }
                    if (cardState.showChatOverrideSupersedesDefaults) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            L.settings.chatWallpaper.chatOverrideSupersedesDefaults,
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                        )
                    }
                    if (source == ChatWallpaperSource.PICTURE) {
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(onClick = { choosePicture() }, shape = RoundedCornerShape(10.dp)) {
                            Text(L.settings.chatWallpaper.changePicture, fontSize = 13.sp)
                        }
                    }
                }
            }

            if (cardState.showPictureDefaults) {
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(
                            role = Role.Button,
                            onClickLabel = if (pictureDefaultsExpanded) L.common.collapse else L.common.expand
                        ) { pictureDefaultsExpanded = !pictureDefaultsExpanded }
                        .semantics {
                            stateDescription = if (pictureDefaultsExpanded) L.components.a11y.expanded else L.components.a11y.collapsed
                        }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            L.settings.chatWallpaper.globalPictureDefaults,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            L.settings.chatWallpaper.globalPictureDefaultsHint,
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                        )
                    }
                    Icon(
                        imageVector = if (pictureDefaultsExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
                    )
                }

                if (pictureDefaultsExpanded) {
                    val bg = MaterialTheme.colorScheme.background
                    val text = MaterialTheme.colorScheme.onBackground
                    // the user's choice, raised to what the theme's text needs on this picture
                    val least = ChatWallpaper.minFade(bg, text)
                    Spacer(Modifier.height(4.dp))
                    SearchableSetting(
                        SettingsSection.THEMES,
                        L.settings.chatWallpaper.fade,
                        hint = L.settings.chatWallpaper.fadeHint,
                        keywords = "fade transparency picture wallpaper"
                    ) {
                        AppearanceSlider(
                            title = L.settings.chatWallpaper.fade,
                            value = fade,
                            inheritedValue = DEFAULT_PICTURE_FADE,
                            range = 0f..0.95f,
                            format = { L.settings.themeAppearance.valuePercent((it * 100).roundToInt()) },
                            numericSpec = AppearanceNumericSpec(AppearanceNumericUnit.PERCENT),
                            onChange = { value -> if (value != null) ChatWallpaper.changeFade(value) },
                            onClear = { ChatWallpaper.changeFade(DEFAULT_PICTURE_FADE) }
                        )
                    }
                    if (least > fade) {
                        Text(
                            L.settings.chatWallpaper.atLeastValueHere((least * 100).roundToInt()),
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                        )
                    }

                    Spacer(Modifier.height(6.dp))
                    Row(
                        Modifier
                            .searchableSetting(
                                SettingsSection.THEMES, L.settings.chatWallpaper.soften, hint = L.settings.chatWallpaper.softenHint,
                                keywords = "blur wallpaper"
                            )
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            // one TalkBack item with its on/off state (same tap and ripple as before)
                            .toggleable(value = ChatWallpaper.soften, role = Role.Switch) { ChatWallpaper.changeSoften(it) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(L.settings.chatWallpaper.soften, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                            Text(L.settings.chatWallpaper.softenHint, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                        }
                        Switch(
                            checked = ChatWallpaper.soften,
                            onCheckedChange = { ChatWallpaper.changeSoften(it) },
                            colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = windowColors.primary),
                            modifier = Modifier.mergedIntoRow()
                        )
                    }
                }
            }
        }
    }
}

/**
 * The chat's look in miniature: the theme/picture wallpaper (or the solid theme background) plus the chat ambient
 * effect drawn once, with three placeholder text lines on top.
 */
@Composable
private fun ChatWallpaperPreview(modifier: Modifier = Modifier) {
    val background = MaterialTheme.colorScheme.background
    Box(
        modifier
            .size(width = 64.dp, height = 104.dp)
            .clip(RoundedCornerShape(10.dp))
            .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f), RoundedCornerShape(10.dp))
            .background(background)
            .themeWallpaperPreview()
            .surfaceAmbient(SurfaceKind.CHAT, background)
    ) {
        Column(Modifier.align(Alignment.Center).padding(8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            repeat(3) { i ->
                Box(
                    Modifier
                        .height(4.dp)
                        .width(if (i == 2) 26.dp else 44.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(MaterialTheme.colorScheme.onBackground.copy(alpha = 0.85f))
                )
            }
        }
    }
}
