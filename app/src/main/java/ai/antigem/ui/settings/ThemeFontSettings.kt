package ai.antigem.ui.settings

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.i18n.L
import ai.antigem.theme.AppTheme
import ai.antigem.theme.ClaudeTerracotta
import ai.antigem.theme.ThemeAppearance
import ai.antigem.theme.ThemeFontImport
import ai.antigem.theme.ThemeFonts
import ai.antigem.theme.ThemeManager
import ai.antigem.theme.ThemeTokens
import ai.antigem.theme.themeHasArt
import ai.antigem.ui.settings.search.SearchableSetting
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class FontSlot { UI, CODE }

/**
 * Settings → Themes: the UI font and code font of the theme on screen.
 *
 * Choices are staged locally and only written when Save is tapped (Save is explicit). Saving a custom theme keeps
 * every unrelated appearance field; saving a built-in theme opens a named custom copy dialog so the original and
 * the Light/Dark/Auto mode stay intact. Local fonts are imported through the Android document picker, streamed and
 * validated by [ThemeFontImport], and listed for both selectors.
 */
@Composable
fun ThemeFontSettings(cardBg: Color) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val activeTheme = ThemeManager.current
    val savedUiFont = activeTheme.appearance?.uiFont
    val savedMonoFont = activeTheme.appearance?.monoFont

    // Keyed by the active theme so selecting another theme or saving resets the staged choices.
    var uiFont by remember(activeTheme) { mutableStateOf(savedUiFont) }
    var monoFont by remember(activeTheme) { mutableStateOf(savedMonoFont) }

    var localFonts by remember { mutableStateOf<List<String>>(emptyList()) }
    var localFontsVersion by remember { mutableIntStateOf(0) }
    LaunchedEffect(context, localFontsVersion) {
        localFonts = withContext(Dispatchers.IO) { ThemeFonts.localFontIds(context) }
    }

    var importing by remember { mutableStateOf(false) }
    var importTarget by remember { mutableStateOf(FontSlot.UI) }
    val fontPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val target = importTarget
        scope.launch {
            importing = true
            val result = ThemeFontImport.import(context, uri)
            importing = false
            when (result) {
                is ThemeFontImport.Result.Success -> {
                    localFontsVersion++
                    if (target == FontSlot.UI) uiFont = result.value else monoFont = result.value
                    Toast.makeText(context, L.settings.themeFonts.imported, Toast.LENGTH_SHORT).show()
                }
                is ThemeFontImport.Result.Failure -> {
                    Toast.makeText(context, importErrorMessage(result.reason), Toast.LENGTH_LONG).show()
                }
            }
        }
    }
    fun pickFont(slot: FontSlot) {
        importTarget = slot
        // OpenDocument grants access only to the one document the user picks; the file is validated after streaming.
        fontPicker.launch(arrayOf("*/*"))
    }

    val dirty = uiFont != savedUiFont || monoFont != savedMonoFont

    fun appearanceWithFonts(t: AppTheme): ThemeAppearance? {
        val base = t.appearance ?: ThemeAppearance()
        return base.copy(uiFont = uiFont, monoFont = monoFont).takeUnless { it.isEmpty() }
    }

    fun saveActiveCustomTheme() {
        val t = activeTheme
        if (t.builtIn) return
        ThemeManager.saveCustom(t.copy(appearance = appearanceWithFonts(t)))
        Toast.makeText(context, L.settings.themeFonts.saved, Toast.LENGTH_SHORT).show()
    }

    fun createCustomCopy(name: String) {
        val t = activeTheme
        // Keep every color and wallpaper of the built-in theme, plus every unrelated appearance field.
        val wallpaper = when {
            t.wallpaper == AppTheme.WALLPAPER_IMAGE -> AppTheme.WALLPAPER_IMAGE
            t.wallpaper != null -> t.wallpaper
            t.builtIn && themeHasArt(t.id) -> AppTheme.WALLPAPER_ART + t.id
            else -> null
        }
        val colors = ThemeManager.resolvedColors(t).filterKeys { it in ThemeTokens.keys }
        val copy = ThemeManager.saveCustom(
            AppTheme(
                id = ThemeManager.newId(name),
                name = name.take(40),
                dark = t.dark,
                about = t.about,
                base = t.id,
                colors = colors,
                wallpaper = wallpaper,
                wallpaperFade = t.wallpaperFade,
                appearance = appearanceWithFonts(t)
            )
        )
        // Make the copy show for its side without changing the Light/Dark/Auto mode.
        ThemeManager.select(copy, switchMode = false)
        Toast.makeText(context, L.settings.themeFonts.copyCreated, Toast.LENGTH_SHORT).show()
    }

    var showCopyDialog by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column {
            Text(
                L.settings.themeFonts.title,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                L.settings.themeFonts.hint,
                fontSize = 11.5.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
            )
        }
        SearchableSetting(
            SettingsSection.THEMES,
            L.settings.themeFonts.uiFont,
            hint = L.settings.themeFonts.uiFontHint,
            keywords = "typography text font ui"
        ) {
            FontSelectorCard(
                title = L.settings.themeFonts.uiFont,
                hint = L.settings.themeFonts.uiFontHint,
                selected = uiFont,
                onSelect = { uiFont = it },
                localFonts = localFonts,
                importing = importing,
                onImport = { pickFont(FontSlot.UI) },
                cardBg = cardBg
            )
        }
        SearchableSetting(
            SettingsSection.THEMES,
            L.settings.themeFonts.monoFont,
            hint = L.settings.themeFonts.monoFontHint,
            keywords = "code monospace terminal syntax font"
        ) {
            FontSelectorCard(
                title = L.settings.themeFonts.monoFont,
                hint = L.settings.themeFonts.monoFontHint,
                selected = monoFont,
                onSelect = { monoFont = it },
                localFonts = localFonts,
                importing = importing,
                onImport = { pickFont(FontSlot.CODE) },
                cardBg = cardBg
            )
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                L.settings.themeFonts.saveHint,
                fontSize = 11.5.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = { if (activeTheme.builtIn) showCopyDialog = true else saveActiveCustomTheme() },
                enabled = dirty && !importing,
                shape = RoundedCornerShape(10.dp)
            ) {
                Text(L.settings.themeFonts.save, fontSize = 13.sp)
            }
        }
    }

    if (showCopyDialog) {
        CustomFontCopyDialog(
            theme = activeTheme,
            onDismiss = { showCopyDialog = false },
            onCreate = { name ->
                createCustomCopy(name)
                showCopyDialog = false
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FontSelectorCard(
    title: String,
    hint: String,
    selected: String?,
    onSelect: (String?) -> Unit,
    localFonts: List<String>,
    importing: Boolean,
    onImport: () -> Unit,
    cardBg: Color
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = cardBg,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
            Text(hint, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
            Spacer(Modifier.height(10.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth().selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FontChoice(L.settings.themeFonts.inherited, selected == null) { onSelect(null) }
                FontChoice(L.settings.themeFonts.default, selected == "default") { onSelect("default") }
                FontChoice(L.settings.themeFonts.sans, selected == "sans") { onSelect("sans") }
                FontChoice(L.settings.themeFonts.serif, selected == "serif") { onSelect("serif") }
                FontChoice(L.settings.themeFonts.monospace, selected == "monospace") { onSelect("monospace") }
                val localIds = (localFonts + listOfNotNull(ThemeFonts.localFontId(selected))).distinct()
                localIds.forEach { id ->
                    val value = ThemeFonts.valueForId(id)
                    FontChoice(L.settings.themeFonts.localFont(id), selected == value) { onSelect(value) }
                }
            }
            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                onClick = onImport,
                enabled = !importing,
                shape = RoundedCornerShape(10.dp)
            ) {
                Text(
                    if (importing) L.settings.themeFonts.importing else L.settings.themeFonts.importFont,
                    fontSize = 12.5.sp
                )
            }
        }
    }
}

@Composable
private fun FontChoice(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        text = label,
        fontSize = 12.5.sp,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        color = if (selected) ClaudeTerracotta else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) ClaudeTerracotta.copy(alpha = 0.14f) else Color.Transparent)
            .border(
                1.dp,
                if (selected) ClaudeTerracotta.copy(alpha = 0.45f) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
                RoundedCornerShape(14.dp)
            )
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    )
}

@Composable
private fun CustomFontCopyDialog(theme: AppTheme, onDismiss: () -> Unit, onCreate: (String) -> Unit) {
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

private fun importErrorMessage(reason: ThemeFontImport.Reason): String = when (reason) {
    ThemeFontImport.Reason.TOO_LARGE -> L.settings.themeFonts.errorTooLarge
    ThemeFontImport.Reason.INVALID_FONT -> L.settings.themeFonts.errorInvalid
    ThemeFontImport.Reason.UNREADABLE -> L.settings.themeFonts.errorUnreadable
    ThemeFontImport.Reason.STORAGE -> L.settings.themeFonts.errorStorage
    ThemeFontImport.Reason.TIMEOUT -> L.settings.themeFonts.errorTimeout
}
