package ai.antigem.ui.agents

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.data.local.LocalServerManager
import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.data.remote.BridgeInfo
import ai.antigem.data.remote.RemoteServerManager
import ai.antigem.i18n.L
import ai.antigem.ui.settings.SettingsSection
import ai.antigem.ui.settings.search.searchableSetting
import ai.antigem.domain.model.AgentKind
import ai.antigem.ui.components.label
import ai.antigem.theme.LocalWindowColors

/** Asks to update the IDE bridge when its version is not the app's. Shown once per version pair unless "Later". */
@Composable
fun BridgeVersionDialog() {
    val context = LocalContext.current
    val bridge by BridgeInfo.version.collectAsState()
    val snoozed by BridgeInfo.snoozedFor.collectAsState()
    val b = bridge ?: return
    // Connect to PC: the bridge is AntiGem's in VS Code, versioned with the extension, not this app
    if (AuthPreferences.pcOverride != null) return
    val cmp = BridgeInfo.compareBridgeToApp(b)
    // "Later" hides it until the app is opened again: an outdated bridge must not be forgotten
    if (cmp == 0 || snoozed == b) return

    val remote = AuthPreferences.currentRemoteMode
    val where = if (remote) L.agents.bridgeUi.onYourServer else L.agents.bridgeUi.onThisPhone
    val text = when {
        cmp > 0 -> "The IDE bridge $where is version $b, newer than this app (${BridgeInfo.appVersion}). Update the app so they match."
        remote -> L.agents.bridgeUi.theIdeBridgeWhereIsVersion(where, b, BridgeInfo.appVersion, RemoteServerManager.bridgeBinaryPath(context))
        else -> L.agents.bridgeUi.theIdeBridgeWhereIsVersion2(where, b, BridgeInfo.appVersion)
    }
    AlertDialog(
        // only its buttons (or Back) close it: a tap outside does not
        onDismissRequest = { BridgeInfo.snooze(b) },
        properties = androidx.compose.ui.window.DialogProperties(dismissOnClickOutside = false),
        title = { Text(L.agents.bridgeUi.updateTheIdeBridge, fontWeight = FontWeight.Bold, fontSize = 17.sp, modifier = Modifier.semantics { heading() }) },
        text = { Text(text, fontSize = 13.sp, lineHeight = 18.sp) },
        confirmButton = {
            if (cmp < 0) {
                Button(onClick = {
                    BridgeInfo.snooze(b)
                    BridgeInfo.reset()
                    LocalServerManager.restartServer(context)
                }) { Text(L.common.restartServer) }
            }
        },
        dismissButton = { TextButton(onClick = { BridgeInfo.snooze(b) }) { Text(L.common.later) } }
    )
}

/**
 * Asks to update agy when the installed one is older than [BridgeInfo.AGY_MIN_VERSION]: shown in an Antigravity chat a
 * few seconds after the hub answers, once the first setup and the start-up notices are done ([StartupGate]). Update starts the update (as Check for updates does) and opens Account & CLI ([onOpenUpdate]), which shows it running; "No" is
 * remembered for this minimum version; Back hides it until the app is opened again (a tap outside does nothing). Costs nothing until
 * then: the version is asked once, only when not known yet.
 */
@Composable
fun AgyUpdateDialog(hubOnline: Boolean, onOpenUpdate: () -> Unit) {
    val context = LocalContext.current
    val cli by BridgeInfo.agyCli.collectAsState()
    val snoozed by BridgeInfo.agyUpdateSnoozed.collectAsState()
    var due by remember { mutableStateOf(false) }
    LaunchedEffect(hubOnline) {
        // Connect to PC: agy there is the PC's, updated outside the app
        if (!hubOnline || due || BridgeInfo.agyUpdateSnoozed.value || AuthPreferences.pcOverride != null) return@LaunchedEffect
        if (kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { BridgeInfo.isAgyUpdateDeclined(context) }) return@LaunchedEffect
        kotlinx.coroutines.delay(5_000)
        if (BridgeInfo.agyCli.value == null) BridgeInfo.refreshAgyCli()
        due = true
    }
    // never during the first setup or over a start-up notice: it waits until the app is quiet
    val quiet by ai.antigem.ui.onboarding.StartupGate.quiet.collectAsState()
    // nor together with the one-time menu tip right after the setup
    val menuTip by ai.antigem.ui.onboarding.FirstSetup.menuTip.collectAsState()
    val c = cli
    if (!due || !quiet || menuTip || snoozed || !BridgeInfo.isAgyOutdated(c) || c == null) return

    val where = if (AuthPreferences.currentRemoteMode) L.agents.bridgeUi.onYourServer else L.agents.bridgeUi.onThisPhone
    AlertDialog(
        // only its buttons (or Back) close it: a tap outside does not
        onDismissRequest = { BridgeInfo.snoozeAgyUpdate() },
        properties = androidx.compose.ui.window.DialogProperties(dismissOnClickOutside = false),
        title = { Text(L.agents.bridgeUi.updateAntigravityCli, fontWeight = FontWeight.Bold, fontSize = 17.sp, modifier = Modifier.semantics { heading() }) },
        text = {
            Text(
                L.agents.bridgeUi.agyVersionIsInstalledWhere(c.version, where, BridgeInfo.AGY_MIN_VERSION),
                fontSize = 13.sp,
                lineHeight = 18.sp
            )
        },
        confirmButton = {
            Button(onClick = {
                BridgeInfo.snoozeAgyUpdate()
                // the update starts right away (Account & CLI's Check for updates); that page then shows it running
                if (BridgeInfo.job.value?.running != true) BridgeInfo.updateAgy(context)
                onOpenUpdate()
            }) { Text(L.common.update) }
        },
        dismissButton = { TextButton(onClick = { BridgeInfo.declineAgyUpdate(context) }) { Text(L.agents.bridgeUi.noDontAskAgain) } }
    )
}

/** One line for the Servers screen: the connected bridge's version and whether it matches the app. */
@Composable
fun BridgeVersionLine(modifier: Modifier = Modifier) {
    val windowColors = LocalWindowColors.current
    val bridge by BridgeInfo.version.collectAsState()
    val b = bridge
    val (text, color) = when {
        b == null -> L.agents.bridgeUi.bridgeVersionNotConnected to MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
        BridgeInfo.compareBridgeToApp(b) == 0 -> L.agents.bridgeUi.bridgeVersionBMatchesTheApp(b) to windowColors.success
        BridgeInfo.compareBridgeToApp(b) < 0 -> L.agents.bridgeUi.bridgeVersionBTheAppIs(b, BridgeInfo.appVersion) to windowColors.warning
        else -> "Bridge version: $b, newer than the app (${BridgeInfo.appVersion}): update the app" to windowColors.warning
    }
    Text(text, fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = color, modifier = modifier)
}

/** Settings > Antigravity > Antigravity CLI: the agy CLI on the bridge's machine (this phone or the server): version and install. */
@Composable
fun AgyCliCard(modifier: Modifier = Modifier) {
    val windowColors = LocalWindowColors.current
    val cli by BridgeInfo.agyCli.collectAsState()
    val error by BridgeInfo.agyError.collectAsState()
    val job by BridgeInfo.job.collectAsState()
    val checking by BridgeInfo.checking.collectAsState()
    val remote = AuthPreferences.currentRemoteMode
    val subtle = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
    val running = job?.running == true
    LaunchedEffect(Unit) {
        if (BridgeInfo.agyCli.value == null) BridgeInfo.refreshAgyCli()
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f),
        modifier = modifier.searchableSetting(SettingsSection.AGY_CLI, L.agents.bridgeUi.antigravityCliAgy, keywords = "install update version").fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(L.agents.bridgeUi.antigravityCliAgy, fontWeight = FontWeight.Bold, fontSize = 14.sp, modifier = Modifier.weight(1f).semantics { heading() })
                if (checking && !running) CircularProgressIndicator(Modifier.size(18.dp).semantics { contentDescription = L.common.checking }, strokeWidth = 2.dp)
                else IconButton(onClick = { BridgeInfo.refreshAgyCli() }, enabled = !running) { Icon(Icons.Outlined.Refresh, L.common.refresh) }
            }
            when {
                error != null -> Text(error!!, fontSize = 12.sp, color = Color.Red, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                cli == null -> Text(L.common.checking, fontSize = 12.5.sp, color = subtle)
                cli!!.installed -> {
                    Text(cli!!.version.ifBlank { L.agents.bridgeUi.installedVersionUnknown }, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text(L.agents.bridgeUi.verifiedExecutable, fontSize = 11.sp, color = subtle)
                    Text(cli!!.path, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = subtle)
                }
                else -> {
                    Text(
                        "No verified AGY installation on ${if (remote) "the server" else "this device"}.",
                        fontSize = 12.5.sp, color = windowColors.warning
                    )
                    if (cli!!.path.isNotBlank()) Text(cli!!.path, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = subtle)
                }
            }
            if (cli?.installed == false && error == null) {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = { BridgeInfo.installAgy() }, enabled = !running) {
                        Text(if (running && job?.kind == "install") L.common.installing else L.agents.bridgeUi.installAgy)
                    }
                    if (running) {
                        Spacer(Modifier.width(10.dp))
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    }
                }
            }
            if (cli?.installed == true) {
                val context = LocalContext.current
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = { BridgeInfo.updateAgy(context) }, enabled = !running) {
                        Text(if (running && job?.kind == "update") L.common.updating else L.common.checkForUpdates)
                    }
                    if (running) {
                        Spacer(Modifier.width(10.dp))
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    }
                }
            }
            job?.let { j ->
                Spacer(Modifier.height(8.dp))
                val status = when {
                    j.running -> if (j.kind == "update") L.common.updating else L.common.installing
                    j.exitCode != 0 -> L.agents.bridgeUi.finishedExitExitcode(j.exitCode)
                    j.message == "up_to_date" -> L.agents.bridgeUi.upToDate
                    j.message == "updated" -> L.agents.bridgeUi.updated
                    else -> L.agents.bridgeUi.finishedExitExitcode(j.exitCode)
                }
                Text(
                    status,
                    fontSize = 12.sp,
                    color = if (!j.running && j.exitCode != 0) Color.Red else subtle,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "The bridge verifies Google's release and installs it separately. Existing executables stay untouched.",
                fontSize = 11.sp, color = subtle
            )
        }
    }
}

/**
 * Settings > Antigravity > Account & CLI: the Google account Antigravity uses, under the CLI card (like Claude Code's
 * Account & CLI). [entry] is Antigravity's status (sign-in, signing in, errors) with its action; null: not known yet.
 */
@Composable
fun AgyAccountCard(
    entry: AgentStatusEntry?,
    auth: ai.antigem.data.remote.AgyHubClient.AgyAuthInfo,
    onSignOut: () -> Unit,
    onCancelSignIn: () -> Unit,
    usage: ai.antigem.domain.model.QuotaSummaryResponse?,
    onRefreshUsage: () -> Unit,
    authBusy: Boolean,
    onSignIn: () -> Unit,
    modifier: Modifier = Modifier
) {
    val cli by BridgeInfo.agyCli.collectAsState()
    val subtle = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f),
        modifier = modifier.searchableSetting(SettingsSection.AGY_CLI, L.common.account, keywords = "google sign in out login antigravity quota usage").fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(L.common.account, fontWeight = FontWeight.Bold, fontSize = 14.sp, modifier = Modifier.semantics { heading() })
            Spacer(Modifier.height(6.dp))
            when {
                entry == null -> Text(L.common.checking, fontSize = 12.5.sp, color = subtle)
                cli?.installed == false -> Text(L.agents.bridgeUi.installAgyAboveThenSignIn, fontSize = 12.5.sp, color = subtle)
                authBusy && auth.isLoggedIn -> Text(L.common.checking, fontSize = 12.5.sp, color = subtle)
                auth.isLoggedIn -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(auth.displayName.ifBlank { auth.email.ifBlank { L.common.signedIn } }, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
                        listOf(auth.email.takeIf { it != auth.displayName }.orEmpty(), auth.userTier.ifBlank { auth.planName })
                            .filter { it.isNotBlank() }.joinToString(" · ").takeIf { it.isNotBlank() }
                            ?.let { Text(it, fontSize = 12.sp, color = subtle) }
                    }
                    Spacer(Modifier.width(8.dp))
                    IconButton(
                        onClick = onRefreshUsage,
                        modifier = Modifier.searchableSetting(SettingsSection.AGY_CLI, L.common.refresh, keywords = "quota usage")
                    ) { Icon(Icons.Outlined.Refresh, L.common.refresh) }
                    // asks first: this button takes the place of Check the moment the sign-in lands, so a repeated tap hit it
                    var confirmSignOut by remember { mutableStateOf(false) }
                    OutlinedButton(onClick = { confirmSignOut = true }) { Text(L.common.signOut, color = MaterialTheme.colorScheme.error) }
                    if (confirmSignOut) ConfirmSignOutDialog(AgentKind.AGY.label(), auth.email, onConfirm = onSignOut, onDismiss = { confirmSignOut = false })
                }
                !authBusy && auth.status == ai.antigem.data.remote.AgyHubClient.AgyAuthStatus.UNAUTHENTICATED -> {
                    Text(L.agents.bridgeUi.signInWithGoogleToChat, fontSize = 12.5.sp, color = subtle)
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = onSignIn) { Text(L.agents.bridgeUi.signInWithGoogle) }
                }
                // signing in: Check (the browser sign-in finished) or Cancel
                entry.pending && entry.action != null -> {
                    entry.detail?.let { Text(it, fontSize = 12.5.sp, color = subtle, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        // tapped: shows "Checking…" until the sign-in state changes (agy needs a few seconds after the browser)
                        var checking by remember(entry.label) { mutableStateOf(false) }
                        Button(enabled = !checking, onClick = { checking = true; entry.action.onClick() }) {
                            Text(if (checking) L.common.checking else entry.action.label)
                        }
                        Spacer(Modifier.width(8.dp))
                        TextButton(onClick = onCancelSignIn) { Text(L.common.cancel) }
                    }
                }
                else -> {
                    Text(entry.label, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = entry.color, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    entry.detail?.let { Text(it, fontSize = 12.sp, color = subtle, maxLines = 4) }
                    Text(L.agents.bridgeUi.signInIsAvailableOnceAntigravity, fontSize = 11.5.sp, color = subtle, modifier = Modifier.padding(top = 4.dp))
                }
            }
            if (auth.isLoggedIn) {
                usage?.groups?.forEach { group ->
                    Text(group.groupName, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    listOfNotNull(group.fiveHour, group.weekly).forEach { window ->
                        val remaining = L.codex.chatUi.percentRemaining((window.remainingFraction * 100).toInt())
                        Text("${window.displayName} · $remaining", fontSize = 12.sp, color = subtle)
                    }
                }
            }
        }
    }
}
