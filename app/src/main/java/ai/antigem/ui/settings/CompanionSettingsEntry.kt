package ai.antigem.ui.settings

import ai.antigem.companion.chat.LocalOpenCompanion
import ai.antigem.i18n.L
import ai.antigem.ui.settings.search.SettingsSearchNav
import ai.antigem.ui.settings.search.searchableSetting
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.ui.drawer.FocusDialog as Dialog
import androidx.compose.ui.window.DialogProperties

/** Every Settings → Themes search title owned by the Gemini Chan settings and companion profile cards. */
internal fun companionSettingsSearchTitles(): Set<String> = setOf(
    L.settings.mascot.title,
    L.settings.mascot.openCompanion,
    L.settings.mascot.enable,
    L.settings.mascot.size,
    L.settings.mascot.opacity,
    L.settings.mascot.quiet,
    L.settings.companionProfile.title,
    L.settings.companionProfile.open,
    L.settings.companionProfile.persona,
    L.settings.companionProfile.memoryPreferences,
    L.settings.companionProfile.memoryRelationships,
    L.settings.companionProfile.memoryOngoing,
    L.settings.companionProfile.memoryEpisodes,
    L.settings.companionProfile.save,
    L.settings.companionProfile.brainHarness,
    L.settings.companionProfile.brainModel
)

/** Every Settings search title that lives inside the nested companion profile editor. */
internal fun companionProfileEditorSearchTitles(): Set<String> = setOf(
    L.settings.companionProfile.persona,
    L.settings.companionProfile.memoryPreferences,
    L.settings.companionProfile.memoryRelationships,
    L.settings.companionProfile.memoryOngoing,
    L.settings.companionProfile.memoryEpisodes,
    L.settings.companionProfile.brainHarness,
    L.settings.companionProfile.brainModel,
    L.settings.companionProfile.save
)

/** Whether a Settings search target belongs to the Gemini Chan settings or companion profile cards. */
internal fun isCompanionSettingsSearchTarget(title: String?): Boolean {
    val value = title?.trim().orEmpty()
    return value.isNotEmpty() && value in companionSettingsSearchTitles()
}

/** Whether a Settings search target lives inside the nested companion profile editor. */
internal fun isCompanionProfileEditorSearchTarget(title: String?): Boolean {
    val value = title?.trim().orEmpty()
    return value.isNotEmpty() && value in companionProfileEditorSearchTitles()
}

/**
 * Whether a search target should open the companion settings dialog now. Relevant targets open once per search token,
 * so closing the dialog never makes the same search result open it again.
 */
internal fun shouldOpenCompanionSettingsForSearch(
    section: SettingsSection?,
    title: String?,
    token: Long?,
    lastHandledToken: Long?
): Boolean = section == SettingsSection.THEMES &&
    token != null &&
    token != lastHandledToken &&
    isCompanionSettingsSearchTarget(title)

/**
 * Settings → Themes: one compact Gemini Chan row that opens its own full-screen settings dialog. The dialog hosts
 * the mascot preferences and companion profile cards, keeps search targets working, and routes
 * [LocalOpenCompanion] only after dismissing this dialog.
 */
@Composable
internal fun CompanionSettingsEntry(cardBg: Color) {
    var open by remember { mutableStateOf(false) }
    var lastHandledSearchToken by remember { mutableStateOf<Long?>(null) }
    var profileEditorSearchToken by remember { mutableStateOf<Long?>(null) }
    val openCompanion = LocalOpenCompanion.current
    val searchTarget = SettingsSearchNav.target

    LaunchedEffect(searchTarget?.token) {
        val target = searchTarget ?: return@LaunchedEffect
        if (shouldOpenCompanionSettingsForSearch(
                section = target.section,
                title = target.title,
                token = target.token,
                lastHandledToken = lastHandledSearchToken
            )
        ) {
            lastHandledSearchToken = target.token
            open = true
            profileEditorSearchToken = target.token.takeIf { isCompanionProfileEditorSearchTarget(target.title) }
        }
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = cardBg,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
        modifier = Modifier
            .searchableSetting(
                SettingsSection.THEMES,
                L.settings.mascot.title,
                hint = L.settings.companionSettings.hint,
                keywords = "gemini chan mascot companion profile brain memory"
            )
            .fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    role = Role.Button,
                    onClickLabel = L.settings.companionSettings.open
                ) {
                    profileEditorSearchToken = null
                    open = true
                }
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    L.settings.mascot.title,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    L.settings.companionSettings.hint,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
            )
        }
    }

    if (open) {
        // Preserve LocalOpenCompanion's nullable opener, and close this dialog before opening the companion.
        val routedOpenCompanion: (() -> Unit)? = openCompanion?.let { opener ->
            {
                open = false
                profileEditorSearchToken = null
                opener()
            }
        }
        CompositionLocalProvider(LocalOpenCompanion provides routedOpenCompanion) {
            CompanionSettingsDialog(
                cardBg = cardBg,
                profileEditorSearchToken = profileEditorSearchToken,
                onDismiss = {
                    open = false
                    profileEditorSearchToken = null
                }
            )
        }
    }
}

@Composable
private fun CompanionSettingsDialog(
    cardBg: Color,
    profileEditorSearchToken: Long?,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = L.common.back
                        )
                    }
                    Text(
                        text = L.settings.mascot.title,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = L.common.close
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    MascotSettingsCard(cardBg = cardBg)
                    CompanionProfileSettingsCard(
                        cardBg = cardBg,
                        openOnSearchToken = profileEditorSearchToken
                    )
                }
            }
        }
    }
}
