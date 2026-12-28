package ai.antigem.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.companion.mascot.rememberCompanionPortrait
import ai.antigem.companion.profile.CompanionConfig
import ai.antigem.companion.profile.CompanionMemoryCategory
import ai.antigem.companion.profile.CompanionProfile
import ai.antigem.companion.profile.CompanionProfiles
import ai.antigem.i18n.L
import ai.antigem.ui.settings.search.SearchableSetting
import ai.antigem.ui.settings.search.searchableSetting
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Settings → Themes: entry to the isolated companion profile dialog.
 *
 * The profile store is only touched after the dialog is opened; merely drawing this card reads and creates nothing.
 * [openOnSearchToken] lets a Settings search targeting a nested profile row open the dialog once for that token.
 */
@Composable
fun CompanionProfileSettingsCard(cardBg: Color, openOnSearchToken: Long? = null) {
    var open by remember { mutableStateOf(false) }
    var lastHandledSearchToken by remember { mutableStateOf<Long?>(null) }

    LaunchedEffect(openOnSearchToken) {
        val token = openOnSearchToken ?: return@LaunchedEffect
        if (token != lastHandledSearchToken) {
            lastHandledSearchToken = token
            open = true
        }
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = cardBg,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        SearchableSetting(
            SettingsSection.THEMES,
            L.settings.companionProfile.title,
            hint = L.settings.companionProfile.hint,
            keywords = "companion gemini chan profile persona memory"
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        L.settings.companionProfile.title,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        L.settings.companionProfile.hint,
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                    )
                }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(
                    onClick = { open = true },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.searchableSetting(
                        SettingsSection.THEMES,
                        L.settings.companionProfile.open,
                        hint = L.settings.companionProfile.openHint,
                        keywords = "companion profile open dialog"
                    )
                ) {
                    Text(L.settings.companionProfile.open, fontSize = 12.5.sp)
                }
            }
        }
    }

    if (open) {
        CompanionProfileDialog(onDismiss = { open = false })
    }
}

/**
 * Isolated profile editor. Reads only the profile (persona + config) on open, never memory body files; memory
 * categories are toggled in the draft and saved with [ai.antigem.companion.profile.CompanionStore.saveProfileSettings]
 * from the originally loaded snapshot on Save. A missing profile is created only by an explicit Save, and a conflict
 * or stale snapshot is reported without overwriting.
 */
@Composable
private fun CompanionProfileDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val store = remember(context) { CompanionProfiles.store(context) }
    val scope = rememberCoroutineScope()
    val portrait = rememberCompanionPortrait()

    var loading by remember { mutableStateOf(true) }
    var loaded by remember { mutableStateOf<CompanionProfile?>(null) }
    var persona by remember { mutableStateOf("") }
    var harness by remember { mutableStateOf("") }
    var model by remember { mutableStateOf("") }
    var effort by remember { mutableStateOf("") }
    var disabled by remember { mutableStateOf<Set<CompanionMemoryCategory>>(emptySet()) }
    var loadError by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf(false) }
    var saveConflict by remember { mutableStateOf(false) }
    var savedNotice by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }

    LaunchedEffect(store) {
        loading = true
        loadError = false
        try {
            val profile = store.readProfile(CompanionProfiles.DEFAULT_ID)
            loaded = profile
            persona = profile?.persona.orEmpty()
            harness = profile?.config?.harness.orEmpty()
            model = profile?.config?.model.orEmpty()
            effort = profile?.config?.effort.orEmpty()
            disabled = profile?.config?.disabledMemoryCategories ?: emptySet()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            loadError = true
        } finally {
            loading = false
        }
    }

    fun toggle(category: CompanionMemoryCategory, enabled: Boolean) {
        disabled = if (enabled) disabled - category else disabled + category
        savedNotice = false
        saveError = false
    }

    // True while the draft differs from the last loaded/saved baseline (or the profile does not exist yet).
    val baseline = loaded
    val hasUnsavedChanges = baseline == null ||
        persona != baseline.persona ||
        harness != baseline.config.harness ||
        model != baseline.config.model ||
        effort != baseline.config.effort ||
        disabled != baseline.config.disabledMemoryCategories

    fun save() {
        if (saving || loading || loadError || saveConflict) return
        saving = true
        saveError = false
        savedNotice = false
        scope.launch {
            try {
                // W4's conditional save: the exact originally loaded snapshot is expected (null = create only).
                // It returns false for a stale edit or an existing conflict and never overwrites in that case.
                val expected = loaded
                val desired = CompanionProfile(
                    id = CompanionProfiles.DEFAULT_ID,
                    persona = persona,
                    config = (expected?.config ?: CompanionConfig()).copy(
                        harness = harness,
                        model = model,
                        effort = effort,
                        disabledMemoryCategories = disabled
                    )
                )
                if (store.saveProfileSettings(expected, desired)) {
                    // Keep the dialog open: the saved profile is the new baseline and the memory editor
                    // becomes available at once (it reads nothing until the user asks it to).
                    loaded = desired
                    saveConflict = false
                    saveError = false
                    savedNotice = true
                } else {
                    // Conflict/failure never changes the baseline.
                    saveConflict = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Failure never changes the baseline.
                saveError = true
            } finally {
                saving = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (portrait != null) {
                    Image(
                        bitmap = portrait,
                        contentDescription = L.settings.mascot.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(56.dp)
                            .clip(CircleShape)
                            .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f), CircleShape)
                    )
                }
                Text(L.settings.companionProfile.title, fontWeight = FontWeight.Bold)
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                when {
                    loading -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(L.settings.companionProfile.loading, fontSize = 12.5.sp)
                    }
                    loadError -> Text(
                        L.settings.companionProfile.loadError,
                        fontSize = 12.5.sp,
                        color = MaterialTheme.colorScheme.error
                    )
                    else -> {
                        if (loaded == null) {
                            Text(
                                L.settings.companionProfile.notCreatedYet,
                                fontSize = 11.5.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                            )
                        }
                        if (savedNotice) {
                            Text(
                                L.settings.companionProfile.profileSaved,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        SearchableSetting(
                            SettingsSection.THEMES,
                            L.settings.companionProfile.persona,
                            hint = L.settings.companionProfile.personaHint,
                            keywords = "companion persona prompt profile"
                        ) {
                            Column {
                                Text(
                                    L.settings.companionProfile.persona,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    L.settings.companionProfile.personaHint,
                                    fontSize = 11.5.sp,
                                    lineHeight = 16.sp,
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                                )
                                Spacer(Modifier.height(6.dp))
                                OutlinedTextField(
                                    value = persona,
                                    onValueChange = {
                                        persona = it
                                        savedNotice = false
                                        saveError = false
                                    },
                                    placeholder = { Text(L.settings.companionProfile.personaPlaceholder, fontSize = 12.5.sp) },
                                    enabled = !saving,
                                    minLines = 4,
                                    maxLines = 8,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f))

                        CompanionBrainPicker(
                            harness = harness,
                            model = model,
                            onHarnessChange = {
                                harness = it
                                effort = ""
                                savedNotice = false
                                saveError = false
                            },
                            onModelChange = {
                                model = it
                                effort = ""
                                savedNotice = false
                                saveError = false
                            },
                            effort = effort,
                            onEffortChange = {
                                effort = it
                                savedNotice = false
                                saveError = false
                            }
                        )

                        HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f))

                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                L.settings.companionProfile.memoryTitle,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                L.settings.companionProfile.memoryHint,
                                fontSize = 11.5.sp,
                                lineHeight = 16.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                            )
                        }

                        SearchableSetting(
                            SettingsSection.THEMES,
                            L.settings.companionProfile.memoryPreferences,
                            hint = L.settings.companionProfile.memoryHint,
                            keywords = "companion memory preferences"
                        ) {
                            MemoryCategoryRow(
                                title = L.settings.companionProfile.memoryPreferences,
                                enabled = CompanionMemoryCategory.PREFERENCES !in disabled,
                                saving = saving
                            ) { toggle(CompanionMemoryCategory.PREFERENCES, it) }
                        }
                        SearchableSetting(
                            SettingsSection.THEMES,
                            L.settings.companionProfile.memoryRelationships,
                            hint = L.settings.companionProfile.memoryHint,
                            keywords = "companion memory relationships"
                        ) {
                            MemoryCategoryRow(
                                title = L.settings.companionProfile.memoryRelationships,
                                enabled = CompanionMemoryCategory.RELATIONSHIPS !in disabled,
                                saving = saving
                            ) { toggle(CompanionMemoryCategory.RELATIONSHIPS, it) }
                        }
                        SearchableSetting(
                            SettingsSection.THEMES,
                            L.settings.companionProfile.memoryOngoing,
                            hint = L.settings.companionProfile.memoryHint,
                            keywords = "companion memory ongoing"
                        ) {
                            MemoryCategoryRow(
                                title = L.settings.companionProfile.memoryOngoing,
                                enabled = CompanionMemoryCategory.ONGOING !in disabled,
                                saving = saving
                            ) { toggle(CompanionMemoryCategory.ONGOING, it) }
                        }
                        SearchableSetting(
                            SettingsSection.THEMES,
                            L.settings.companionProfile.memoryEpisodes,
                            hint = L.settings.companionProfile.memoryHint,
                            keywords = "companion memory episodes"
                        ) {
                            MemoryCategoryRow(
                                title = L.settings.companionProfile.memoryEpisodes,
                                enabled = CompanionMemoryCategory.EPISODES !in disabled,
                                saving = saving
                            ) { toggle(CompanionMemoryCategory.EPISODES, it) }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f))

                        if (loaded == null) {
                            Text(
                                L.settings.companionProfile.memoryNeedsProfile,
                                fontSize = 11.5.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
                            )
                        } else {
                            CompanionMemoryEditor(
                                store = store,
                                disabledCategories = disabled
                            )
                        }

                        if (saveConflict) {
                            Text(
                                L.settings.companionProfile.saveConflict,
                                fontSize = 12.5.sp,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        if (saveError) {
                            Text(
                                L.settings.companionProfile.saveError,
                                fontSize = 12.5.sp,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (!loading && !loadError) {
                Button(
                    onClick = { save() },
                    enabled = !saving && !saveConflict && hasUnsavedChanges,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.searchableSetting(
                        SettingsSection.THEMES,
                        L.settings.companionProfile.save,
                        hint = L.settings.companionProfile.saveHint,
                        keywords = "companion profile save create"
                    )
                ) {
                    Text(if (saving) L.settings.companionProfile.saving else L.settings.companionProfile.save, fontSize = 13.sp)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !saving) {
                Text(
                    if (hasUnsavedChanges) L.settings.companionProfile.closeWithoutSaving else L.settings.companionProfile.close,
                    fontSize = 13.sp
                )
            }
        }
    )
}

@Composable
private fun MemoryCategoryRow(
    title: String,
    enabled: Boolean,
    saving: Boolean,
    onToggle: (Boolean) -> Unit
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface)
            Text(
                if (enabled) L.settings.companionProfile.included else L.settings.companionProfile.excluded,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
            )
        }
        Switch(
            checked = enabled,
            onCheckedChange = onToggle,
            enabled = !saving,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = MaterialTheme.colorScheme.primary
            )
        )
    }
}
