package ai.antigem.ui.settings

import ai.antigem.data.debug.DeveloperOptions
import ai.antigem.i18n.L
import ai.antigem.i18n.LanguageManager
import ai.antigem.theme.AppColors
import ai.antigem.theme.ClaudeTerracotta
import ai.antigem.theme.QuotaGreen
import ai.antigem.ui.components.bouncyVerticalScroll
import ai.antigem.ui.components.mergedIntoRow
import ai.antigem.ui.components.toggleRowSemantics
import ai.antigem.ui.settings.search.SearchableSetting
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.automirrored.outlined.Subject
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings → Developer options (unlocked in About: the version, 7 taps). The master switch on top; beta updates that
 * stay on; Diagnostics & Performance, the app log and runtime info (pages of their own); a few testing tools.
 * [onTurnedOff]: the master switch went off (the page is gone); [onCloseSettings] closes Settings (replaying the setup).
 */
@Composable
internal fun DeveloperOptionsScreen(
    cardBg: Color,
    cardBorder: BorderStroke,
    hudOn: Boolean,
    onNavigate: (SettingsSection) -> Unit,
    onTurnedOff: () -> Unit,
    onCloseSettings: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirmReplay by remember { mutableStateOf(false) }
    var confirmRestart by remember { mutableStateOf(false) }
    val c = AppColors

    if (confirmReplay) {
        AlertDialog(
            onDismissRequest = { confirmReplay = false },
            title = { Text(L.settings.developer.replaySetup) },
            text = { Text(L.settings.developer.replaySetupConfirm) },
            confirmButton = {
                Button(
                    onClick = {
                        confirmReplay = false
                        scope.launch { replaySetup(context); onCloseSettings() }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ClaudeTerracotta)
                ) { Text(L.settings.developer.replay, fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { confirmReplay = false }) { Text(L.common.cancel) } }
        )
    }
    if (confirmRestart) {
        AlertDialog(
            onDismissRequest = { confirmRestart = false },
            title = { Text(L.settings.developer.restartApp) },
            text = { Text(L.settings.developer.restartConfirm) },
            confirmButton = {
                Button(
                    onClick = { confirmRestart = false; restartApp(context) },
                    colors = ButtonDefaults.buttonColors(containerColor = ClaudeTerracotta)
                ) { Text(L.common.restart, fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { confirmRestart = false }) { Text(L.common.cancel) } }
        )
    }

    Column(
        Modifier.fillMaxSize().bouncyVerticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // the master switch
        DevCard(cardBg, cardBorder) {
            SearchableSetting(
                SettingsSection.DEVELOPER, L.settings.developer.master, hint = L.settings.developer.masterHint,
                keywords = "developer mode debug hide"
            ) {
                DevSwitchRow(L.settings.developer.master, L.settings.developer.masterHint, DeveloperOptions.enabled) { on ->
                    scope.launch {
                        DeveloperOptions.setEnabled(context, on)
                        if (!on) {
                            if (LanguageManager.pseudo) LanguageManager.showPseudo(false)
                            ai.antigem.data.debug.PerfMeter.switchTo(false)
                            onTurnedOff()
                        }
                    }
                }
            }
        }

        // updates
        DevCard(cardBg, cardBorder) {
            DevCardTitle(Icons.Outlined.NewReleases, L.settings.developer.updates)
            SearchableSetting(
                SettingsSection.DEVELOPER, L.settings.developer.alwaysBeta, hint = L.settings.developer.alwaysBetaHint,
                keywords = "beta preview testing stable channel"
            ) {
                DevSwitchRow(L.settings.developer.alwaysBeta, L.settings.developer.alwaysBetaHint, DeveloperOptions.alwaysBetaSaved) { on ->
                    DeveloperOptions.setAlwaysBeta(context, on)
                }
            }
        }

        // debugging pages (rows that open a page: found in search by the page itself)
        SettingsRowGroup(
            listOf(
                SettingsRowItem(Icons.Outlined.Speed, c.success, SettingsSection.DIAGNOSTICS.title,
                    if (hudOn) L.settings.dialog.hudOn else null, if (hudOn) QuotaGreen else null) { onNavigate(SettingsSection.DIAGNOSTICS) },
                SettingsRowItem(Icons.AutoMirrored.Outlined.Subject, c.accentIndigo, SettingsSection.DEV_LOGS.title) { onNavigate(SettingsSection.DEV_LOGS) },
                SettingsRowItem(Icons.Outlined.Memory, c.accentTeal, SettingsSection.DEV_RUNTIME.title) { onNavigate(SettingsSection.DEV_RUNTIME) },
            ),
            cardBg
        )

        // tools
        DevCard(cardBg, cardBorder) {
            DevCardTitle(Icons.Outlined.Build, L.settings.developer.tools)
            SearchableSetting(
                SettingsSection.DEVELOPER, L.settings.developer.perfMeter, hint = L.settings.developer.perfMeterHint,
                keywords = "cpu process manager memory ram performance task overlay"
            ) {
                DevSwitchRow(L.settings.developer.perfMeter, L.settings.developer.perfMeterHint, ai.antigem.data.debug.PerfMeter.enabled) { on ->
                    ai.antigem.data.debug.PerfMeter.switchTo(on)
                }
            }
            SearchableSetting(
                SettingsSection.DEVELOPER, L.settings.developer.pseudo, hint = L.settings.developer.pseudoHint,
                keywords = "translation language untranslated layout i18n"
            ) {
                DevSwitchRow(L.settings.developer.pseudo, L.settings.developer.pseudoHint, LanguageManager.pseudo) { on ->
                    scope.launch {
                        // en.json is read once (off the main thread), then the table is built from it
                        withContext(Dispatchers.Default) { LanguageManager.source() }
                        LanguageManager.showPseudo(on)
                    }
                }
            }
            SearchableSetting(
                SettingsSection.DEVELOPER, L.settings.developer.replaySetup, hint = L.settings.developer.replaySetupHint,
                keywords = "onboarding welcome first launch"
            ) {
                DevActionRow(L.settings.developer.replaySetup, L.settings.developer.replaySetupHint, L.settings.developer.replay) {
                    confirmReplay = true
                }
            }
            SearchableSetting(
                SettingsSection.DEVELOPER, L.settings.developer.resetNotices, hint = L.settings.developer.resetNoticesHint,
                keywords = "tips dialogs once reset"
            ) {
                DevActionRow(L.settings.developer.resetNotices, L.settings.developer.resetNoticesHint, L.settings.developer.showAgain) {
                    scope.launch {
                        val prefs = ai.antigem.data.preferences.AuthPreferences(context.applicationContext)
                        prefs.setHasCompletedSecurityReview(false)
                        prefs.setHasSeenTerminalLauncherOnboarding(false)
                        ai.antigem.ui.onboarding.FirstSetup.showMenuTipAgain()
                        Toast.makeText(context, L.settings.developer.resetNoticesDone, Toast.LENGTH_SHORT).show()
                    }
                }
            }
            SearchableSetting(
                SettingsSection.DEVELOPER, L.settings.developer.restartApp, hint = L.settings.developer.restartHint,
                keywords = "reload relaunch kill"
            ) {
                DevActionRow(L.settings.developer.restartApp, L.settings.developer.restartHint, L.common.restart) {
                    confirmRestart = true
                }
            }
        }
    }
}

/** The setup again, its answers filled in from how the app is now (so finishing it unchanged keeps everything). */
private suspend fun replaySetup(context: Context) {
    val app = context.applicationContext
    val agents = ai.antigem.data.agent.AgentPreferences.enabledSync(app)
    val launcher = ai.antigem.data.preferences.TerminalLauncherManager
    ai.antigem.ui.onboarding.FirstSetup.replay(agents, launcher.isLauncherEnabled(app), launcher.getLauncherStyle(app))
}

/** Closes the app and opens it again (as the network inspector's restart does). */
private fun restartApp(context: Context) {
    val intent = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
    context.startActivity(Intent.makeRestartActivityTask(intent.component))
    Runtime.getRuntime().exit(0)
}

@Composable
internal fun DevCard(cardBg: Color, cardBorder: BorderStroke, content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = cardBg),
        border = cardBorder
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable
internal fun DevCardTitle(icon: ImageVector, title: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(icon, null, tint = ClaudeTerracotta, modifier = Modifier.size(20.dp))
        Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun DevSwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleRowSemantics(checked, onChange),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
            Text(subtitle, fontSize = 11.5.sp, lineHeight = 15.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
        }
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = QuotaGreen),
            modifier = Modifier.mergedIntoRow()
        )
    }
}

/** A tool: title and what it does, the whole row is the button ([action] names it, on the right and for TalkBack). */
@Composable
private fun DevActionRow(title: String, subtitle: String, action: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClickLabel = action, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
            Text(subtitle, fontSize = 11.5.sp, lineHeight = 15.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
        }
        Text(action, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = ClaudeTerracotta)
    }
}
