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
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import ai.antigem.theme.LocalWindowColors
import ai.antigem.theme.ThemeAppearance
import ai.antigem.theme.ThemeFontImport
import ai.antigem.theme.ThemeFonts
import ai.antigem.ui.settings.search.SearchableSetting
import ai.antigem.ui.settings.search.searchableSetting
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class FontSlot { UI, CODE }

/**
 * Settings → Themes: the UI font and code font of the theme on screen.
 *
 * The choices edit the shared appearance draft owned by [ThemeGallery]; nothing is written until Save is tapped.
 * Local fonts are imported through the Android document picker, streamed and validated by [ThemeFontImport], and
 * listed for both selectors.
 */
@Composable
fun ThemeFontSettings(
    cardBg: Color,
    appearance: ThemeAppearance,
    onUpdate: ((ThemeAppearance) -> ThemeAppearance) -> Unit,
    dirty: Boolean,
    onSave: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val uiFont = appearance.uiFont
    val monoFont = appearance.monoFont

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
                    onUpdate { app ->
                        if (target == FontSlot.UI) app.copy(uiFont = result.value) else app.copy(monoFont = result.value)
                    }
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
                onSelect = { value -> onUpdate { it.copy(uiFont = value) } },
                localFonts = localFonts,
                cardBg = cardBg,
                importAction = {
                    SearchableSetting(
                        SettingsSection.THEMES,
                        L.settings.themeFonts.importUiFont,
                        hint = L.settings.themeFonts.importHint,
                        keywords = "font import ttf otf ui"
                    ) {
                        OutlinedButton(
                            onClick = { pickFont(FontSlot.UI) },
                            enabled = !importing,
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text(
                                if (importing) L.settings.themeFonts.importing else L.settings.themeFonts.importUiFont,
                                fontSize = 12.5.sp
                            )
                        }
                    }
                }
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
                onSelect = { value -> onUpdate { it.copy(monoFont = value) } },
                localFonts = localFonts,
                cardBg = cardBg,
                importAction = {
                    SearchableSetting(
                        SettingsSection.THEMES,
                        L.settings.themeFonts.importCodeFont,
                        hint = L.settings.themeFonts.importHint,
                        keywords = "font import ttf otf code monospace"
                    ) {
                        OutlinedButton(
                            onClick = { pickFont(FontSlot.CODE) },
                            enabled = !importing,
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text(
                                if (importing) L.settings.themeFonts.importing else L.settings.themeFonts.importCodeFont,
                                fontSize = 12.5.sp
                            )
                        }
                    }
                }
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
                onClick = onSave,
                enabled = dirty && !importing,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.searchableSetting(
                    SettingsSection.THEMES,
                    L.settings.themeFonts.save,
                    hint = L.settings.themeFonts.saveHint,
                    keywords = "fonts typography save apply"
                )
            ) {
                Text(L.settings.themeFonts.save, fontSize = 13.sp)
            }
        }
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
    cardBg: Color,
    importAction: @Composable () -> Unit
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
            importAction()
        }
    }
}

@Composable
private fun FontChoice(label: String, selected: Boolean, onClick: () -> Unit) {
    val windowColors = LocalWindowColors.current
    Text(
        text = label,
        fontSize = 12.5.sp,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        color = if (selected) windowColors.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) windowColors.primary.copy(alpha = 0.14f) else Color.Transparent)
            .border(
                1.dp,
                if (selected) windowColors.primary.copy(alpha = 0.45f) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
                RoundedCornerShape(14.dp)
            )
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    )
}

private fun importErrorMessage(reason: ThemeFontImport.Reason): String = when (reason) {
    ThemeFontImport.Reason.TOO_LARGE -> L.settings.themeFonts.errorTooLarge
    ThemeFontImport.Reason.INVALID_FONT -> L.settings.themeFonts.errorInvalid
    ThemeFontImport.Reason.UNREADABLE -> L.settings.themeFonts.errorUnreadable
    ThemeFontImport.Reason.STORAGE -> L.settings.themeFonts.errorStorage
    ThemeFontImport.Reason.TIMEOUT -> L.settings.themeFonts.errorTimeout
}
