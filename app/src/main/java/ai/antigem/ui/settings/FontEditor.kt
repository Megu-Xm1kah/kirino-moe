package ai.antigem.ui.settings

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.ui.drawer.FocusDialog as Dialog
import androidx.compose.ui.window.DialogProperties
import ai.antigem.i18n.L
import ai.antigem.theme.FontTuning
import ai.antigem.theme.ThemeAppearance
import ai.antigem.theme.ThemeFontImport
import ai.antigem.theme.ThemeFonts
import ai.antigem.theme.ThemeTypography
import ai.antigem.theme.draftFontValues
import ai.antigem.theme.fontForRole
import ai.antigem.theme.tuningForRole
import ai.antigem.theme.withFontForRole
import ai.antigem.theme.withFontTuning
import ai.antigem.ui.settings.search.SearchableSetting
import ai.antigem.ui.settings.search.searchableSetting
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * Full-screen typography editor. It edits a local draft of the shared appearance, so closing without Save (or
 * discarding) leaves the shared font/appearance draft untouched; Save writes only this draft's typography fields
 * and preserves every unrelated appearance setting.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FontEditorDialog(
    initialAppearance: ThemeAppearance,
    galleryDirty: Boolean = false,
    onDismiss: () -> Unit,
    onSave: (ThemeAppearance) -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val initial = remember(initialAppearance) { initialAppearance.bounded() }
    var draft by remember(initial) { mutableStateOf(initial) }
    var role by remember { mutableStateOf(ThemeTypography.ROLE_UI) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var localFonts by remember { mutableStateOf<List<String>>(emptyList()) }
    var localFontsVersion by remember { mutableIntStateOf(0) }
    var importing by remember { mutableStateOf(false) }
    var importRole by remember { mutableStateOf(ThemeTypography.ROLE_UI) }
    var deleteCandidate by remember { mutableStateOf<String?>(null) }

    val localDirty = draft != initial
    val canSave = localDirty || galleryDirty
    val selectedFont = draft.fontForRole(role)
    val tuning = draft.tuningForRole(role)
    val typeface = ThemeFonts.rememberThemeFont(
        value = selectedFont,
        weight = tuning.weight,
        italic = tuning.italic
    )
    val usedLocalFontIds = draft.draftFontValues().mapNotNull { ThemeFonts.localFontId(it) }.toSet()

    LaunchedEffect(context, localFontsVersion) {
        localFonts = withContext(Dispatchers.IO) { ThemeFonts.localFontIds(context) }
    }

    val fontPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val targetRole = importRole
        scope.launch {
            importing = true
            val result = ThemeFontImport.import(context, uri)
            importing = false
            when (result) {
                is ThemeFontImport.Result.Success -> {
                    draft = draft.withFontForRole(targetRole, result.value).bounded()
                    localFontsVersion++
                    Toast.makeText(context, L.settings.themeFonts.imported, Toast.LENGTH_SHORT).show()
                }
                is ThemeFontImport.Result.Failure -> {
                    Toast.makeText(context, importErrorMessage(result.reason), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    fun pickFont(targetRole: String) {
        importRole = targetRole
        // OpenDocument with */* includes .ttf, .otf and .ttc font files.
        fontPicker.launch(arrayOf("*/*"))
    }

    fun updateFont(value: String?) {
        draft = draft.withFontForRole(role, value).bounded()
    }

    fun updateTuning(transform: (FontTuning) -> FontTuning) {
        val live = draft.tuningForRole(role)
        draft = draft.withFontTuning(role, transform(live)).bounded()
    }

    fun clearRole() {
        draft = draft.withFontForRole(role, null).withFontTuning(role, null).bounded()
    }

    fun clearAllFonts() {
        draft = draft.copy(uiFont = null, chatFont = null, monoFont = null, typography = emptyMap()).bounded()
    }

    fun requestClose() {
        if (localDirty) confirmDiscard = true else onDismiss()
    }

    Dialog(
        onDismissRequest = { requestClose() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false
        )
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            BoxWithConstraints(
                Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding()
            ) {
                val sampleSize = if (maxHeight < 420.dp) 14f else 17f
                Column(Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = { requestClose() }) {
                            Icon(Icons.Outlined.Close, L.settings.themeFonts.closeEditor)
                        }
                        Text(
                            L.settings.themeFonts.editorTitle,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = { onSave(draft.bounded()) },
                            enabled = canSave,
                            modifier = Modifier.searchableSetting(
                                SettingsSection.THEMES,
                                L.settings.themeFonts.save,
                                hint = L.settings.themeFonts.saveHint,
                                keywords = "fonts typography save apply"
                            )
                        ) {
                            Text(
                                L.common.save,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp
                            )
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))

                    // Role selector: UI / Chat / Code.
                    FlowRow(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        SearchableSetting(
                            SettingsSection.THEMES,
                            L.settings.themeFonts.uiFont,
                            hint = L.settings.themeFonts.uiFontHint,
                            keywords = "typography text font ui"
                        ) {
                            AppearanceChoice(L.settings.themeFonts.roleUi, role == ThemeTypography.ROLE_UI) {
                                role = ThemeTypography.ROLE_UI
                            }
                        }
                        SearchableSetting(
                            SettingsSection.THEMES,
                            L.settings.themeFonts.chatFont,
                            hint = L.settings.themeFonts.chatFontHint,
                            keywords = "typography text font chat messages"
                        ) {
                            AppearanceChoice(L.settings.themeFonts.roleChat, role == ThemeTypography.ROLE_CHAT) {
                                role = ThemeTypography.ROLE_CHAT
                            }
                        }
                        SearchableSetting(
                            SettingsSection.THEMES,
                            L.settings.themeFonts.monoFont,
                            hint = L.settings.themeFonts.monoFontHint,
                            keywords = "typography code monospace terminal syntax font"
                        ) {
                            AppearanceChoice(L.settings.themeFonts.roleCode, role == ThemeTypography.ROLE_CODE) {
                                role = ThemeTypography.ROLE_CODE
                            }
                        }
                    }

                    // Live sample with the selected role's typeface and tuning.
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)
                    ) {
                        Column(Modifier.padding(12.dp)) {
                            Text(
                                L.settings.themeFonts.sampleTitle,
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = L.settings.themeFonts.sampleText,
                                fontFamily = typeface ?: if (role == ThemeTypography.ROLE_CODE) FontFamily.Monospace else FontFamily.Default,
                                fontWeight = FontWeight((tuning.weight ?: 400).coerceIn(FontTuning.WEIGHT_MIN, FontTuning.WEIGHT_MAX)),
                                fontStyle = if (tuning.italic == true) FontStyle.Italic else FontStyle.Normal,
                                fontSize = (sampleSize * (tuning.scale ?: 1f)).sp,
                                letterSpacing = (tuning.letterSpacingSp ?: 0f).sp,
                                lineHeight = (sampleSize * 1.35f * (tuning.lineHeightScale ?: 1f)).sp,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }

                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
                        modifier = Modifier.padding(top = 6.dp)
                    )

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        EditorCard {
                            EditorSectionHeader(L.settings.themeFonts.typefaceTitle, L.settings.themeFonts.typefaceHint)
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                AppearanceChoice(L.settings.themeFonts.inherited, selectedFont == null) { updateFont(null) }
                                AppearanceChoice(L.settings.themeFonts.default, selectedFont == "default") { updateFont("default") }
                                AppearanceChoice(L.settings.themeFonts.sans, selectedFont == "sans") { updateFont("sans") }
                                AppearanceChoice(L.settings.themeFonts.serif, selectedFont == "serif") { updateFont("serif") }
                                AppearanceChoice(L.settings.themeFonts.monospace, selectedFont == "monospace") { updateFont("monospace") }
                                val localIds = (localFonts + listOfNotNull(ThemeFonts.localFontId(selectedFont))).distinct()
                                localIds.forEach { id ->
                                    val value = ThemeFonts.valueForId(id)
                                    AppearanceChoice(L.settings.themeFonts.localFont(id), selectedFont == value) {
                                        updateFont(value)
                                    }
                                }
                            }
                            SearchableSetting(
                                SettingsSection.THEMES,
                                L.settings.themeFonts.importFont,
                                hint = L.settings.themeFonts.importHint,
                                keywords = "font import ttf otf ttc file"
                            ) {
                                OutlinedButton(
                                    onClick = { pickFont(role) },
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

                        EditorCard {
                            EditorSectionHeader(L.settings.themeFonts.tuningTitle, L.settings.themeFonts.tuningHint)
                            SearchableSetting(
                                SettingsSection.THEMES,
                                L.settings.themeFonts.weight,
                                hint = L.settings.themeFonts.weightHint,
                                keywords = "font weight bold 700 regular medium semibold"
                            ) {
                                AppearanceSlider(
                                    title = L.settings.themeFonts.weight,
                                    value = tuning.weight?.toFloat(),
                                    inheritedValue = 400f,
                                    range = FontTuning.WEIGHT_MIN.toFloat()..FontTuning.WEIGHT_MAX.toFloat(),
                                    format = { weightLabel(it.roundToInt()) },
                                    numericSpec = AppearanceNumericSpec(AppearanceNumericUnit.NUMBER, decimals = 0),
                                    onChange = { value ->
                                        updateTuning { it.copy(weight = value?.roundToInt()?.coerceIn(FontTuning.WEIGHT_MIN, FontTuning.WEIGHT_MAX)) }
                                    },
                                    onClear = { updateTuning { it.copy(weight = null) } }
                                )
                            }
                            SearchableSetting(
                                SettingsSection.THEMES,
                                L.settings.themeFonts.italic,
                                hint = L.settings.themeFonts.italicHint,
                                keywords = "font italic slant"
                            ) {
                                Column {
                                    Text(
                                        L.settings.themeFonts.italic,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    FlowRow(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        AppearanceChoice(L.settings.themeFonts.inherited, tuning.italic == null) {
                                            updateTuning { it.copy(italic = null) }
                                        }
                                        AppearanceChoice(L.settings.themeFonts.italicOff, tuning.italic == false) {
                                            updateTuning { it.copy(italic = false) }
                                        }
                                        AppearanceChoice(L.settings.themeFonts.italicOn, tuning.italic == true) {
                                            updateTuning { it.copy(italic = true) }
                                        }
                                    }
                                }
                            }
                            SearchableSetting(
                                SettingsSection.THEMES,
                                L.settings.themeFonts.scale,
                                hint = L.settings.themeFonts.scaleHint,
                                keywords = "font scale size multiplier"
                            ) {
                                AppearanceSlider(
                                    title = L.settings.themeFonts.scale,
                                    value = tuning.scale,
                                    inheritedValue = 1f,
                                    range = FontTuning.SCALE_MIN..FontTuning.SCALE_MAX,
                                    format = { L.settings.themeAppearance.valueZoom(round2(it)) },
                                    numericSpec = AppearanceNumericSpec(AppearanceNumericUnit.ZOOM),
                                    onChange = { value -> updateTuning { it.copy(scale = value) } },
                                    onClear = { updateTuning { it.copy(scale = null) } }
                                )
                            }
                            SearchableSetting(
                                SettingsSection.THEMES,
                                L.settings.themeFonts.letterSpacing,
                                hint = L.settings.themeFonts.letterSpacingHint,
                                keywords = "font letter spacing sp tracking"
                            ) {
                                AppearanceSlider(
                                    title = L.settings.themeFonts.letterSpacing,
                                    value = tuning.letterSpacingSp,
                                    inheritedValue = 0f,
                                    range = FontTuning.LETTER_SPACING_MIN..FontTuning.LETTER_SPACING_MAX,
                                    format = { L.settings.themeFonts.valueSp(round2(it)) },
                                    numericSpec = AppearanceNumericSpec(AppearanceNumericUnit.NUMBER, signed = true),
                                    onChange = { value -> updateTuning { it.copy(letterSpacingSp = value) } },
                                    onClear = { updateTuning { it.copy(letterSpacingSp = null) } }
                                )
                            }
                            SearchableSetting(
                                SettingsSection.THEMES,
                                L.settings.themeFonts.lineHeight,
                                hint = L.settings.themeFonts.lineHeightHint,
                                keywords = "font line height multiplier leading"
                            ) {
                                AppearanceSlider(
                                    title = L.settings.themeFonts.lineHeight,
                                    value = tuning.lineHeightScale,
                                    inheritedValue = 1f,
                                    range = FontTuning.LINE_HEIGHT_MIN..FontTuning.LINE_HEIGHT_MAX,
                                    format = { L.settings.themeAppearance.valueZoom(round2(it)) },
                                    numericSpec = AppearanceNumericSpec(AppearanceNumericUnit.ZOOM),
                                    onChange = { value -> updateTuning { it.copy(lineHeightScale = value) } },
                                    onClear = { updateTuning { it.copy(lineHeightScale = null) } }
                                )
                            }
                        }

                        if (localFonts.isNotEmpty()) {
                            EditorCard {
                                EditorSectionHeader(
                                    L.settings.themeFonts.importedFontsTitle,
                                    L.settings.themeFonts.importedFontsHint
                                )
                                localFonts.forEach { id ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            L.settings.themeFonts.localFont(id),
                                            fontSize = 12.5.sp,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.weight(1f)
                                        )
                                        if (id in usedLocalFontIds) {
                                            Text(
                                                L.settings.themeFonts.fontInUse,
                                                fontSize = 11.5.sp,
                                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                                            )
                                        } else {
                                            TextButton(onClick = { deleteCandidate = id }) {
                                                Text(L.settings.themeFonts.deleteUnusedFont, fontSize = 12.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = { clearRole() },
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(L.settings.themeFonts.clearRole, fontSize = 12.5.sp)
                            }
                            OutlinedButton(
                                onClick = { clearAllFonts() },
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .searchableSetting(
                                        SettingsSection.THEMES,
                                        L.settings.themeFonts.clearAll,
                                        hint = L.settings.themeFonts.clearAllHint,
                                        keywords = "clear reset font typography overrides"
                                    )
                            ) {
                                Text(L.settings.themeFonts.clearAll, fontSize = 12.5.sp)
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text(L.settings.themeFonts.discardTitle, fontWeight = FontWeight.Bold) },
            text = { Text(L.settings.themeFonts.discardBody, fontSize = 12.5.sp) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDiscard = false
                    onDismiss()
                }) { Text(L.settings.themeFonts.discard) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDiscard = false }) {
                    Text(L.settings.themeFonts.keepEditing)
                }
            }
        )
    }

    deleteCandidate?.let { id ->
        AlertDialog(
            onDismissRequest = { deleteCandidate = null },
            title = { Text(L.settings.themeFonts.deleteFontTitle, fontWeight = FontWeight.Bold) },
            text = { Text(L.settings.themeFonts.deleteFontBody(L.settings.themeFonts.localFont(id)), fontSize = 12.5.sp) },
            confirmButton = {
                TextButton(onClick = {
                    deleteCandidate = null
                    val protectedValues = draft.draftFontValues()
                    scope.launch {
                        val deleted = runCatching {
                            ThemeFonts.deleteUnused(context, id, protectedValues)
                        }.getOrDefault(false)
                        localFontsVersion++
                        Toast.makeText(
                            context,
                            if (deleted) L.settings.themeFonts.fontDeleted else L.settings.themeFonts.fontDeleteFailed,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }) { Text(L.common.delete) }
            },
            dismissButton = {
                TextButton(onClick = { deleteCandidate = null }) {
                    Text(L.common.cancel)
                }
            }
        )
    }
}

private fun weightLabel(weight: Int): String {
    val w = weight.coerceIn(FontTuning.WEIGHT_MIN, FontTuning.WEIGHT_MAX)
    val name = when (w) {
        100 -> L.settings.themeFonts.weightThin
        200 -> L.settings.themeFonts.weightExtraLight
        300 -> L.settings.themeFonts.weightLight
        400 -> L.settings.themeFonts.weightRegular
        500 -> L.settings.themeFonts.weightMedium
        600 -> L.settings.themeFonts.weightSemiBold
        700 -> L.settings.themeFonts.weightBold
        800 -> L.settings.themeFonts.weightExtraBold
        900 -> L.settings.themeFonts.weightBlack
        else -> return w.toString()
    }
    return L.settings.themeFonts.weightNamed(w, name)
}

private fun importErrorMessage(reason: ThemeFontImport.Reason): String = when (reason) {
    ThemeFontImport.Reason.TOO_LARGE -> L.settings.themeFonts.errorTooLarge
    ThemeFontImport.Reason.INVALID_FONT -> L.settings.themeFonts.errorInvalid
    ThemeFontImport.Reason.UNREADABLE -> L.settings.themeFonts.errorUnreadable
    ThemeFontImport.Reason.STORAGE -> L.settings.themeFonts.errorStorage
    ThemeFontImport.Reason.TIMEOUT -> L.settings.themeFonts.errorTimeout
}

private fun round2(value: Float): String {
    val rounded = (value * 100).roundToInt() / 100f
    return (if (rounded == 0f) 0f else rounded).toString()
}
