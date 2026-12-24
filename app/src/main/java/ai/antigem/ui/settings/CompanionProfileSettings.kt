package ai.antigem.ui.settings

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
 */
@Composable
fun CompanionProfileSettingsCard(cardBg: Color) {
    var open by remember { mutableStateOf(false) }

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
 * categories are toggled in the draft and written with [ai.antigem.companion.profile.CompanionStore.setMemoryCategoryDisabled]
 * on Save. A missing profile is created only by an explicit Save.
 */
@Composable
private fun CompanionProfileDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val store = remember(context) { CompanionProfiles.store(context) }
    val scope = rememberCoroutineScope()

    var loading by remember { mutableStateOf(true) }
    var loaded by remember { mutableStateOf<CompanionProfile?>(null) }
    var persona by remember { mutableStateOf("") }
    var disabled by remember { mutableStateOf<Set<CompanionMemoryCategory>>(emptySet()) }
    var loadError by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }

    LaunchedEffect(store) {
        loading = true
        loadError = false
        try {
            val profile = store.readProfile(CompanionProfiles.DEFAULT_ID)
            loaded = profile
            persona = profile?.persona.orEmpty()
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
    }

    fun save() {
        if (saving || loading || loadError) return
        saving = true
        saveError = false
        scope.launch {
            try {
                val existing = loaded
                if (existing == null) {
                    // Explicit provisioning only on Save; an empty persona and empty model/harness are not fabricated.
                    val created = store.createIfAbsent(
                        CompanionProfile(
                            id = CompanionProfiles.DEFAULT_ID,
                            persona = persona,
                            config = CompanionConfig(
                                harness = "",
                                model = "",
                                pack = "",
                                disabledMemoryCategories = disabled
                            )
                        )
                    )
                    if (!created) {
                        // Another writer created it first: update the existing profile, preserving its config fields.
                        val current = store.readProfile(CompanionProfiles.DEFAULT_ID)
                            ?: throw IllegalStateException("Companion profile is unavailable")
                        if (persona != current.persona) {
                            store.writePersona(CompanionProfiles.DEFAULT_ID, persona)
                        }
                        for (category in CompanionMemoryCategory.entries) {
                            val wantDisabled = category in disabled
                            if (wantDisabled != (category in current.config.disabledMemoryCategories)) {
                                store.setMemoryCategoryDisabled(CompanionProfiles.DEFAULT_ID, category, wantDisabled)
                            }
                        }
                    }
                } else {
                    if (persona != existing.persona) {
                        store.writePersona(CompanionProfiles.DEFAULT_ID, persona)
                    }
                    for (category in CompanionMemoryCategory.entries) {
                        val wantDisabled = category in disabled
                        if (wantDisabled != (category in existing.config.disabledMemoryCategories)) {
                            store.setMemoryCategoryDisabled(CompanionProfiles.DEFAULT_ID, category, wantDisabled)
                        }
                    }
                }
                onDismiss()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                saveError = true
            } finally {
                saving = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(L.settings.companionProfile.title, fontWeight = FontWeight.Bold) },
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
                                    onValueChange = { persona = it },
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
                            Text(
                                L.settings.companionProfile.memoryEditorLater,
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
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
                    enabled = !saving,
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
                Text(L.settings.companionProfile.closeWithoutSaving, fontSize = 13.sp)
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
