package ai.antigem.ui.agents

import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.data.agent.AgentPreferences
import ai.antigem.data.agent.dsh.DshPreferences
import ai.antigem.data.agent.claude.ClaudeBridgeClient
import ai.antigem.data.agent.claude.ClaudeCliStatus
import ai.antigem.data.agent.claude.ClaudeStatus
import ai.antigem.data.agent.opencode.OpenCodeState
import ai.antigem.data.agent.codex.CodexState
import ai.antigem.data.agent.fx.FxPreferences
import ai.antigem.data.agent.fx.FxState
import ai.antigem.data.agents.HarnessUpdateManager
import ai.antigem.data.agent.dsh.CloudCooldownTracker
import ai.antigem.data.box.BoxRegistry
import ai.antigem.data.local.LocalServerManager
import ai.antigem.data.local.LocalServerStatus
import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.data.remote.AgyBridgeService
import ai.antigem.data.remote.AgyHubClient
import ai.antigem.data.remote.BridgeInfo
import ai.antigem.data.remote.SystemConnectionState
import ai.antigem.data.remote.SystemStatus
import ai.antigem.ui.cloud.CloudDesktopActivity
import ai.antigem.ui.cloud.CloudDesktopPrefs
import ai.antigem.ui.cloud.CloudDesktopServer
import ai.antigem.ui.cloud.MachineStatus
import ai.antigem.domain.model.AgentKind
import ai.antigem.ui.chat.ChatViewModel
import androidx.lifecycle.viewModelScope
import ai.antigem.ui.components.a11yMinTouchTarget
import ai.antigem.ui.components.accent
import ai.antigem.ui.components.label
import ai.antigem.ui.components.rememberTalkBackOn
import ai.antigem.i18n.L
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.cos
import kotlin.math.sin

/** One agent's health: drives the split status dot, its popup, the accounts dialog and the new-chat picker. */
data class AgentStatusEntry(
    val agent: AgentKind,
    val label: String,
    val color: Color,
    val detail: String? = null,
    val action: AgentStatusAction? = null,
    /** Transitional (starting, checking, signing in): the dot pulses. */
    val pending: Boolean = false,
    val isReady: Boolean = false,
    val isSignedOut: Boolean = false,
    /** Its process is up: Restart and Stop apply. */
    val running: Boolean = false,
    /** The user pressed Stop: only Start applies, and it stays stopped until then. */
    val stoppedByUser: Boolean = false,
    val onStart: (() -> Unit)? = null,
    val onRestart: (() -> Unit)? = null,
    val onStop: (() -> Unit)? = null
)

class AgentStatusAction(val label: String, val onClick: () -> Unit)

fun agyStatusEntry(
    state: SystemConnectionState,
    authInfo: AgyHubClient.AgyAuthInfo,
    isAuthBusy: Boolean,
    inStartupGrace: Boolean,
    serverRestarting: Boolean,
    onSignIn: () -> Unit,
    onCheckAuth: () -> Unit,
    onRetry: () -> Unit,
    onRestartServer: () -> Unit,
    /** The hub could not start because agy is not installed (see [agyNotInstalled]). */
    notInstalled: Boolean = false,
    onInstall: () -> Unit = {},
    /** The user stopped the server: it stays stopped until Start. */
    stoppedByUser: Boolean = false,
    onStop: (() -> Unit)? = null
): AgentStatusEntry {
    val status = state.status
    val latched = stoppedByUser && status != SystemStatus.READY && !serverRestarting
    fun entry(label: String, color: Color = status.dotColor, detail: String? = null, action: AgentStatusAction? = null, pending: Boolean = false) =
        AgentStatusEntry(
            AgentKind.AGY, label, color, detail, action, pending,
            isReady = status == SystemStatus.READY && !isAuthBusy,
            running = status == SystemStatus.READY && !isAuthBusy,
            stoppedByUser = latched,
            onStart = onRestartServer,
            onRestart = onRestartServer,
            onStop = onStop
        )
    return when {
        serverRestarting -> entry(L.common.restarting, SystemStatus.STARTING.dotColor, L.agents.agentStatusUi.theLocalServerIsRestarting, pending = true)
        // stopped by the user: it stays stopped until Start
        latched -> entry(L.common.stopped, SystemStatus.OFFLINE.dotColor, L.agents.agentStatusUi.stoppedByYouTapStart)
        // like Claude Code, OpenCode and Codex: an Install button, not the hub's "agy is not installed at <path>…"
        notInstalled -> entry(L.common.notInstalled, detail = L.agents.agentStatusUi.antigravityAgyIsNotInstalledYet, action = AgentStatusAction(L.common.install, onInstall))
        isAuthBusy -> entry(L.agents.agentStatusUi.signingIn, SystemStatus.ACQUIRING_CSRF.dotColor, L.agents.agentStatusUi.finishSigningInWithGoogleIn, AgentStatusAction(L.common.check, onCheckAuth), pending = true)
        status == SystemStatus.OFFLINE && inStartupGrace -> entry(L.common.starting, SystemStatus.STARTING.dotColor, L.agents.agentStatusUi.startingTheLocalServer, pending = true)
        status == SystemStatus.OFFLINE && state is SystemConnectionState.Connected -> entry(
            L.agents.agentStatusUi.offline,
            detail = L.agents.agentStatusUi.theAntigravityHubIsStopped,
            action = AgentStatusAction(L.common.restart, onRestartServer)
        )
        status == SystemStatus.OFFLINE -> entry(
            L.agents.agentStatusUi.offline,
            detail = L.agents.agentStatusUi.theLocalServerIsNotRunning,
            action = AgentStatusAction(L.common.start, onRestartServer)
        )
        status == SystemStatus.STARTING -> entry(L.common.starting, detail = L.agents.agentStatusUi.theAntigravityHubIsStarting, pending = true)
        status == SystemStatus.ACQUIRING_CSRF -> entry(L.common.connecting, detail = L.agents.agentStatusUi.gettingASessionTokenFromThe, pending = true)
        status == SystemStatus.CHECKING_AUTH -> entry(L.agents.agentStatusUi.checkingSignIn, pending = true)
        status == SystemStatus.UNAUTHENTICATED -> entry(
            L.agents.agentStatusUi.signInRequired,
            detail = L.agents.agentStatusUi.signInWithGoogleToChat,
            action = AgentStatusAction(L.common.signIn, onSignIn)
        ).copy(isSignedOut = true)
        status == SystemStatus.READY -> entry(
            L.common.ready,
            detail = listOf(authInfo.email, authInfo.userTier.ifBlank { authInfo.planName })
                .filter { it.isNotBlank() }.joinToString(" · ").ifBlank { null }
        )
        else -> entry(
            L.agents.agentStatusUi.error,
            detail = (state as? SystemConnectionState.Connected)?.error ?: (state as? SystemConnectionState.Error)?.message,
            action = if (state is SystemConnectionState.Connected) AgentStatusAction(L.common.restart, onRestartServer) else AgentStatusAction(L.common.retry, onRetry)
        )
    }
}

/**
 * Antigravity cannot run because agy is missing: the hub stopped with the bridge's "agy is not installed at …" error, or
 * the bridge said so when asked about the agy CLI.
 */
fun agyNotInstalled(state: SystemConnectionState, cli: ai.antigem.data.remote.BridgeInfo.AgyCli?): Boolean =
    state.status == SystemStatus.ERROR &&
        ((state as? SystemConnectionState.Connected)?.error?.startsWith("agy is not installed") == true || cli?.installed == false)

/** AGY on the Cloud host (the bridge's `/api/agy`): its own process there, never the phone hub. */
fun remoteAgyStatusEntry(
    state: ai.antigem.data.agent.agy.RemoteAgyState,
    status: ai.antigem.data.agent.agy.AgyRemoteStatus?,
    model: String,
    serverRestarting: Boolean,
    onSetup: () -> Unit,
    onRestartServer: () -> Unit,
    onRetry: () -> Unit,
    onStart: () -> Unit = onRestartServer,
    onRestart: () -> Unit = onRestartServer,
    onStop: (() -> Unit)? = null
): AgentStatusEntry {
    val color = when (state) {
        ai.antigem.data.agent.agy.RemoteAgyState.READY -> SystemStatus.READY.dotColor
        ai.antigem.data.agent.agy.RemoteAgyState.CHECKING -> SystemStatus.STARTING.dotColor
        ai.antigem.data.agent.agy.RemoteAgyState.NOT_INSTALLED,
        ai.antigem.data.agent.agy.RemoteAgyState.OFFLINE -> SystemStatus.OFFLINE.dotColor
        ai.antigem.data.agent.agy.RemoteAgyState.ERROR -> ClaudeStatus.ERROR.dotColor
    }
    if (serverRestarting) {
        return AgentStatusEntry(AgentKind.AGY, L.common.restarting, SystemStatus.STARTING.dotColor, L.agents.agentStatusUi.theLocalServerIsRestarting, pending = true)
    }
    fun entry(
        label: String,
        detail: String? = null,
        action: AgentStatusAction? = null,
        pending: Boolean = false,
        ready: Boolean = false,
        running: Boolean = false
    ) = AgentStatusEntry(
        AgentKind.AGY, label, color, detail, action, pending,
        isReady = ready,
        running = running,
        onStart = onStart,
        onRestart = onRestart,
        onStop = onStop
    )
    return when (state) {
        ai.antigem.data.agent.agy.RemoteAgyState.CHECKING ->
            entry(L.common.starting, L.agents.agentStatusUi.startingWaitingForTheServer, pending = true)
        ai.antigem.data.agent.agy.RemoteAgyState.READY -> entry(
            L.common.ready,
            listOfNotNull(
                status?.version?.takeIf { it.isNotBlank() }?.let { "agy $it" },
                model.takeIf { it.isNotBlank() },
                if (status?.running == true) "running" else null
            ).joinToString(" · ").ifBlank { null },
            ready = true,
            running = status?.running == true
        )
        ai.antigem.data.agent.agy.RemoteAgyState.NOT_INSTALLED ->
            entry(L.common.notInstalled, "AGY is not installed on the Cloud host.", AgentStatusAction(L.common.retry, onRetry))
        ai.antigem.data.agent.agy.RemoteAgyState.OFFLINE ->
            entry(L.agents.agentStatusUi.offline, status?.error ?: L.agents.agentStatusUi.theServerIsNotRunning, AgentStatusAction(L.common.retry, onRetry))
        ai.antigem.data.agent.agy.RemoteAgyState.ERROR ->
            entry(L.agents.agentStatusUi.error, status?.error, AgentStatusAction(L.common.setUp, onSetup))
    }
}

fun claudeStatusEntry(
    state: ClaudeStatus,
    status: ClaudeCliStatus?,
    error: String?,
    serverRestarting: Boolean,
    onSignIn: () -> Unit,
    onSetup: () -> Unit,
    onRestartServer: () -> Unit,
    onRetry: () -> Unit,
    onStart: () -> Unit = onRestartServer,
    onRestart: () -> Unit = onRestartServer,
    onStop: (() -> Unit)? = null
): AgentStatusEntry {
    if (serverRestarting) {
        return AgentStatusEntry(AgentKind.CLAUDE, L.common.restarting, ClaudeStatus.CHECKING.dotColor, L.agents.agentStatusUi.theLocalServerIsRestarting, pending = true)
    }
    // stopped by the user: it stays stopped until Start
    if (status?.stopped_by_user == true) {
        return AgentStatusEntry(
            AgentKind.CLAUDE, L.common.stopped, SystemStatus.OFFLINE.dotColor, L.agents.agentStatusUi.stoppedByYouTapStart,
            stoppedByUser = true, onStart = onStart, onRestart = onRestart, onStop = onStop
        )
    }
    val auth = status?.auth
    fun entry(detail: String? = null, action: AgentStatusAction? = null) = AgentStatusEntry(
        AgentKind.CLAUDE, state.label, state.dotColor, detail, action,
        pending = state == ClaudeStatus.CHECKING || state == ClaudeStatus.SIGNING_IN,
        isReady = state == ClaudeStatus.READY,
        isSignedOut = state == ClaudeStatus.SIGNED_OUT,
        running = status?.installed == true,
        onStart = onStart,
        onRestart = onRestart,
        onStop = onStop
    )
    return when (state) {
        ClaudeStatus.CHECKING -> entry(L.agents.agentStatusUi.lookingForTheClaudeCodeCli)
        ClaudeStatus.BRIDGE_OFFLINE -> entry(error ?: L.agents.agentStatusUi.theLocalServerIsNotRunning, AgentStatusAction(L.common.start, onRestartServer))
        ClaudeStatus.BRIDGE_OUTDATED -> entry(error, AgentStatusAction(L.common.restart, onRestartServer))
        ClaudeStatus.NOT_INSTALLED -> entry(L.agents.agentStatusUi.theClaudeCliIsNotInstalled, AgentStatusAction(L.common.setUp, onSetup))
        ClaudeStatus.SIGNED_OUT -> entry(L.agents.agentStatusUi.signInWithYourClaudeSubscription, AgentStatusAction(L.common.signIn, onSignIn))
        ClaudeStatus.SIGNING_IN -> entry(L.agents.agentStatusUi.finishSigningInInYourBrowser, AgentStatusAction(L.common.open, onSignIn))
        ClaudeStatus.READY -> entry(
            listOfNotNull(auth?.email, auth?.subscriptionType?.let { claudePlanLabel(it) }, status?.version?.substringBefore(" "))
                .joinToString(" · ").ifBlank { null }
        )
        ClaudeStatus.ERROR -> entry(error, AgentStatusAction(L.common.retry, onRetry))
    }
}

fun openCodeStatusEntry(
    state: ai.antigem.data.agent.opencode.OpenCodeState,
    status: ai.antigem.data.agent.opencode.OpenCodeStatus?,
    serverRestarting: Boolean,
    onSetup: () -> Unit,
    onRestartServer: () -> Unit,
    onRetry: () -> Unit,
    onStart: () -> Unit = onRestartServer,
    onRestart: () -> Unit = onRestartServer,
    onStop: (() -> Unit)? = null
): AgentStatusEntry {
    val color = when (state) {
        OpenCodeState.READY -> SystemStatus.READY.dotColor
        OpenCodeState.CHECKING -> SystemStatus.STARTING.dotColor
        OpenCodeState.OFFLINE, OpenCodeState.DISABLED, OpenCodeState.OUTDATED -> SystemStatus.OFFLINE.dotColor
        else -> ClaudeStatus.ERROR.dotColor
    }
    if (serverRestarting) {
        return AgentStatusEntry(AgentKind.OPENCODE, L.common.restarting, SystemStatus.STARTING.dotColor, L.agents.agentStatusUi.theLocalServerIsRestarting, pending = true)
    }
    // stopped by the user: it stays stopped until Start
    if (status?.stopped_by_user == true) {
        return AgentStatusEntry(
            AgentKind.OPENCODE, L.common.stopped, SystemStatus.OFFLINE.dotColor, L.agents.agentStatusUi.stoppedByYouTapStart,
            stoppedByUser = true, onStart = onStart, onRestart = onRestart, onStop = onStop
        )
    }
    fun entry(detail: String? = null, action: AgentStatusAction? = null) = AgentStatusEntry(
        AgentKind.OPENCODE, state.label, color, detail, action,
        pending = state == OpenCodeState.CHECKING,
        isReady = state == OpenCodeState.READY,
        running = status?.running == true && state == OpenCodeState.READY,
        onStart = onStart,
        onRestart = onRestart,
        onStop = onStop
    )
    return when (state) {
        OpenCodeState.CHECKING -> entry(L.agents.agentStatusUi.startingWaitingForTheServer)
        OpenCodeState.READY -> entry(listOfNotNull(status?.version?.let { "OpenCode $it" }, if (status?.running == true) "running" else L.agents.agentStatusUi.startsWithTheFirstMessage).joinToString(" · "))
        OpenCodeState.NOT_INSTALLED -> entry(L.agents.agentStatusUi.opencodeIsNotInstalledYetThe, AgentStatusAction(L.common.install, onSetup))
        OpenCodeState.DISABLED -> entry(L.agents.agentStatusUi.theServerWasStartedWithOpencode, AgentStatusAction(L.common.restart, onRestartServer))
        OpenCodeState.OUTDATED -> entry(L.agents.agentStatusUi.thisServerHasNoOpencodeSupport, AgentStatusAction(L.common.restart, onRestartServer))
        OpenCodeState.OFFLINE -> entry(L.agents.agentStatusUi.theServerIsNotRunning, AgentStatusAction(L.common.start, onRestartServer))
        OpenCodeState.ERROR -> entry(status?.error, AgentStatusAction(L.common.retry, onRetry))
    }
}

fun codexStatusEntry(
    state: ai.antigem.data.agent.codex.CodexState,
    status: ai.antigem.data.agent.codex.CodexStatus?,
    account: ai.antigem.data.agent.codex.CodexAccount?,
    serverRestarting: Boolean,
    onSetup: () -> Unit,
    onSignIn: () -> Unit,
    onRestartServer: () -> Unit,
    onRetry: () -> Unit,
    onStart: () -> Unit = onRestartServer,
    onRestart: () -> Unit = onRestartServer,
    onStop: (() -> Unit)? = null
): AgentStatusEntry {
    val color = when (state) {
        CodexState.READY -> SystemStatus.READY.dotColor
        CodexState.CHECKING -> SystemStatus.STARTING.dotColor
        CodexState.SIGNED_OUT -> ClaudeStatus.SIGNED_OUT.dotColor
        CodexState.OFFLINE, CodexState.DISABLED, CodexState.OUTDATED -> SystemStatus.OFFLINE.dotColor
        else -> ClaudeStatus.ERROR.dotColor
    }
    if (serverRestarting) {
        return AgentStatusEntry(AgentKind.CODEX, L.common.restarting, SystemStatus.STARTING.dotColor, L.agents.agentStatusUi.theLocalServerIsRestarting, pending = true)
    }
    // stopped by the user: it stays stopped until Start
    if (status?.stopped_by_user == true) {
        return AgentStatusEntry(
            AgentKind.CODEX, L.common.stopped, SystemStatus.OFFLINE.dotColor, L.agents.agentStatusUi.stoppedByYouTapStart,
            stoppedByUser = true, onStart = onStart, onRestart = onRestart, onStop = onStop
        )
    }
    fun entry(detail: String? = null, action: AgentStatusAction? = null) = AgentStatusEntry(
        AgentKind.CODEX, state.label, color, detail, action,
        pending = state == CodexState.CHECKING,
        isReady = state == CodexState.READY,
        isSignedOut = state == CodexState.SIGNED_OUT,
        running = status?.running == true && state == CodexState.READY,
        onStart = onStart,
        onRestart = onRestart,
        onStop = onStop
    )
    return when (state) {
        CodexState.CHECKING -> entry(L.agents.agentStatusUi.startingWaitingForTheServer)
        CodexState.READY -> entry(
            listOfNotNull(account?.email, account?.plan?.replaceFirstChar { it.uppercase() }, status?.version?.let { L.agents.agentStatusUi.codexValue(it) })
                .joinToString(" · ").ifBlank { null }
        )
        CodexState.SIGNED_OUT -> entry(L.agents.agentStatusUi.signInWithYourChatgptAccount, AgentStatusAction(L.common.signIn, onSignIn))
        CodexState.NOT_INSTALLED -> entry(
            if (status?.termux_package == true) L.agents.agentStatusUi.codexIsNotInstalledYetPkg
            else L.agents.agentStatusUi.codexIsNotInstalledYetThe,
            AgentStatusAction(L.common.install, onSetup)
        )
        CodexState.DISABLED -> entry(L.agents.agentStatusUi.theServerWasStartedWithCodex, AgentStatusAction(L.common.restart, onRestartServer))
        CodexState.OUTDATED -> entry(L.agents.agentStatusUi.thisServerHasNoCodexSupport, AgentStatusAction(L.common.restart, onRestartServer))
        CodexState.OFFLINE -> entry(L.agents.agentStatusUi.theServerIsNotRunning, AgentStatusAction(L.common.start, onRestartServer))
        CodexState.ERROR -> entry(status?.error, AgentStatusAction(L.common.retry, onRetry))
    }
}

fun dshStatusEntry(
    state: ai.antigem.data.agent.dsh.DshState,
    status: ai.antigem.data.agent.dsh.DshStatus?,
    serverRestarting: Boolean,
    onSetup: () -> Unit,
    onRestartServer: () -> Unit,
    onRetry: () -> Unit,
    onStart: () -> Unit = onRestartServer,
    onRestart: () -> Unit = onRestartServer,
    onStop: (() -> Unit)? = null
): AgentStatusEntry {
    val color = when (state) {
        ai.antigem.data.agent.dsh.DshState.READY -> SystemStatus.READY.dotColor
        ai.antigem.data.agent.dsh.DshState.CHECKING -> SystemStatus.STARTING.dotColor
        ai.antigem.data.agent.dsh.DshState.OFFLINE, ai.antigem.data.agent.dsh.DshState.DISABLED, ai.antigem.data.agent.dsh.DshState.OUTDATED -> SystemStatus.OFFLINE.dotColor
        else -> ClaudeStatus.ERROR.dotColor
    }
    if (serverRestarting) {
        return AgentStatusEntry(AgentKind.DSH, L.common.restarting, SystemStatus.STARTING.dotColor, L.agents.agentStatusUi.theLocalServerIsRestarting, pending = true)
    }
    // stopped by the user: it stays stopped until Start
    if (status?.stopped_by_user == true) {
        return AgentStatusEntry(
            AgentKind.DSH, L.common.stopped, SystemStatus.OFFLINE.dotColor, L.agents.agentStatusUi.stoppedByYouTapStart,
            stoppedByUser = true, onStart = onStart, onRestart = onRestart, onStop = onStop
        )
    }
    fun entry(detail: String? = null, action: AgentStatusAction? = null) = AgentStatusEntry(
        AgentKind.DSH, state.label, color, detail, action,
        pending = state == ai.antigem.data.agent.dsh.DshState.CHECKING,
        isReady = state == ai.antigem.data.agent.dsh.DshState.READY,
        running = status?.running == true && state == ai.antigem.data.agent.dsh.DshState.READY,
        onStart = onStart,
        onRestart = onRestart,
        onStop = onStop
    )
    return when (state) {
        ai.antigem.data.agent.dsh.DshState.CHECKING -> entry(L.agents.agentStatusUi.startingWaitingForTheServer)
        ai.antigem.data.agent.dsh.DshState.READY -> entry(status?.version?.takeIf { it.isNotBlank() }?.let { L.agents.agentStatusUi.dshVersion(it) })
        // remote DSH: no local install/restart — setup means the remote server card, retry means re-asking it
        ai.antigem.data.agent.dsh.DshState.NOT_INSTALLED -> entry(L.agents.agentStatusUi.dshRemoteNotInstalled, AgentStatusAction(L.common.setUp, onSetup))
        ai.antigem.data.agent.dsh.DshState.DISABLED -> entry(L.agents.agentStatusUi.dshRemoteNotConfigured, AgentStatusAction(L.common.setUp, onSetup))
        ai.antigem.data.agent.dsh.DshState.OUTDATED -> entry(L.agents.agentStatusUi.thisServerHasNoDeepseekHarness, AgentStatusAction(L.common.setUp, onSetup))
        ai.antigem.data.agent.dsh.DshState.OFFLINE -> entry(L.agents.agentStatusUi.theServerIsNotRunning, AgentStatusAction(L.common.retry, onRetry))
        ai.antigem.data.agent.dsh.DshState.ERROR -> entry(status?.error, AgentStatusAction(L.common.retry, onRetry))
    }
}

/** fx's status: its ACP bridge state, with the provider the next process runs. */
fun fxStatusEntry(
    state: FxState,
    provider: String,
    onStart: () -> Unit,
    onRestart: () -> Unit = onStart,
    onStop: () -> Unit
): AgentStatusEntry {
    val color = when (state) {
        FxState.READY -> SystemStatus.READY.dotColor
        FxState.CHECKING -> SystemStatus.STARTING.dotColor
        FxState.ERROR, FxState.OUTDATED -> ClaudeStatus.ERROR.dotColor
        else -> SystemStatus.OFFLINE.dotColor
    }
    val label = when (state) {
        FxState.IDLE -> L.fx.state.idle
        FxState.CHECKING -> L.fx.state.checking
        FxState.READY -> L.fx.state.ready
        FxState.OFFLINE -> L.fx.state.offline
        FxState.DISABLED -> L.fx.state.disabled
        FxState.OUTDATED -> L.fx.state.outdated
        FxState.ERROR -> L.fx.state.error
    }
    val action = when (state) {
        FxState.IDLE, FxState.OFFLINE, FxState.DISABLED -> AgentStatusAction(L.common.start, onStart)
        // the bridge itself has to change, so a plain start would only fail again
        FxState.OUTDATED -> AgentStatusAction(L.common.restart, onRestart)
        FxState.ERROR -> AgentStatusAction(L.common.retry, onStart)
        else -> null
    }
    val providerLabel = when (provider) {
        FxPreferences.PROVIDER_NANO -> L.fx.provider.nano
        FxPreferences.PROVIDER_SAIL -> L.fx.provider.sail
        else -> provider
    }
    return AgentStatusEntry(
        AgentKind.FX, label, color, "${L.fx.settings.provider}: $providerLabel", action,
        pending = state == FxState.CHECKING,
        isReady = state == FxState.READY,
        running = state == FxState.READY,
        onStart = onStart, onRestart = onRestart, onStop = onStop
    )
}

fun claudePlanLabel(raw: String): String = when (raw.lowercase()) {
    "pro" -> L.agents.agentStatusUi.pro
    "max" -> L.agents.agentStatusUi.max
    "team" -> L.agents.agentStatusUi.team
    "enterprise" -> L.agents.agentStatusUi.enterprise
    else -> raw.replaceFirstChar { it.uppercase() }
}

/**
 * Connection dot for one or two agents. With two different states the upper half is [top] (Antigravity) and the
 * lower half [bottom] (Claude Code); the same state (or one agent) draws one solid dot.
 */
@Composable
fun AgentStatusDot(top: Color, bottom: Color?, modifier: Modifier = Modifier, size: Dp = 11.dp, pulsing: Boolean = false) =
    AgentStatusDot(listOfNotNull(top, bottom), modifier, size, pulsing)

/**
 * Connection dot for up to three agents, one slice each in the order given (Antigravity, Claude Code, OpenCode):
 * one agent is a solid dot, two are an upper and a lower half, three are thirds (top, lower right, lower left).
 * Agents in the same state draw one solid dot.
 */
@Composable
fun AgentStatusDot(colors: List<Color>, modifier: Modifier = Modifier, size: Dp = 11.dp, pulsing: Boolean = false) {
    val alpha = if (pulsing) {
        val transition = rememberInfiniteTransition(label = "agent_dot")
        transition.animateFloat(1f, 0.4f, infiniteRepeatable(tween(850), RepeatMode.Reverse), label = "agent_dot_alpha").value
    } else 1f
    val slices = colors.ifEmpty { listOf(SystemStatus.OFFLINE.dotColor) }
    Canvas(modifier.size(size).graphicsLayer { this.alpha = alpha }) {
        when {
            slices.distinct().size == 1 -> drawCircle(slices.first())
            slices.size == 2 -> {
                drawArc(slices[0], startAngle = 180f, sweepAngle = 180f, useCenter = true)
                drawArc(slices[1], startAngle = 0f, sweepAngle = 180f, useCenter = true)
            }
            else -> {
                // the first slice is centred on top (-90°), then clockwise
                val sweep = 360f / slices.size
                slices.forEachIndexed { i, c -> drawArc(c, startAngle = -90f - sweep / 2 + i * sweep, sweepAngle = sweep, useCenter = true) }
            }
        }
    }
}

/**
 * Round agent mark (tinted with the agent's color) with an optional status badge. The glyph inside is a
 * custom vector mark per harness (see [AgentGlyph]), scaled with [size] so it stays crisp from the
 * 18dp sidebar badges to the 44dp picker/account marks.
 */
@Composable
fun AgentMark(agent: AgentKind, modifier: Modifier = Modifier, size: Dp = 32.dp, statusColor: Color? = null) {
    val accent = agent.accent()
    val compact = size <= 20.dp
    Box(modifier.size(size)) {
        Box(
            Modifier.size(size).clip(CircleShape)
                .background(
                    Brush.linearGradient(
                        listOf(accent.copy(alpha = 0.21f), accent.copy(alpha = 0.07f))
                    )
                )
                .border(if (compact) 0.8.dp else 1.dp, accent.copy(alpha = 0.40f), CircleShape)
                .clearAndSetSemantics { },
            contentAlignment = Alignment.Center
        ) {
            AgentGlyph(agent, accent, if (compact) size * 0.66f else size * 0.62f)
        }
        if (statusColor != null) {
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .size(size * 0.34f)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(1.5.dp)
                    .clip(CircleShape)
                    .background(statusColor)
            )
        }
    }
}

/**
 * The harness's own vector glyph, drawn on a 100x100 normalized square canvas of [glyphSize],
 * so every path and stroke scales identically from 16dp drawer badges to 60dp status marks.
 */
@Composable
private fun AgentGlyph(agent: AgentKind, accent: Color, glyphSize: Dp) {
    val surface = MaterialTheme.colorScheme.surface
    Canvas(Modifier.size(glyphSize)) {
        val u = size.minDimension
        val ox = (size.width - u) / 2f
        val oy = (size.height - u) / 2f
        val cx = size.width / 2f
        val cy = size.height / 2f
        fun px(v: Float) = ox + (v / 100f) * u
        fun py(v: Float) = oy + (v / 100f) * u
        fun s(v: Float) = (v / 100f) * u
        when (agent) {
            // Antigravity: sculpted smooth rounded A-arch with soft flared feet.
            AgentKind.AGY -> {
                val arch = Path().apply {
                    moveTo(px(22f), py(80f))
                    cubicTo(px(16f), py(80f), px(14f), py(75f), px(17f), py(69f))
                    lineTo(px(41f), py(21f))
                    cubicTo(px(45f), py(13f), px(55f), py(13f), px(59f), py(21f))
                    lineTo(px(83f), py(69f))
                    cubicTo(px(86f), py(75f), px(84f), py(80f), px(78f), py(80f))
                    cubicTo(px(71f), py(80f), px(67f), py(76f), px(64f), py(70f))
                    cubicTo(px(59f), py(60f), px(56f), py(53f), px(50f), py(53f))
                    cubicTo(px(44f), py(53f), px(41f), py(60f), px(36f), py(70f))
                    cubicTo(px(33f), py(76f), px(29f), py(80f), px(22f), py(80f))
                    close()
                }
                drawPath(arch, accent)
            }
            // Claude Code: 12-ray organic asymmetric starburst with tapered rays.
            AgentKind.CLAUDE -> {
                val rays = arrayOf(
                    floatArrayOf(-90f, 42f, 3.1f),
                    floatArrayOf(-61f, 35f, 2.6f),
                    floatArrayOf(-32f, 41f, 3.0f),
                    floatArrayOf(-2f, 36f, 2.7f),
                    floatArrayOf(27f, 42f, 3.1f),
                    floatArrayOf(58f, 34f, 2.5f),
                    floatArrayOf(88f, 41f, 3.0f),
                    floatArrayOf(118f, 35f, 2.6f),
                    floatArrayOf(148f, 42f, 3.1f),
                    floatArrayOf(179f, 36f, 2.7f),
                    floatArrayOf(209f, 41f, 3.0f),
                    floatArrayOf(240f, 34f, 2.5f)
                )
                val rayStroke = Stroke(width = s(1.8f), join = StrokeJoin.Round)
                for (ray in rays) {
                    val rad = Math.toRadians(ray[0].toDouble()).toFloat()
                    val perp = rad + (Math.PI / 2.0).toFloat()
                    val tipX = cx + cos(rad) * s(ray[1])
                    val tipY = cy + sin(rad) * s(ray[1])
                    val hw = s(ray[2])
                    val p = Path().apply {
                        moveTo(cx + cos(perp) * hw, cy + sin(perp) * hw)
                        lineTo(tipX, tipY)
                        lineTo(cx - cos(perp) * hw, cy - sin(perp) * hw)
                        close()
                    }
                    drawPath(p, accent)
                    drawPath(p, accent, style = rayStroke)
                }
                drawCircle(accent, radius = s(8.2f), center = Offset(cx, cy))
            }
            // OpenCode: sharp architectural outer square frame with two-tone nested inner block.
            AgentKind.OPENCODE -> {
                val frame = Path().apply {
                    fillType = PathFillType.EvenOdd
                    moveTo(px(18f), py(18f))
                    lineTo(px(82f), py(18f))
                    lineTo(px(82f), py(82f))
                    lineTo(px(18f), py(82f))
                    close()
                    moveTo(px(30f), py(30f))
                    lineTo(px(30f), py(70f))
                    lineTo(px(70f), py(70f))
                    lineTo(px(70f), py(30f))
                    close()
                }
                drawPath(frame, accent)
                drawRect(
                    accent.copy(alpha = 0.55f),
                    topLeft = Offset(px(38f), py(38f)),
                    size = Size(s(24f), s(24f))
                )
                drawRect(
                    accent,
                    topLeft = Offset(px(38f), py(48f)),
                    size = Size(s(24f), s(14f))
                )
            }
            // Codex: OpenAI 6-petal interlocking hexagonal blossom.
            AgentKind.CODEX -> {
                val petal = Path().apply {
                    moveTo(px(50f), py(38f))
                    lineTo(px(50f), py(22f))
                    cubicTo(px(50f), py(13f), px(62f), py(11f), px(69f), py(17f))
                    cubicTo(px(76f), py(23f), px(74f), py(35f), px(65f), py(39f))
                    lineTo(px(52f), py(46f))
                }
                val petalStroke = Stroke(width = s(6.4f), cap = StrokeCap.Round, join = StrokeJoin.Round)
                for (i in 0 until 6) {
                    rotate(i * 60f, pivot = Offset(cx, cy)) {
                        drawPath(petal, accent, style = petalStroke)
                    }
                }
            }
            // DeepSeek Harness: sculpted whale facing left with sweeping twin-lobed tail fluke.
            AgentKind.DSH -> {
                val whale = Path().apply {
                    moveTo(px(13f), py(56f))
                    cubicTo(px(13f), py(36f), px(28f), py(24f), px(48f), py(25f))
                    cubicTo(px(61f), py(26f), px(70f), py(34f), px(75f), py(43f))
                    cubicTo(px(80f), py(35f), px(87f), py(28f), px(91f), py(30f))
                    cubicTo(px(93f), py(31f), px(88f), py(41f), px(83f), py(47f))
                    cubicTo(px(89f), py(49f), px(94f), py(54f), px(91f), py(57f))
                    cubicTo(px(88f), py(60f), px(81f), py(55f), px(76f), py(51f))
                    cubicTo(px(69f), py(65f), px(53f), py(73f), px(35f), py(72f))
                    cubicTo(px(21f), py(71f), px(13f), py(65f), px(13f), py(56f))
                    close()
                }
                drawPath(whale, accent)
                val fin = Path().apply {
                    moveTo(px(40f), py(69f))
                    cubicTo(px(43f), py(78f), px(52f), py(82f), px(58f), py(78f))
                    cubicTo(px(54f), py(74f), px(52f), py(69f), px(52f), py(65f))
                    close()
                }
                drawPath(fin, accent.copy(alpha = 0.88f))
                drawCircle(surface, radius = s(3.8f), center = Offset(px(29f), py(49f)))
            }
            // fx: sharp geometric f with curved top hook + x monogram.
            AgentKind.FX -> {
                val fStem = Path().apply {
                    moveTo(px(48f), py(21f))
                    cubicTo(px(38f), py(20f), px(33f), py(26f), px(32f), py(37f))
                    lineTo(px(28f), py(79f))
                }
                drawPath(fStem, accent, style = Stroke(width = s(8.5f), cap = StrokeCap.Round))
                drawLine(
                    accent, Offset(px(20f), py(45f)), Offset(px(44f), py(45f)),
                    strokeWidth = s(8f), cap = StrokeCap.Round
                )
                drawLine(
                    accent, Offset(px(54f), py(43f)), Offset(px(80f), py(77f)),
                    strokeWidth = s(8.5f), cap = StrokeCap.Round
                )
                drawLine(
                    accent, Offset(px(80f), py(43f)), Offset(px(54f), py(77f)),
                    strokeWidth = s(8.5f), cap = StrokeCap.Round
                )
            }
            // On-device: weighted smartphone outline with top pill, 4-point AI star, and gesture bar.
            AgentKind.LOCAL -> {
                drawRoundRect(
                    accent,
                    topLeft = Offset(px(27f), py(13f)),
                    size = Size(s(46f), s(74f)),
                    cornerRadius = CornerRadius(s(11f), s(11f)),
                    style = Stroke(width = s(7.5f), cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
                drawLine(
                    accent, Offset(px(43f), py(23f)), Offset(px(57f), py(23f)),
                    strokeWidth = s(5f), cap = StrokeCap.Round
                )
                val star = Path().apply {
                    moveTo(px(50f), py(37f))
                    cubicTo(px(51f), py(46f), px(54f), py(49f), px(63f), py(50f))
                    cubicTo(px(54f), py(51f), px(51f), py(54f), px(50f), py(63f))
                    cubicTo(px(49f), py(54f), px(46f), py(51f), px(37f), py(50f))
                    cubicTo(px(46f), py(49f), px(49f), py(46f), px(50f), py(37f))
                    close()
                }
                drawPath(star, accent)
                drawLine(
                    accent.copy(alpha = 0.7f), Offset(px(42f), py(77f)), Offset(px(58f), py(77f)),
                    strokeWidth = s(4.5f), cap = StrokeCap.Round
                )
            }
        }
    }
}

/** One agent row: mark, name, state, detail and its action. */
@Composable
fun AgentStatusRow(
    entry: AgentStatusEntry,
    modifier: Modifier = Modifier,
    onActionDone: () -> Unit = {},
    onStopRequest: (AgentStatusEntry) -> Unit = {},
    // the cloud badge next to DeepSeek Harness (omitted on the Cloud tab, where every row is cloud)
    showCloudBadge: Boolean = true,
    // one-line detail (the Cloud tab when the box is suspended/cooling: no multi-line error wall)
    singleLineDetail: Boolean = false
) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        AgentMark(entry.agent, size = 34.dp, statusColor = entry.color)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) { }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(entry.agent.label(), fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                if (showCloudBadge && entry.agent == AgentKind.DSH) {
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        Icons.Filled.Cloud,
                        contentDescription = L.chat.remoteTarget.cloud,
                        tint = Color(0xFF38BDF8).copy(alpha = 0.9f),
                        modifier = Modifier.size(14.dp)
                    )
                }
                Spacer(Modifier.width(6.dp))
                Text(entry.label, fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = entry.color, maxLines = 1)
            }
            entry.detail?.let {
                Text(
                    it,
                    fontSize = if (singleLineDetail) 11.sp else 11.5.sp,
                    lineHeight = 14.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                    maxLines = if (singleLineDetail) 1 else 3,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        val name = entry.agent.label()
        val start = entry.onStart
        val restart = entry.onRestart
        val stop = entry.onStop
        val action = entry.action
        // Uniform lifecycle for every harness: pending only spins; stopped/lazy-idle starts; running
        // restarts or stops; install/sign-in/retry/offline keep their pill (wired by the entry builders).
        when {
            entry.pending -> {
                Spacer(Modifier.width(6.dp))
                CircularProgressIndicator(
                    Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = entry.agent.accent()
                )
            }
            // stopped by the user: one Start
            entry.stoppedByUser && start != null -> {
                Spacer(Modifier.width(6.dp))
                AgentControlIcon(Icons.Filled.PlayArrow, entry.agent.accent(), "${L.common.start} $name", start)
            }
            // not ready for another reason (install, sign in, retry, offline/disabled start): its pill
            action != null -> {
                Spacer(Modifier.width(8.dp))
                AgentActionPill(
                    text = action.label,
                    color = entry.agent.accent(),
                    onClick = {
                        action.onClick()
                        onActionDone()
                    },
                    spokenLabel = "$name, ${action.label}"
                )
            }
            // running: restart or stop it
            entry.running && restart != null && stop != null -> {
                AgentControlIcon(Icons.Outlined.RestartAlt, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f), "${L.common.restart} $name", restart)
                AgentControlIcon(Icons.Filled.Stop, MaterialTheme.colorScheme.error, "${L.common.stop} $name") { onStopRequest(entry) }
            }
            entry.running && restart != null -> {
                AgentControlIcon(Icons.Outlined.RestartAlt, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f), "${L.common.restart} $name", restart)
            }
            // installed and ready but idle (lazy start on first message): start it
            entry.isReady && start != null -> {
                Spacer(Modifier.width(6.dp))
                AgentControlIcon(Icons.Filled.PlayArrow, entry.agent.accent(), "${L.common.start} $name", start)
            }
            // installed but not running: start it
            restart != null -> {
                Spacer(Modifier.width(6.dp))
                AgentControlIcon(Icons.Filled.PlayArrow, entry.agent.accent(), "${L.common.start} $name", restart)
            }
            start != null -> {
                Spacer(Modifier.width(6.dp))
                AgentControlIcon(Icons.Filled.PlayArrow, entry.agent.accent(), "${L.common.start} $name", start)
            }
        }
    }
}

/** One small icon button of a harness row (start, restart, stop). */
@Composable
private fun AgentControlIcon(icon: ImageVector, tint: Color, label: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(30.dp)) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(18.dp))
    }
}

@Composable
fun AgentActionPill(text: String, color: Color, onClick: () -> Unit, spokenLabel: String? = null) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = color.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.35f)),
        modifier = Modifier.semantics {
            this.role = Role.Button
            if (spokenLabel != null) contentDescription = spokenLabel
        }
    ) {
        Text(
            text,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = color,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
        )
    }
}

/**
 * Top-bar status: the (split) dot; tapping opens each agent's state with its fix (sign in, set up, restart)
 * and the server logs.
 */
@Composable
fun AgentStatusIndicator(
    entries: List<AgentStatusEntry>,
    onOpenServerLogs: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: ChatViewModel? = null
) {
    var open by remember { mutableStateOf(false) }
    val talkBackOn = rememberTalkBackOn()
    val agy = entries.find { it.agent == AgentKind.AGY }
    val claude = entries.find { it.agent == AgentKind.CLAUDE }
    val openCode = entries.find { it.agent == AgentKind.OPENCODE }
    val codex = entries.find { it.agent == AgentKind.CODEX }
    val dsh = entries.find { it.agent == AgentKind.DSH }
    // one slice per enabled agent
    val colors = listOfNotNull(agy, claude, openCode, codex, dsh).map { it.color }
    Box(
        modifier = modifier
            .a11yMinTouchTarget(talkBackOn)
            .size(36.dp)
            .clip(CircleShape)
            .semantics {
                contentDescription = L.components.a11y.agentStatusValue(
                    entries.joinToString { "${it.agent.label()}: ${it.label}" }
                )
            }
            .clickable(role = Role.Button) { open = true },
        contentAlignment = Alignment.Center
    ) {
        AgentStatusDot(
            colors = colors,
            size = if (colors.distinct().size > 1) 12.dp else 11.dp,
            pulsing = entries.any { it.pending }
        )
        AgentStatusMenu(entries, expanded = open, onDismiss = { open = false }, onOpenServerLogs = onOpenServerLogs, viewModel = viewModel)
    }
}

/**
 * The agents' status popup (each agent's state with its fix, the server logs and, with [onRestartServer], a restart
 * of the server, which many did not find inside the logs); anchored to its parent.
 */
@Composable
fun AgentStatusMenu(
    entries: List<AgentStatusEntry>,
    expanded: Boolean,
    onDismiss: () -> Unit,
    onOpenServerLogs: () -> Unit,
    onRestartServer: (() -> Unit)? = null,
    onOpenCloudDesktop: (() -> Unit)? = null,
    viewModel: ChatViewModel? = null
) {
    var stopEntry by remember { mutableStateOf<AgentStatusEntry?>(null) }
    var showStopAllConfirm by remember { mutableStateOf(false) }
    var showStopAllCloudConfirm by remember { mutableStateOf(false) }
    var codexSignInBackend by remember { mutableStateOf<ai.antigem.data.agent.codex.CodexChatBackend?>(null) }
    // the Cloud box's live state, lifted from InstaBoxStatusBar: drives row detail suppression and
    // is reset on a host/machine switch
    var cloudMachineState by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val vm = viewModel
    // Prefer the view model's own preference flows so this menu never drifts from the app's state;
    // own instances only as a fallback when there is no view model.
    val agentPrefs = remember(context) { AgentPreferences(context) }
    val dshPrefs = remember(context) { DshPreferences(context) }
    val enabledAgents by (vm?.enabledAgents ?: agentPrefs.enabled).collectAsState()
    val dshRemoteUrl by (vm?.dshPrefs?.remoteUrl ?: dshPrefs.remoteUrl).collectAsState()
    val dshRemoteToken by (vm?.dshPrefs?.remoteToken ?: dshPrefs.remoteToken).collectAsState()
    // the box list and the active box drive the Cloud cards (each box has its own machine, key and
    // cooldown identity); the legacy single-box slot is the fallback while the registry has no box
    val boxRegistry = remember(context) { BoxRegistry.of(context) }
    val boxes by boxRegistry.boxes.collectAsState()
    val activeBoxId by boxRegistry.activeId.collectAsState()
    val activeBox = boxes.firstOrNull { it.id == activeBoxId }
    // each box has its own cooldown identity (its machine plus its own dsh host); the active box's
    // drives the shared tracker scope, and the legacy slot is the fallback while no box exists
    val activeBoxHostKey = activeBox?.let { CloudCooldownTracker.boxKeyFor(it.instaboxMachine, it.dshUrl) }
        ?: CloudCooldownTracker.boxKeyFor(CloudDesktopPrefs.machine(context), dshRemoteUrl)
    // a Cloud host counts as configured only with both its URL and bridge token (like the chat screens)
    val cloudConfigured = dshRemoteUrl.isNotBlank() && dshRemoteToken.isNotBlank()
    val serverStatus by LocalServerManager.status.collectAsState()
    // Phone | Cloud tabs: shown whenever a box exists (even an unconfigured one, whose card offers
    // setup) or a Cloud host is configured; each tab lists strictly its own harnesses.
    // The tab the user picked is kept across open/close (and rotation); only the very first open follows
    // the chat on screen (a cloud chat or a DeepSeek Harness chat opens on Cloud).
    var cloudTab by rememberSaveable { mutableStateOf(false) }
    var cloudTabPicked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(expanded) {
        if (expanded && !cloudTabPicked) {
            cloudTab = vm?.activeRemoteTarget?.value == true ||
                vm?.currentConversation?.value?.agent == AgentKind.DSH
        }
    }
    val showTabs = vm != null && (boxes.isNotEmpty() || cloudConfigured)
    val onCloudTab = showTabs && cloudTab
    // the active box can change while the menu is open (a card was tapped): drop the previous box's
    // machine state so the Cloud rows never describe the wrong box
    LaunchedEffect(activeBoxId, activeBoxHostKey) { cloudMachineState = null }
    LaunchedEffect(expanded, onCloudTab) {
        // live Cloud statuses need the remote backends running: start them on demand (idempotent)
        if (expanded && onCloudTab && vm != null) {
            if (AgentKind.AGY in enabledAgents) vm.ensureRemoteHarnessStarted(AgentKind.AGY)
            if (AgentKind.OPENCODE in enabledAgents) vm.ensureRemoteHarnessStarted(AgentKind.OPENCODE)
            if (AgentKind.CODEX in enabledAgents) vm.ensureRemoteHarnessStarted(AgentKind.CODEX)
            if (AgentKind.FX in enabledAgents) vm.ensureRemoteHarnessStarted(AgentKind.FX)
        }
    }
    // Explicitly local and remote backend flows, collected directly so each tab always reflects its own
    // host even while a chat of the other host is on screen (the passed entries follow the routed backend).
    val localOcState = vm?.let { it.openCodeBackend.state.collectAsState().value } ?: OpenCodeState.CHECKING
    val localOcStatus = vm?.let { it.openCodeBackend.status.collectAsState().value }
    val localCxState = vm?.let { it.codexBackend.chatState.collectAsState().value } ?: CodexState.CHECKING
    val localCxStatus = vm?.let { it.codexBackend.status.collectAsState().value }
    val localCxAccount = vm?.let { it.codexBackend.account.collectAsState().value }
    // fx: each tab reads its own backend directly, never the chat on screen (entries follow the routed one)
    val localFxState = vm?.let { it.fxBackend.state.collectAsState().value } ?: FxState.CHECKING
    val localFxProvider = vm?.let { it.fxBackend.provider.collectAsState().value } ?: FxPreferences.PROVIDER_NANO
    val remoteFxState = vm?.let { it.remoteFxBackend.state.collectAsState().value } ?: FxState.CHECKING
    val remoteFxProvider = vm?.let { it.remoteFxBackend.provider.collectAsState().value } ?: FxPreferences.PROVIDER_NANO
    val remoteOcState = vm?.let { it.remoteOpenCodeBackend.state.collectAsState().value } ?: OpenCodeState.CHECKING
    val remoteOcStatus = vm?.let { it.remoteOpenCodeBackend.status.collectAsState().value }
    val remoteCxState = vm?.let { it.remoteCodexBackend.chatState.collectAsState().value } ?: CodexState.CHECKING
    val remoteCxStatus = vm?.let { it.remoteCodexBackend.status.collectAsState().value }
    val remoteCxAccount = vm?.let { it.remoteCodexBackend.account.collectAsState().value }
    val remoteAgyState = vm?.let { it.remoteAgyBackend.state.collectAsState().value } ?: ai.antigem.data.agent.agy.RemoteAgyState.CHECKING
    val remoteAgyStatus = vm?.let { it.remoteAgyBackend.status.collectAsState().value }
    val remoteAgyModel = vm?.let { it.remoteAgyBackend.selectedModelId.collectAsState().value }.orEmpty()
    val dshState = vm?.let { it.dshBackend.state.collectAsState().value } ?: ai.antigem.data.agent.dsh.DshState.CHECKING
    val dshStatus = vm?.let { it.dshBackend.status.collectAsState().value }
    val serverRestarting = serverStatus is LocalServerStatus.Starting
    // Phone entries: AGY/Claude from the passed entries with starts rewired through startLocalHarness,
    // OpenCode/Codex rebuilt from the explicitly local backends. Never DSH.
    // Start (and the offline/start pills) go through startLocalHarness; Restart keeps each harness's own
    // restart (the hub restart / Claude restart), never a plain start.
    fun rewirePhone(entry: AgentStatusEntry, onRestart: () -> Unit): AgentStatusEntry = entry.copy(
        onStart = { startLocalHarness(context, vm!!, entry.agent) },
        onRestart = onRestart,
        action = entry.action?.let { act ->
            if (act.label == L.common.start || act.label == L.common.restart) {
                AgentStatusAction(act.label) { startLocalHarness(context, vm!!, entry.agent) }
            } else act
        }
    )
    val phoneEntries: List<AgentStatusEntry> = if (vm == null) {
        entries
    } else {
        val origOc = entries.find { it.agent == AgentKind.OPENCODE }
        val origCx = entries.find { it.agent == AgentKind.CODEX }
        listOfNotNull(
            entries.find { it.agent == AgentKind.AGY }?.let {
                rewirePhone(it) {
                    if (AgyBridgeService.instance.systemConnectionState.value is SystemConnectionState.Connected) {
                        BridgeInfo.controlHub("restart")
                    } else {
                        onRestartServer?.invoke() ?: LocalServerManager.restartServer(context)
                    }
                }
            },
            entries.find { it.agent == AgentKind.CLAUDE }?.let { rewirePhone(it) { vm.claudeAccount.restartServer() } },
            origOc?.let {
                openCodeStatusEntry(
                    state = localOcState, status = localOcStatus, serverRestarting = serverRestarting,
                    onSetup = { vm.openCodeBackend.startCliJob("install") },
                    onRestartServer = { startLocalHarness(context, vm, AgentKind.OPENCODE) },
                    onRetry = { vm.openCodeBackend.retryConnections() },
                    onStart = { startLocalHarness(context, vm, AgentKind.OPENCODE) },
                    onRestart = { startLocalHarness(context, vm, AgentKind.OPENCODE) },
                    onStop = { vm.openCodeBackend.stopServer() }
                )
            },
            origCx?.let {
                codexStatusEntry(
                    state = localCxState, status = localCxStatus, account = localCxAccount,
                    serverRestarting = serverRestarting,
                    onSetup = { vm.codexBackend.startCliJob("install") },
                    onSignIn = {
                        onDismiss()
                        vm.codexBackend.startLogin(deviceCode = AuthPreferences.currentRemoteMode)
                        codexSignInBackend = vm.codexBackend
                    },
                    onRestartServer = { startLocalHarness(context, vm, AgentKind.CODEX) },
                    onRetry = { vm.codexBackend.retryConnections() },
                    onStart = { startLocalHarness(context, vm, AgentKind.CODEX) },
                    onRestart = { startLocalHarness(context, vm, AgentKind.CODEX) },
                    onStop = { vm.codexBackend.stopServer() }
                )
            },
            if (AgentKind.FX in enabledAgents) fxStatusEntry(
                state = localFxState, provider = localFxProvider,
                onStart = { startLocalHarness(context, vm, AgentKind.FX) },
                onRestart = {
                    // an outdated bridge has to be replaced, not just re-dialed; otherwise stop, then start
                    if (vm.fxBackend.state.value == FxState.OUTDATED) {
                        startLocalHarness(context, vm, AgentKind.FX)
                    } else {
                        vm.fxBackend.stop()
                        vm.fxBackend.start(explicit = true)
                    }
                },
                onStop = { vm.fxBackend.stop() }
            ) else null,
            entries.find { it.agent == AgentKind.LOCAL }
        )
    }
    // Cloud entries: built only from the remote backends (plus DSH), never touching the local server.
    val cloudEntries: List<AgentStatusEntry> = if (vm == null) {
        emptyList()
    } else {
        listOfNotNull(
            if (AgentKind.AGY in enabledAgents) remoteAgyStatusEntry(
                state = remoteAgyState, status = remoteAgyStatus, model = remoteAgyModel, serverRestarting = false,
                onSetup = { ai.antigem.ui.dsh.openDshSettings(ai.antigem.ui.dsh.DshSettingsPage.SERVER) },
                onRestartServer = { vm.remoteAgyBackend.restartServer() },
                onRetry = { vm.remoteAgyBackend.retryConnections() },
                onStart = { vm.remoteAgyBackend.startServer() },
                onRestart = { vm.remoteAgyBackend.restartServer() },
                onStop = { vm.remoteAgyBackend.stopServer() }
            ) else null,
            if (AgentKind.OPENCODE in enabledAgents) openCodeStatusEntry(
                state = remoteOcState, status = remoteOcStatus, serverRestarting = false,
                onSetup = { ai.antigem.ui.dsh.openDshSettings(ai.antigem.ui.dsh.DshSettingsPage.SERVER) },
                onRestartServer = { vm.remoteOpenCodeBackend.restartServer() },
                onRetry = { vm.remoteOpenCodeBackend.retryConnections() },
                onStart = { vm.remoteOpenCodeBackend.restartServer() },
                onRestart = { vm.remoteOpenCodeBackend.restartServer() },
                onStop = { vm.remoteOpenCodeBackend.stopServer() }
            ) else null,
            if (AgentKind.CODEX in enabledAgents) codexStatusEntry(
                state = remoteCxState, status = remoteCxStatus, account = remoteCxAccount, serverRestarting = false,
                onSetup = { ai.antigem.ui.dsh.openDshSettings(ai.antigem.ui.dsh.DshSettingsPage.SERVER) },
                onSignIn = {
                    onDismiss()
                    vm.remoteCodexBackend.startLogin(deviceCode = true)
                    codexSignInBackend = vm.remoteCodexBackend
                },
                onRestartServer = { vm.remoteCodexBackend.restartServer() },
                onRetry = { vm.remoteCodexBackend.retryConnections() },
                onStart = { vm.remoteCodexBackend.restartServer() },
                onRestart = { vm.remoteCodexBackend.restartServer() },
                onStop = { vm.remoteCodexBackend.stopServer() }
            ) else null,
            if (AgentKind.DSH in enabledAgents) dshStatusEntry(
                state = dshState, status = dshStatus, serverRestarting = false,
                onSetup = { ai.antigem.ui.dsh.openDshSettings(ai.antigem.ui.dsh.DshSettingsPage.SERVER) },
                onRestartServer = { vm.dshBackend.restartServer() },
                onRetry = { vm.dshBackend.retryConnections() },
                onStart = { vm.dshBackend.restartServer() },
                onRestart = { vm.dshBackend.restartServer() },
                onStop = { vm.dshBackend.stopServer() }
            ) else null,
            if (AgentKind.FX in enabledAgents) fxStatusEntry(
                state = remoteFxState, provider = remoteFxProvider,
                onStart = { vm.remoteFxBackend.start(explicit = true) },
                onRestart = {
                    vm.remoteFxBackend.stop()
                    vm.remoteFxBackend.start(explicit = true)
                },
                onStop = { vm.remoteFxBackend.stop() }
            ) else null
        )
    }
    // When the Cloud box is suspended or cooling down, the remote backends all answer with the same
    // long raw error ("Sandbox offline: it is paused…", "machine is cooling down…"). Replace those
    // walls with one clean muted status per row and keep the Cloud rows compact.
    val cloudCooldownUntil by CloudCooldownTracker.cooldownUntilMs.collectAsState()
    val cloudCooling = cloudCooldownUntil != null && CloudCooldownTracker.remainingMs(activeBoxHostKey) > 0L
    val cloudSuspended = cloudMachineState?.lowercase() == "suspended"
    val cloudPausedDetail = when {
        cloudSuspended -> "Box suspended"
        cloudCooling -> "Cooling down"
        else -> null
    }
    val activeCloudEntries = if (cloudPausedDetail != null) {
        cloudEntries.map { e ->
            if (e.agent == AgentKind.AGY || e.agent == AgentKind.OPENCODE || e.agent == AgentKind.CODEX || e.agent == AgentKind.DSH || e.agent == AgentKind.FX) {
                e.copy(detail = cloudPausedDetail)
            } else e
        }
    } else cloudEntries
    val activeEntries = if (onCloudTab) activeCloudEntries else phoneEntries
    // Bulk Stop all / Start all act on this phone's harnesses only: never on the routed (cloud) OpenCode/Codex
    // entries ChatScreen passes during a cloud chat (their callbacks are the remote backends'), and never in
    // SSH (remote-mode) operation, where the "server" is another machine. The explicitly local backends on
    // the view model are used instead of entry callbacks.
    val localBulkActions = !AuthPreferences.currentRemoteMode
    val serverRunning = serverStatus is LocalServerStatus.Running || serverStatus is LocalServerStatus.Starting
    // The bridge hosts AGY/OpenCode/Codex (and spawns Claude): once the local server itself is stopped or
    // offline they are not running, whatever their cached status flows still report after a Stop all.
    // The server's explicit state outranks those cached bridge-hosted statuses, or Start all stays hidden.
    val serverStoppedOrOffline = serverStatus is LocalServerStatus.Stopped ||
        serverStatus is LocalServerStatus.Idle || serverStatus is LocalServerStatus.Error
    val anyHarnessRunning = phoneEntries.any { (it.agent == AgentKind.AGY || it.agent == AgentKind.CLAUDE) && it.running } ||
        vm?.openCodeBackend?.status?.value?.running == true ||
        vm?.codexBackend?.status?.value?.running == true ||
        localFxState == FxState.READY
    val localHarnessRunning = !serverStoppedOrOffline && (serverRunning || anyHarnessRunning)
    // fx has no stopped-by-user latch: anything but ready or starting means Start All should offer to start it
    val fxNeedsStart = AgentKind.FX in enabledAgents &&
        localFxState != FxState.READY && localFxState != FxState.CHECKING
    val anyLatched = phoneEntries.any {
        (it.agent == AgentKind.AGY || it.agent == AgentKind.CLAUDE) && it.stoppedByUser
    } ||
        vm?.claudeAccount?.status?.value?.stopped_by_user == true ||
        vm?.openCodeBackend?.status?.value?.stopped_by_user == true ||
        vm?.codexBackend?.status?.value?.stopped_by_user == true ||
        fxNeedsStart
    val showStopAllAction = localBulkActions && localHarnessRunning
    val showStartAllAction = localBulkActions && !showStopAllAction && vm != null &&
        enabledAgents.any { it in AgentPreferences.LOCAL_LAUNCH_HARNESSES || it == AgentKind.FX } &&
        (serverStoppedOrOffline || anyLatched || !localHarnessRunning)
    // Cloud bulk actions touch only the enabled Cloud harnesses on the remote host.
    val showCloudStopAllAction = onCloudTab && cloudEntries.any { it.running }
    val showCloudStartAllAction = onCloudTab && !showCloudStopAllAction && vm != null &&
        cloudEntries.any { it.onStart != null || it.onRestart != null }
    val activeRunningCount = activeEntries.count { it.running }
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(16.dp),
        containerColor = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.18f)),
        shadowElevation = 8.dp,
        modifier = Modifier.width(312.dp).heightIn(max = 520.dp)
    ) {
        Column(Modifier.fillMaxWidth().heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
            if (showTabs) {
                Box(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 1.dp)) {
                    PhoneCloudTabs(cloudSelected = cloudTab, onSelect = { cloudTabPicked = true; cloudTab = it })
                }
            }
            if (onCloudTab && vm != null) {
                // one card per box, the active one first and full-size; the others stay compact and
                // become active when tapped, each with its own machine, key and cooldown scope
                val orderedBoxes = remember(boxes, activeBoxId) {
                    boxes.sortedBy { if (it.id == activeBoxId) 0 else 1 }
                }
                val refreshCloudAgents: () -> Unit = {
                    vm.viewModelScope.launch {
                        if (AgentKind.AGY in enabledAgents) runCatching { vm.remoteAgyBackend.refreshStatus() }
                        if (AgentKind.OPENCODE in enabledAgents) runCatching { vm.remoteOpenCodeBackend.refreshStatus() }
                        if (AgentKind.CODEX in enabledAgents) runCatching { vm.remoteCodexBackend.refreshStatus() }
                        if (AgentKind.DSH in enabledAgents) runCatching { vm.dshBackend.refreshStatus() }
                    }
                }
                if (orderedBoxes.isEmpty()) {
                    // no box left: the legacy single-box slots are still the fallback
                    val legacyMachine = remember(context, expanded, cloudTab, dshRemoteUrl) {
                        CloudDesktopPrefs.machine(context)
                    }
                    InstaBoxStatusBar(
                        machine = legacyMachine,
                        hostKey = CloudCooldownTracker.boxKeyFor(legacyMachine, dshRemoteUrl),
                        apiKey = remember(context, expanded, cloudTab, dshRemoteUrl) {
                            CloudDesktopPrefs.loadKey(context)
                        },
                        scope = vm.viewModelScope,
                        title = legacyMachine,
                        onMachineStateChanged = { cloudMachineState = it },
                        onOpenSettings = {
                            onDismiss()
                            CloudDesktopActivity.openSetup(context, CloudDesktopActivity.TAB_INSTABOX)
                        },
                        // dismiss the menu first so the desktop opens on a clear screen
                        onOpenCloudDesktop = onOpenCloudDesktop?.let { open -> { onDismiss(); open() } },
                        onWakeComplete = refreshCloudAgents
                    )
                } else {
                    orderedBoxes.forEach { box ->
                        key(box.id) {
                            val isActive = box.id == activeBoxId
                            InstaBoxStatusBar(
                                machine = box.instaboxMachine,
                                hostKey = CloudCooldownTracker.boxKeyFor(box.instaboxMachine, box.dshUrl),
                                apiKey = remember(box.id, box.instaboxMachine, expanded) {
                                    boxRegistry.loadInstaBoxKey(box.id)
                                },
                                scope = vm.viewModelScope,
                                active = isActive,
                                compact = !isActive,
                                title = box.instaboxMachine.ifBlank { box.name },
                                onSelect = if (isActive) null else ({ boxRegistry.setActive(box.id) }),
                                onOpenSettings = {
                                    if (!isActive) boxRegistry.setActive(box.id)
                                    onDismiss()
                                    CloudDesktopActivity.openSetup(context, CloudDesktopActivity.TAB_INSTABOX, box.id)
                                },
                                onMachineStateChanged = { state ->
                                    if (boxRegistry.activeId.value == box.id) cloudMachineState = state
                                },
                                // dismiss the menu first so the desktop opens on a clear screen; another
                                // box's desktop makes that box active before it opens
                                onOpenCloudDesktop = onOpenCloudDesktop?.let { open ->
                                    {
                                        if (!isActive) boxRegistry.setActive(box.id)
                                        onDismiss()
                                        open()
                                    }
                                },
                                onWakeComplete = {
                                    // the box just came up: refresh the Cloud rows of the box they describe
                                    if (boxRegistry.activeId.value == box.id) refreshCloudAgents()
                                }
                            )
                        }
                    }
                }
            } else if (!onCloudTab && vm != null) {
                PhoneStatusHeader()
            }
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    L.agents.agentStatusUi.agents,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                    modifier = Modifier.weight(1f).semantics { heading() }
                )
                if (activeEntries.isNotEmpty()) {
                    Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)) {
                        Text(
                            "$activeRunningCount/${activeEntries.size}",
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                }
                when {
                    showCloudStopAllAction -> AgentActionPill(
                        text = L.agents.agentStatusUi.stopAll,
                        color = MaterialTheme.colorScheme.error,
                        onClick = {
                            showStopAllCloudConfirm = true
                        },
                        spokenLabel = L.agents.agentStatusUi.stopAll
                    )

                    showCloudStartAllAction -> AgentActionPill(
                        text = L.agents.agentStatusUi.startAll,
                        color = MaterialTheme.colorScheme.primary,
                        onClick = {
                            vm?.let { v ->
                                if (AgentKind.AGY in enabledAgents) v.remoteAgyBackend.startServer()
                                if (AgentKind.OPENCODE in enabledAgents) v.remoteOpenCodeBackend.restartServer()
                                if (AgentKind.CODEX in enabledAgents) v.remoteCodexBackend.restartServer()
                                if (AgentKind.DSH in enabledAgents) v.dshBackend.restartServer()
                                if (AgentKind.FX in enabledAgents) v.remoteFxBackend.start(explicit = true)
                            }
                        },
                        spokenLabel = L.agents.agentStatusUi.startAll
                    )

                    !onCloudTab && showStopAllAction -> AgentActionPill(
                        text = L.agents.agentStatusUi.stopAll,
                        color = MaterialTheme.colorScheme.error,
                        onClick = {
                            showStopAllConfirm = true
                        },
                        spokenLabel = L.agents.agentStatusUi.stopAll
                    )

                    !onCloudTab && showStartAllAction -> AgentActionPill(
                        text = L.agents.agentStatusUi.startAll,
                        color = MaterialTheme.colorScheme.primary,
                        onClick = {
                            val vm = viewModel
                            if (vm == null) {
                                LocalServerManager.startServer(context)
                            } else {
                                // Latched flags captured before the restart are only a fallback: the decision
                                // below uses each harness's fresh bridge response (restarting the bridge alone
                                // leaves a latched harness stopped — persistent stop marker on the bridge).
                                val claudeLatched = vm.claudeAccount.status.value?.stopped_by_user == true
                                val openCodeLatched = vm.openCodeBackend.status.value?.stopped_by_user == true
                                val codexLatched = vm.codexBackend.status.value?.stopped_by_user == true
                                val enabledSnapshot = enabledAgents
                                // startServer also clears the manager's own stopped-by-user marker
                                LocalServerManager.startServer(context)
                                // In the view-model scope, not a composition scope: this keeps polling
                                // even if the menu is closed while the restart is in flight.
                                vm.viewModelScope.launch {
                                    // Running here only means the session was spawned; the bridge HTTP
                                    // endpoint may not accept requests yet, so readiness is verified per
                                    // harness below before any stop marker is cleared.
                                    withTimeoutOrNull(20_000L) {
                                        LocalServerManager.status.first { it is LocalServerStatus.Running }
                                    }
                                    if (AgentKind.CLAUDE in enabledSnapshot &&
                                        (freshClaudeStoppedByUser() ?: claudeLatched)
                                    ) {
                                        vm.claudeAccount.startServer()
                                    }
                                    if (AgentKind.OPENCODE in enabledSnapshot &&
                                        (freshOpenCodeStoppedByUser(vm) ?: openCodeLatched)
                                    ) {
                                        vm.openCodeBackend.restartServer()
                                    }
                                    if (AgentKind.CODEX in enabledSnapshot &&
                                        (freshCodexStoppedByUser(vm) ?: codexLatched)
                                    ) {
                                        vm.codexBackend.restartServer()
                                    }
                                    if (AgentKind.FX in enabledSnapshot &&
                                        vm.fxBackend.state.value != FxState.READY
                                    ) {
                                        vm.fxBackend.start(explicit = true)
                                    }
                                }
                            }
                        },
                        spokenLabel = L.agents.agentStatusUi.startAll
                    )
                }
            }
            Column(
                Modifier.padding(horizontal = 14.dp),
                verticalArrangement = Arrangement.spacedBy(if (onCloudTab && cloudPausedDetail != null) 8.dp else 12.dp)
            ) {
                activeEntries.forEach {
                    AgentStatusRow(
                        it,
                        onActionDone = {},
                        onStopRequest = { e ->
                            stopEntry = e
                        },
                        showCloudBadge = !onCloudTab,
                        singleLineDetail = onCloudTab && cloudPausedDetail != null
                    )
                }
            }
            HorizontalDivider(
                Modifier.padding(top = 12.dp),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
            )
            if (!onCloudTab) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button) {
                            onDismiss()
                            onOpenServerLogs()
                        }
                        .padding(horizontal = 16.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Outlined.Terminal, null, tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f), modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(L.common.serverLogs, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f), modifier = Modifier.size(18.dp))
                }
                if (onRestartServer != null) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.Button) {
                                onRestartServer()
                            }
                            .padding(horizontal = 16.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Outlined.RestartAlt, null, tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f), modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(10.dp))
                        Text(L.common.restartServer, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                    }
                }
                HorizontalDivider(
                    Modifier.padding(top = 4.dp),
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
                )
                StartupOnLaunchSection(agentPrefs)
            } else {
                CloudAutoConnectRow(vm?.dshPrefs ?: dshPrefs, context)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button) {
                            vm?.let { v ->
                                v.viewModelScope.launch {
                                    if (AgentKind.AGY in enabledAgents) {
                                        runCatching { v.remoteAgyBackend.refreshStatus() }
                                        runCatching { v.remoteAgyBackend.refreshModels() }
                                    }
                                    if (AgentKind.OPENCODE in enabledAgents) {
                                        runCatching { v.remoteOpenCodeBackend.refreshStatus() }
                                    }
                                    if (AgentKind.CODEX in enabledAgents) {
                                        runCatching { v.remoteCodexBackend.refreshStatus() }
                                    }
                                    if (AgentKind.DSH in enabledAgents) {
                                        runCatching { v.dshBackend.refreshStatus() }
                                    }
                                    if (AgentKind.FX in enabledAgents) {
                                        v.remoteFxBackend.start(explicit = true)
                                    }
                                }
                            }
                        }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Outlined.Refresh, null, tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f), modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(L.common.refresh, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button) {
                            onDismiss()
                            ai.antigem.ui.dsh.openDshSettings(ai.antigem.ui.dsh.DshSettingsPage.SERVER)
                        }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Filled.Cloud, null, tint = Color(0xFF38BDF8).copy(alpha = 0.9f), modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(L.agents.agentStatusUi.cloudSettings, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f), modifier = Modifier.size(18.dp))
                }
            }
            if (vm != null) {
                HorizontalDivider(
                    Modifier.padding(top = 4.dp),
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
                )
                HarnessUpdateSection(vm)
            }
        }
    }
    if (showStopAllConfirm) {
        AlertDialog(
            onDismissRequest = { showStopAllConfirm = false },
            title = { Text(L.agents.agentStatusUi.stopAllTitle) },
            text = { Text(L.agents.agentStatusUi.stopAllText) },
            confirmButton = {
                TextButton(onClick = {
                    showStopAllConfirm = false
                    // Local phone only (the pill is hidden in SSH mode): stopping the local bridge ends AGY,
                    // OpenCode and Codex cleanly, so no per-harness stop requests are fired at the bridge
                    // being torn down — and the routed cloud OpenCode/Codex entries are never touched.
                    val vm = viewModel
                    // fx first: its socket close also ends its agent process in the bridge
                    vm?.fxBackend?.stop()
                    val claudeStatus = vm?.claudeAccount?.status?.value
                    val claudeRunning = claudeStatus != null && claudeStatus.installed && !claudeStatus.stopped_by_user
                    val stopClaudeFirst = vm != null && AgentKind.CLAUDE in enabledAgents &&
                        (claudeRunning || entries.any { it.agent == AgentKind.CLAUDE && it.running })
                    if (vm != null && stopClaudeFirst) {
                        // Claude's stop is async (HTTP stop, then a status refresh): wait until it reports
                        // stopped (bounded) before tearing the bridge down, or the request is cut off
                        // mid-flight. Runs in the view-model scope so dismissing the menu cannot cancel it.
                        vm.viewModelScope.launch {
                            vm.claudeAccount.stopServer()
                            withTimeoutOrNull(5_000L) {
                                vm.claudeAccount.status.first { it?.stopped_by_user == true }
                            }
                            LocalServerManager.stopServer(context)
                        }
                    } else {
                        LocalServerManager.stopServer(context)
                    }
                }) { Text(L.agents.agentStatusUi.stopAll, color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showStopAllConfirm = false }) { Text(L.common.cancel) }
            }
        )
    }
    if (showStopAllCloudConfirm) {
        AlertDialog(
            onDismissRequest = { showStopAllCloudConfirm = false },
            title = { Text(L.agents.agentStatusUi.stopAllCloudTitle) },
            text = { Text(L.agents.agentStatusUi.stopAllCloudText) },
            confirmButton = {
                TextButton(onClick = {
                    showStopAllCloudConfirm = false
                    // Cloud harnesses only, on the remote host: never the local server.
                    vm?.let { v ->
                        if (AgentKind.AGY in enabledAgents) v.remoteAgyBackend.stopServer()
                        if (AgentKind.OPENCODE in enabledAgents) v.remoteOpenCodeBackend.stopServer()
                        if (AgentKind.CODEX in enabledAgents) v.remoteCodexBackend.stopServer()
                        if (AgentKind.DSH in enabledAgents) v.dshBackend.stopServer()
                        if (AgentKind.FX in enabledAgents) v.remoteFxBackend.stop()
                    }
                }) { Text(L.agents.agentStatusUi.stopAll, color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showStopAllCloudConfirm = false }) { Text(L.common.cancel) }
            }
        )
    }
    stopEntry?.let { e ->
        AlertDialog(
            onDismissRequest = { stopEntry = null },
            title = { Text(L.agents.agentStatusUi.stopHarnessTitle(e.agent.label())) },
            text = {
                Text(
                    when (e.agent) {
                        AgentKind.AGY -> L.agents.agentStatusUi.stopServerText
                        AgentKind.CLAUDE -> L.agents.agentStatusUi.stopClaudeText
                        else -> L.agents.agentStatusUi.stopHarnessText
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    stopEntry = null
                    e.onStop?.invoke()
                }) { Text(L.common.stop, color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { stopEntry = null }) { Text(L.common.cancel) }
            }
        )
    }
    codexSignInBackend?.let { backend ->
        CodexSignInDialog(backend) { codexSignInBackend = null }
    }
}

/**
 * After Wake/Sleep comes back in a transitional state (starting / resuming / suspending / stopping /
 * pending), poll the machine every 1500 ms (at most 20 rounds, ~30 s) until it settles into a steady
 * state (running / suspended / stopped / error) or the coroutine is cancelled. Returns the last known
 * status; each fresh answer is handed to [onProgress] so the bar stays live while it settles.
 */
private suspend fun awaitMachineSettled(
    machine: String,
    apiKey: String,
    initial: MachineStatus,
    onProgress: (MachineStatus) -> Unit
): MachineStatus {
    val transitional = setOf("starting", "resuming", "suspending", "stopping", "pending")
    var current = initial
    var rounds = 0
    while (current.state.lowercase() in transitional && rounds < 20 && currentCoroutineContext().isActive) {
        delay(1_500L)
        rounds++
        val next = runCatching {
            withContext(Dispatchers.IO) { CloudDesktopServer.fetchMachineStatus(machine, apiKey) }
        }.getOrNull() ?: continue
        current = next
        onProgress(next)
    }
    return current
}

/**
 * Compact InstaBox status card of the Cloud tab: the saved machine's name and live state (Running
 * with ticking uptime / session cap and a thin progress bar, Suspended, or Cooling down with a live
 * countdown), with a one-tap Sleep pill while running and a Wake pill while suspended (disabled
 * until an active cooldown expires). All network work runs on Dispatchers.IO.
 *
 * One card per box: only the [active] box owns the shared cooldown scope, the others read their own
 * host's deadline, stay [compact] and are selected by tapping ([onSelect]). A box without a machine
 * or key still gets a card: it reads "Not configured" and offers [onOpenSettings].
 */
@Composable
private fun InstaBoxStatusBar(
    machine: String,
    hostKey: String,
    apiKey: String?,
    scope: kotlinx.coroutines.CoroutineScope,
    active: Boolean = true,
    compact: Boolean = false,
    title: String = machine,
    onSelect: (() -> Unit)? = null,
    onOpenSettings: (() -> Unit)? = null,
    onMachineStateChanged: (String?) -> Unit = {},
    onWakeComplete: () -> Unit = {},
    onOpenCloudDesktop: (() -> Unit)? = null
) {
    val key = apiKey?.takeIf { it.isNotBlank() }
    // a box with no machine or no key still gets a card: it just offers Cloud settings instead
    val configured = machine.isNotBlank() && key != null
    var status by remember(machine) { mutableStateOf<MachineStatus?>(null) }
    var error by remember(machine) { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scopedCooldownMs by CloudCooldownTracker.cooldownUntilMs.collectAsState()
    // the bar's own copy of the deadline too: a fetched machine status can carry one directly
    var localCooldownMs by remember(machine) { mutableStateOf<Long?>(null) }
    // a card that is not the tracker's scope cannot use its shared flow: keep this host's deadline here
    var hostCooldownMs by remember(hostKey) { mutableStateOf<Long?>(null) }
    // every read path uses the same effective deadline: the card's own key plus the shared bare-host
    // fallback (a host with several boxes), so the Wake pill never disagrees with the relay
    val effectiveCooldownMs = if (active) {
        listOfNotNull(scopedCooldownMs, localCooldownMs, CloudCooldownTracker.effectiveDeadlineMs(hostKey))
            .maxOrNull()
    } else {
        listOfNotNull(localCooldownMs, hostCooldownMs).maxOrNull()
    }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    var refreshToken by remember { mutableStateOf(0) }

    fun applyStatus(fetched: MachineStatus) {
        val ms = fetched.cooldownUntil?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() }
        // recorded under this box's own host key (machine + dsh URL), never another box's
        CloudCooldownTracker.recordUntilIso(fetched.cooldownUntil, hostKey)
        localCooldownMs = ms
        status = fetched
        onMachineStateChanged(fetched.state.lowercase())
    }

    // only the active card owns the tracker's scope: a non-active card switching it would break the
    // active box's countdown
    LaunchedEffect(active, hostKey) {
        if (active) CloudCooldownTracker.switchScope(hostKey)
    }
    // a host/box switch drops that box's stale status and cooldown copy
    LaunchedEffect(hostKey, machine) {
        localCooldownMs = null
        hostCooldownMs = null
        error = null
        status = null
        onMachineStateChanged(null)
    }
    // a card that becomes active republishes the state it already knows, without a refetch
    LaunchedEffect(active) {
        if (active) onMachineStateChanged(status?.state?.lowercase())
    }
    // fetch on open, and refresh after Sleep/Wake or a cooldown expiry; the cooldown of the answer is recorded too
    LaunchedEffect(hostKey, machine, refreshToken) {
        if (!configured) return@LaunchedEffect
        val k = key ?: return@LaunchedEffect
        error = null
        try {
            val fetched = withContext(Dispatchers.IO) { CloudDesktopServer.fetchMachineStatus(machine, k) }
            applyStatus(fetched)
        } catch (e: Exception) {
            error = e.message ?: "InstaBox unreachable"
        }
    }
    // non-active cards have no shared flow: re-read their host's per-host deadline on each tick
    LaunchedEffect(active, hostKey, now, localCooldownMs) {
        if (active) return@LaunchedEffect
        val left = CloudCooldownTracker.remainingMs(hostKey)
        hostCooldownMs = if (left > 0L) System.currentTimeMillis() + left else null
    }
    // a cooldown shown in the bar must flip back to the live state when it expires, so tick while one is active
    LaunchedEffect(effectiveCooldownMs) {
        now = System.currentTimeMillis()
        val until = effectiveCooldownMs ?: return@LaunchedEffect
        val left = until - System.currentTimeMillis()
        if (left > 0L) {
            delay(left + 250L)
            now = System.currentTimeMillis()
            refreshToken++
        }
    }
    // live ticking while a cooldown countdown or a running uptime is on screen (every second for the
    // countdown's minute roll-over, 30 s for uptime is plenty; cheap either way)
    val state = status?.state?.lowercase()
    val cooldownLeftMs = effectiveCooldownMs?.let { (it - now).coerceAtLeast(0L) } ?: 0L
    val cooling = cooldownLeftMs > 0L
    LaunchedEffect(cooling, state == "running") {
        if (!cooling && state != "running") return@LaunchedEffect
        while (currentCoroutineContext().isActive) {
            delay(if (cooling) 15_000L else 30_000L)
            now = System.currentTimeMillis()
        }
    }
    val coolingLabel = effectiveCooldownMs?.takeIf { cooling }?.let { until ->
        java.time.Instant.ofEpochMilli(until).atZone(java.time.ZoneId.systemDefault())
            .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
    }
    val cooldownLeftLabel = if (cooling) {
        val mins = ((cooldownLeftMs + 59_999L) / 60_000L)
        "${mins}m left"
    } else null
    // running uptime since runStartedAt (ISO-8601 UTC) and the session cap (maxRunMinutes)
    val runStartMs = status?.runStartedAt?.let { iso ->
        runCatching { java.time.Instant.parse(iso).toEpochMilli() }
            .recoverCatching { java.time.OffsetDateTime.parse(iso).toInstant().toEpochMilli() }
            .getOrNull()
    }
    val capMinutes = status?.maxRunMinutes?.takeIf { it > 0 }
    val elapsedMs = if (state == "running" && runStartMs != null) (now - runStartMs).coerceAtLeast(0L) else 0L
    val elapsedMinutes = elapsedMs / 60_000L
    fun formatMinutes(total: Long): String =
        if (total >= 60) "${total / 60}h${(total % 60).toString().padStart(2, '0')}" else "${total}m"
    val usageFraction = if (capMinutes != null) (elapsedMs.toFloat() / (capMinutes * 60_000f)).coerceIn(0f, 1f) else 0f
    val capWarn = capMinutes != null && usageFraction >= 0.8f
    val stateColor = when {
        cooling -> Color(0xFFF59E0B)
        state == "running" && capWarn -> Color(0xFFF59E0B)
        state == "running" -> ai.antigem.theme.AppColors.success
        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
    }
    val stateLabel = when {
        !configured -> "Not configured"
        cooling -> "Cooling down · ${cooldownLeftLabel ?: "0m left"}${coolingLabel?.let { " · until $it" } ?: ""}"
        state == "running" && capMinutes != null ->
            "Running · ${formatMinutes(elapsedMinutes)} / ${formatMinutes(capMinutes.toLong())}"
        state == "running" -> "Running"
        state == "suspended" -> "Suspended"
        state != null && state.isNotBlank() -> state.replaceFirstChar { it.uppercase() }
        error != null -> error!!
        else -> "Checking…"
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (active) 0.45f else 0.30f),
        border = BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outline.copy(alpha = if (active) 0.16f else 0.10f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = if (compact) 2.dp else 4.dp)
            .then(if (onSelect != null) Modifier.clickable(role = Role.Button) { onSelect() } else Modifier)
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = if (compact) 6.dp else 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Memory, null, tint = Color(0xFF38BDF8).copy(alpha = 0.9f), modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        title.ifBlank { "Unconfigured box" },
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(6.dp).clip(CircleShape).background(stateColor))
                        Spacer(Modifier.width(5.dp))
                        Text(
                            stateLabel,
                            fontSize = 11.sp,
                            color = if (error != null && status == null && !cooling) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (busy) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Color(0xFF38BDF8))
                    Spacer(Modifier.width(8.dp))
                }
                when {
                    !configured -> {
                        if (onOpenSettings != null) AgentActionPill(
                            text = "Set up",
                            color = Color(0xFF38BDF8),
                            onClick = { onOpenSettings?.invoke() },
                            spokenLabel = "Open Cloud settings"
                        )
                    }
                    state == "suspended" -> AgentActionPill(
                        text = "Wake",
                        color = if (cooling) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f) else ai.antigem.theme.AppColors.success,
                        onClick = {
                            if (!cooling && !busy && key != null) {
                                busy = true
                                error = null
                                scope.launch {
                                    val k = key ?: return@launch
                                    val result = runCatching {
                                        withContext(Dispatchers.IO) { CloudDesktopServer.resumeMachine(machine, k) }
                                    }
                                    result.onSuccess { fresh ->
                                        applyStatus(fresh)
                                        // a transitional state (starting/resuming/pending) settles asynchronously:
                                        // poll until it reaches a steady state before offering Sleep again
                                        val settled = awaitMachineSettled(machine, k, fresh) { applyStatus(it) }
                                        applyStatus(settled)
                                        if (settled.state.lowercase() == "running") onWakeComplete()
                                    }.onFailure { error = it.message ?: "Could not wake the machine" }
                                    busy = false
                                }
                            }
                        },
                        spokenLabel = "Wake $machine"
                    )
                    state == "running" -> AgentActionPill(
                        text = "Sleep",
                        // Sleep is the quiet/destructive action: amber, distinct from the green Wake pill
                        color = Color(0xFFF59E0B),
                        onClick = {
                            if (!busy && key != null) {
                                busy = true
                                error = null
                                scope.launch {
                                    val k = key ?: return@launch
                                    val result = runCatching {
                                        withContext(Dispatchers.IO) { CloudDesktopServer.suspendMachine(machine, k) }
                                    }
                                    result.onSuccess { fresh ->
                                        applyStatus(fresh)
                                        applyStatus(awaitMachineSettled(machine, k, fresh) { applyStatus(it) })
                                    }.onFailure { error = it.message ?: "Could not sleep the machine" }
                                    busy = false
                                }
                            }
                        },
                        spokenLabel = "Sleep $machine"
                    )
                }
                if (configured && onOpenCloudDesktop != null) {
                    // one tap from the card to the desktop itself, next to the Wake/Sleep pill
                    Spacer(Modifier.width(6.dp))
                    Box(
                        Modifier.size(30.dp).clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF38BDF8).copy(alpha = 0.14f))
                            .clickable(role = Role.Button) { onOpenCloudDesktop() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Outlined.DesktopWindows,
                            contentDescription = "Open Cloud Desktop",
                            tint = Color(0xFF38BDF8),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
            // the hardware spec InstaBox reports (vCPU, RAM, persistent disk, template)
            val specText = listOfNotNull(
                status?.vcpus?.let { "$it vCPU" },
                status?.memMiB?.let { mib ->
                    if (mib % 1024 == 0) "${mib / 1024} GiB"
                    else String.format(java.util.Locale.US, "%.1f GiB", mib / 1024f)
                },
                status?.persistentDiskGiB?.let { "$it GiB disk" },
                status?.templateId
            ).joinToString(" · ")
            if (!compact && specText.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    specText,
                    fontSize = 10.5.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (!compact && status?.storageSynced == false) {
                Text(
                    "Disk syncing…",
                    fontSize = 10.5.sp,
                    color = Color(0xFFF59E0B),
                    maxLines = 1
                )
            }
            // thin session-cap bar while running and a cap is known
            if (!compact && state == "running" && capMinutes != null) {
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { usageFraction },
                    modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)),
                    color = if (capWarn) Color(0xFFF59E0B) else ai.antigem.theme.AppColors.success,
                    trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f),
                    drawStopIndicator = {}
                )
            }
            if (!compact && error != null && status != null) {
                Text(
                    error!!,
                    fontSize = 10.5.sp,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
        }
    }
}

/**
 * Compact Phone-tab status card: whether the local bridge is up, plus the device's live memory use
 * (RAM · free / total) read from ActivityManager on open.
 */
@Composable
private fun PhoneStatusHeader() {
    val context = LocalContext.current
    val serverStatus by LocalServerManager.status.collectAsState()
    val active = serverStatus is LocalServerStatus.Running || serverStatus is LocalServerStatus.Starting
    val (freeText, totalText, usedFraction) = remember(serverStatus) {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val mi = ActivityManager.MemoryInfo()
        runCatching { am?.getMemoryInfo(mi) }.getOrNull()
        val total = mi.totalMem
        val avail = mi.availMem
        if (total > 0L) {
            fun gb(v: Long) = String.format(java.util.Locale.US, "%.1f", v / 1_073_741_824.0)
            Triple(gb(avail), gb(total), ((total - avail).toFloat() / total).coerceIn(0f, 1f))
        } else Triple("–", "–", 0f)
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.16f)),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Smartphone, null, tint = Color(0xFF38BDF8).copy(alpha = 0.9f), modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(8.dp))
                Box(Modifier.size(6.dp).clip(CircleShape).background(
                    if (active) ai.antigem.theme.AppColors.success else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
                ))
                Spacer(Modifier.width(6.dp))
                Text(
                    if (active) "Bridge active" else "Bridge offline",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    "RAM · $freeText / $totalText GB free",
                    fontSize = 10.5.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                    maxLines = 1
                )
            }
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { usedFraction },
                modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)),
                color = if (usedFraction >= 0.85f) Color(0xFFF59E0B) else Color(0xFF38BDF8),
                trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f),
                drawStopIndicator = {}
            )
        }
    }
}

/** Compact single-row Cloud auto-connect toggle: pauses background relay/status pings when off. */
@Composable
private fun CloudAutoConnectRow(prefs: DshPreferences, context: Context) {
    val enabled by prefs.autoConnectCloud.collectAsState()
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Switch) {
                prefs.setAutoConnectCloud(!enabled)
                ai.antigem.data.agent.dsh.DshMcpRelayClient.syncConfig(context)
            }
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text("Auto-connect Cloud", fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurface)
            Text(
                "Pause background pings when off",
                fontSize = 10.5.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = enabled, onCheckedChange = null, modifier = Modifier.height(30.dp))
    }
}

@Composable
private fun PhoneCloudTabs(cloudSelected: Boolean, onSelect: (Boolean) -> Unit) {
    val primary = MaterialTheme.colorScheme.primary
    val unselected = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
    Surface(
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.7f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            Modifier.padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PhoneCloudTabSegment(
                selected = !cloudSelected,
                label = L.chat.remoteTarget.phone,
                icon = Icons.Outlined.Smartphone,
                iconTint = if (!cloudSelected) primary else unselected,
                labelColor = if (!cloudSelected) primary else unselected,
                onClick = { onSelect(false) },
                modifier = Modifier.weight(1f)
            )
            PhoneCloudTabSegment(
                selected = cloudSelected,
                label = L.chat.remoteTarget.cloud,
                icon = Icons.Filled.Cloud,
                // the cloud glyph itself is sky-blue in every state, like the new-chat switcher
                iconTint = if (cloudSelected) Color(0xFF38BDF8) else Color(0xFF38BDF8).copy(alpha = 0.72f),
                labelColor = if (cloudSelected) primary else unselected,
                onClick = { onSelect(true) },
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun PhoneCloudTabSegment(
    selected: Boolean,
    label: String,
    icon: ImageVector,
    iconTint: Color,
    labelColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f) else Color.Transparent,
        border = if (selected) BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)) else null,
        modifier = modifier.selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(15.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                label,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = labelColor,
                maxLines = 1
            )
        }
    }
}

/**
 * Codex sign-in dialog bound to one exact backend (the Phone or the Cloud one that was tapped): shows the
 * verification link/code from its `login` flow, opens the sign-in page, and closes itself once its
 * `account` lands. Cancelling or dismissing cancels a login still in progress.
 */
@Composable
private fun CodexSignInDialog(
    backend: ai.antigem.data.agent.codex.CodexChatBackend,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val login by backend.login.collectAsState()
    val loginError by backend.loginError.collectAsState()
    val account by backend.account.collectAsState()
    val status by backend.status.collectAsState()
    val accent = AgentKind.CODEX.accent()
    var copied by remember { mutableStateOf(false) }
    var startTimedOut by remember { mutableStateOf(false) }
    var sawLogin by remember(backend) { mutableStateOf(false) }
    var failedAfterLogin by remember(backend) { mutableStateOf(false) }

    fun dismiss() {
        // unconditional: cancelLogin also drops a startLogin response still in flight (backend generation guard)
        backend.cancelLogin()
        onClose()
    }

    // signed in: the account lands and the dialog closes itself
    LaunchedEffect(account) { if (account != null) onClose() }
    LaunchedEffect(login) { if (login != null) sawLogin = true }
    // Failure is explicit now: the backend sets loginError on failure/expiry. A login that merely
    // cleared gets a short grace for the account refresh to land before it counts as failed, so a
    // successful sign-in never flashes Failed while its account is still being read.
    LaunchedEffect(sawLogin, login, account, loginError) {
        if (loginError != null) {
            failedAfterLogin = true
        } else if (sawLogin && login == null && account == null) {
            delay(3_000)
            if (login == null && account == null && loginError == null) failedAfterLogin = true
        }
    }
    // the sign-in never started (the backend already toasted the failure): show Failed instead of spinning
    LaunchedEffect(backend) {
        withTimeoutOrNull(15_000L) { backend.login.first { it != null } }
        if (backend.login.value == null && backend.account.value == null) startTimedOut = true
    }

    AlertDialog(
        onDismissRequest = { dismiss() },
        title = { Text(L.codex.settings.signInWithChatgpt) },
        text = {
            Column {
                val l = login
                if (l == null) {
                    if (startTimedOut || failedAfterLogin) {
                        Text(
                            loginError?.takeIf { it.isNotBlank() }
                                ?: status?.error?.takeIf { it.isNotBlank() } ?: L.common.failed,
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = accent)
                            Spacer(Modifier.width(10.dp))
                            Text(
                                L.agents.agentStatusUi.signingIn,
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                            )
                        }
                    }
                } else {
                    val code = l.code
                    if (code != null) {
                        Text(L.codex.settings.openTheLinkSignInWith, fontSize = 12.5.sp, lineHeight = 17.sp)
                        SelectionContainer {
                            Text(
                                code, fontSize = 26.sp, fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace, color = accent,
                                modifier = Modifier.padding(vertical = 8.dp)
                            )
                        }
                        TextButton(onClick = {
                            (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
                                ?.setPrimaryClip(ClipData.newPlainText("Codex", code))
                            copied = true
                        }) { Text(if (copied) L.common.copied else L.common.copy) }
                    } else {
                        Text(L.codex.settings.finishSigningInInYourBrowser, fontSize = 12.5.sp, lineHeight = 17.sp)
                    }
                    Spacer(Modifier.height(10.dp))
                    androidx.compose.material3.Button(
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, android.net.Uri.parse(l.url))
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                            containerColor = accent, contentColor = Color.White
                        )
                    ) { Text(L.codex.settings.openSignInPage) }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        l.url, fontSize = 10.5.sp, fontFamily = FontFamily.Monospace, maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = { dismiss() }) { Text(L.common.cancel) }
        }
    )
}

/**
 * Starts one local (on-phone) harness uniformly, whatever state the local server is in: starts the server
 * first when it is not running, restarts it when the bridge was launched with this harness auto-start-off
 * (DISABLED), and clears the harness's persistent stopped-by-user latch once the bridge answers fresh.
 * DSH is remote and never touches [LocalServerManager].
 */
fun startLocalHarness(context: Context, viewModel: ChatViewModel, agent: AgentKind) {
    if (agent == AgentKind.DSH) {
        viewModel.dshBackend.restartServer()
        return
    }
    if (agent == AgentKind.LOCAL) return
    val status = LocalServerManager.status.value
    val running = status is LocalServerStatus.Running
    val starting = status is LocalServerStatus.Starting
    if (!running) {
        if (!starting) LocalServerManager.startServer(context)
        viewModel.viewModelScope.launch {
            withTimeoutOrNull(20_000L) {
                LocalServerManager.status.first { it is LocalServerStatus.Running }
            }
            unlatchLocalHarness(viewModel, agent)
        }
        return
    }
    val disabledByFlags = (agent == AgentKind.OPENCODE &&
        viewModel.openCodeBackend.state.value == OpenCodeState.DISABLED) ||
        (agent == AgentKind.CODEX && viewModel.codexBackend.state.value == CodexState.DISABLED) ||
        (agent == AgentKind.CLAUDE && viewModel.claudeAccount.state.value == ClaudeStatus.BRIDGE_OUTDATED) ||
        // the running bridge has no fx route (an older build): restart it before starting fx
        (agent == AgentKind.FX && viewModel.fxBackend.state.value == FxState.OUTDATED)
    if (disabledByFlags) {
        // The bridge was launched without this harness (auto-start selection), or is too old for Claude:
        // a restart brings it back. Await the restart itself first — checking status for Running right
        // after a fire-and-forget restart would match the still-Running previous bridge.
        viewModel.viewModelScope.launch {
            runCatching { LocalServerManager.restartServerAndWait(context) }
            withTimeoutOrNull(20_000L) {
                LocalServerManager.status.first { it is LocalServerStatus.Running }
            }
            unlatchLocalHarness(viewModel, agent)
        }
    } else {
        startLocalHarnessDirect(viewModel, agent)
    }
}

/** Starts/unlatches one local harness directly, assuming the bridge is already answering. */
private fun startLocalHarnessDirect(viewModel: ChatViewModel, agent: AgentKind) {
    when (agent) {
        AgentKind.AGY -> BridgeInfo.controlHub("start")
        AgentKind.CLAUDE -> viewModel.claudeAccount.startServer()
        AgentKind.OPENCODE -> viewModel.openCodeBackend.restartServer()
        AgentKind.CODEX -> viewModel.codexBackend.restartServer()
        AgentKind.DSH -> viewModel.dshBackend.restartServer()
        AgentKind.FX -> viewModel.fxBackend.start(explicit = true)
        AgentKind.LOCAL -> Unit
    }
}

/**
 * Clears one local harness's stopped-by-user latch from its fresh bridge response (falling back to the
 * cached status only when the bridge never answered within the poll deadline).
 */
private suspend fun unlatchLocalHarness(viewModel: ChatViewModel, agent: AgentKind) {
    when (agent) {
        AgentKind.AGY -> {
            // hubStatus is cached and can lag a fresh bridge: wait until the bridge connection itself
            // is up, then decide from the freshest hub state (this path only runs on an explicit start,
            // so a hub that is not online yet gets the start too)
            withTimeoutOrNull(15_000L) {
                AgyBridgeService.instance.systemConnectionState.first { it is SystemConnectionState.Connected }
            }
            val hub = viewModel.hubStatus.value
            if (hub.stoppedByUser || hub.status != "online") BridgeInfo.controlHub("start")
        }
        AgentKind.CLAUDE -> if ((freshClaudeStoppedByUser() ?: viewModel.claudeAccount.status.value?.stopped_by_user) == true) {
            viewModel.claudeAccount.startServer()
        }
        AgentKind.OPENCODE -> if ((freshOpenCodeStoppedByUser(viewModel) ?: viewModel.openCodeBackend.status.value?.stopped_by_user) == true) {
            viewModel.openCodeBackend.restartServer()
        }
        AgentKind.CODEX -> if ((freshCodexStoppedByUser(viewModel) ?: viewModel.codexBackend.status.value?.stopped_by_user) == true) {
            viewModel.codexBackend.restartServer()
        }
        AgentKind.DSH, AgentKind.LOCAL -> Unit
        AgentKind.FX -> viewModel.fxBackend.start(explicit = true)
    }
}

/**
 * Polls Claude's status with a direct suspend fetch until the bridge answers fresh, at most ~20 s, and
 * returns whether that fresh response says Claude is stopped by the user. Null when the bridge never
 * answered in time. A throwaway [ClaudeBridgeClient] is used on purpose: the account manager's
 * `refreshStatus()` is fire-and-forget (re-issuing it cancels the previous request, and its StateFlow
 * can still hold the pre-restart value), while this awaited call is the response itself.
 */
private suspend fun freshClaudeStoppedByUser(): Boolean? = withTimeoutOrNull(20_000L) {
    var result: Boolean? = null
    val client = ClaudeBridgeClient()
    while (result == null) {
        val st = client.status().getOrNull()
        if (st != null) {
            result = st.stopped_by_user
        } else {
            delay(400)
        }
    }
    result
}

/**
 * Polls OpenCode's status until the bridge answers fresh (a completed refresh in any state but OFFLINE or
 * CHECKING), at most ~20 s, and returns whether that fresh response says OpenCode is stopped by the user.
 * Null when the bridge never answered in time.
 */
private suspend fun freshOpenCodeStoppedByUser(vm: ChatViewModel): Boolean? = withTimeoutOrNull(20_000L) {
    var result: Boolean? = null
    while (result == null) {
        runCatching { vm.openCodeBackend.refreshStatus() }
        val state = vm.openCodeBackend.state.value
        if (state != OpenCodeState.OFFLINE && state != OpenCodeState.CHECKING) {
            result = vm.openCodeBackend.status.value?.stopped_by_user == true
        } else {
            delay(400)
        }
    }
    result
}

/** Codex counterpart of [freshOpenCodeStoppedByUser]. */
private suspend fun freshCodexStoppedByUser(vm: ChatViewModel): Boolean? = withTimeoutOrNull(20_000L) {
    var result: Boolean? = null
    while (result == null) {
        runCatching { vm.codexBackend.refreshStatus() }
        val state = vm.codexBackend.state.value
        if (state != CodexState.OFFLINE && state != CodexState.CHECKING) {
            result = vm.codexBackend.status.value?.stopped_by_user == true
        } else {
            delay(400)
        }
    }
    result
}

/**
 * Collapsible "Start on launch" section of the agents menu: the auto-start master toggle (off = open Kirino
 * without starting any local harness; manual Start still works) and, while it is on, one toggle per enabled
 * local harness. The header pill summarises the selection: Off (manual), All, or N of M.
 */
@Composable
private fun StartupOnLaunchSection(agentPrefs: AgentPreferences) {
    val master by agentPrefs.autoStartOnLaunch.collectAsState()
    val autoSet by agentPrefs.autoStartHarnesses.collectAsState()
    val enabled by agentPrefs.enabled.collectAsState()
    var expanded by remember { mutableStateOf(false) }
    val enabledLocal = AgentPreferences.LOCAL_LAUNCH_HARNESSES.filter { it in enabled }
    val autoLocal = enabledLocal.filter { it in autoSet }
    val summary = when {
        !master || autoLocal.isEmpty() -> L.agents.agentStatusUi.startOnLaunchOff
        autoLocal.size == enabledLocal.size -> L.agents.agentStatusUi.startOnLaunchAll
        else -> L.agents.agentStatusUi.startOnLaunchCount(autoLocal.size, enabledLocal.size)
    }
    val summaryOn = master && autoLocal.isNotEmpty()

    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button) { expanded = !expanded }
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Outlined.PowerSettingsNew, null, tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f), modifier = Modifier.size(17.dp))
        Spacer(Modifier.width(10.dp))
        Text(
            L.agents.agentStatusUi.startOnLaunch,
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = if (summaryOn) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
            else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
        ) {
            Text(
                summary,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (summaryOn) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
            )
        }
        Spacer(Modifier.width(6.dp))
        Icon(
            if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
            contentDescription = if (expanded) L.common.collapse else L.common.expand,
            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f),
            modifier = Modifier.size(18.dp)
        )
    }

    if (expanded) {
        Column(Modifier.padding(horizontal = 14.dp)) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(role = Role.Switch) { agentPrefs.setAutoStartOnLaunch(!master) }
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        L.agents.agentStatusUi.autoStartHarnessesWhenOpening,
                        fontSize = 12.5.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        L.agents.agentStatusUi.autoStartOffNote,
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
                Spacer(Modifier.width(10.dp))
                Switch(checked = master, onCheckedChange = null)
            }
            if (master) {
                if (enabledLocal.isEmpty()) {
                    Text(
                        L.agents.agentStatusUi.noEnabledLocalHarness,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
                    )
                }
                enabledLocal.forEach { kind ->
                    val on = kind in autoSet
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(role = Role.Switch) { agentPrefs.setAutoStartHarness(kind, !on) }
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            kind.label(),
                            fontSize = 12.5.sp,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(10.dp))
                        Switch(checked = on, onCheckedChange = null)
                    }
                }
            }
        }
    }
}

/**
 * Harness updates inside the agents menu: a check row with a gear for the harness selection, then the per-harness
 * results. The results are bounded and scrollable so the menu never overflows a small screen.
 */
@Composable
private fun HarnessUpdateSection(viewModel: ChatViewModel) {
    val context = LocalContext.current
    val selected by HarnessUpdateManager.selectedHarnesses.collectAsState()
    val items by HarnessUpdateManager.items.collectAsState()
    var showSelector by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { HarnessUpdateManager.init(context) }

    val kinds = HarnessUpdateManager.HARNESSES
    val checking = kinds.any { items[it]?.status == HarnessUpdateManager.Status.CHECKING }
    val shown = kinds.mapNotNull { kind ->
        items[kind]?.takeIf { kind in selected && it.status != HarnessUpdateManager.Status.IDLE }?.let { kind to it }
    }
    val available = shown.count { it.second.status == HarnessUpdateManager.Status.UPDATE_AVAILABLE }

    Row(
        Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            Modifier.weight(1f).heightIn(min = 40.dp).clip(RoundedCornerShape(10.dp))
                .clickable(role = Role.Button) { HarnessUpdateManager.checkForUpdates(context, viewModel) }
                .padding(horizontal = 6.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (checking) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            else Icon(Icons.Outlined.Refresh, null, tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f), modifier = Modifier.size(17.dp))
            Spacer(Modifier.width(10.dp))
            Text(
                if (checking) L.common.checking else L.common.checkForUpdates,
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        IconButton(onClick = { showSelector = !showSelector }, modifier = Modifier.size(40.dp)) {
            Icon(
                Icons.Outlined.Settings,
                contentDescription = L.agents.agentStatusUi.chooseHarnesses,
                tint = if (showSelector) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                modifier = Modifier.size(18.dp)
            )
        }
    }

    if (showSelector) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 2.dp)) {
            kinds.forEach { kind ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp))
                        .toggleable(
                            value = kind in selected,
                            role = Role.Checkbox,
                            onValueChange = { HarnessUpdateManager.toggleHarness(context, kind) }
                        )
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    HarnessCheck(kind in selected)
                    Spacer(Modifier.width(9.dp))
                    Text(kind.label(), fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurface)
                }
            }
            if (selected.isEmpty()) {
                Text(
                    L.agents.agentStatusUi.noHarnessSelected,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                )
            }
        }
    }

    if (shown.isNotEmpty()) {
        Column(Modifier.padding(horizontal = 14.dp)) {
            if (available >= 2) {
                TextButton(
                    onClick = { HarnessUpdateManager.updateAllAvailable(context, viewModel) },
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                ) { Text(L.agents.agentStatusUi.updateAll, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
            }
            Column(Modifier.fillMaxWidth().heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
                shown.forEach { (kind, item) -> HarnessUpdateRow(kind, item, viewModel, context) }
            }
        }
    }
}

/** Compact checkbox of the harness selector (the whole row toggles, so it draws only). */
@Composable
private fun HarnessCheck(checked: Boolean) {
    val outline = if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f)
    Box(
        Modifier.size(16.dp).clip(RoundedCornerShape(4.dp))
            .background(if (checked) MaterialTheme.colorScheme.primary else Color.Transparent)
            .border(1.dp, outline, RoundedCornerShape(4.dp)),
        contentAlignment = Alignment.Center
    ) {
        if (checked) Icon(Icons.Filled.Check, null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(12.dp))
    }
}

/** One checked harness: its name, the version comparison and what can be done. */
@Composable
private fun HarnessUpdateRow(
    kind: AgentKind,
    item: HarnessUpdateManager.HarnessUpdateItem,
    viewModel: ChatViewModel,
    context: android.content.Context
) {
    val muted = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
    Column(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                kind.label(),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(6.dp))
            when (item.status) {
                HarnessUpdateManager.Status.CHECKING -> {
                    CircularProgressIndicator(Modifier.size(13.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(6.dp))
                    Text(L.common.checking, fontSize = 10.5.sp, color = muted)
                }
                HarnessUpdateManager.Status.UPDATE_AVAILABLE -> {
                    VersionText(listOfNotNull(item.installedVersion, item.latestVersion).joinToString(" → "))
                    Spacer(Modifier.width(6.dp))
                    UpdatePill { HarnessUpdateManager.updateHarness(context, viewModel, kind) }
                }
                HarnessUpdateManager.Status.UP_TO_DATE -> {
                    VersionText(item.installedVersion ?: "")
                    Spacer(Modifier.width(6.dp))
                    Text(L.agents.agentStatusUi.upToDate, fontSize = 10.5.sp, color = muted)
                }
                HarnessUpdateManager.Status.CHECK_ONLY -> {
                    item.installedVersion?.let {
                        VersionText(it)
                        Spacer(Modifier.width(6.dp))
                    }
                    if (item.canUpdate) UpdatePill { HarnessUpdateManager.updateHarness(context, viewModel, kind) }
                }
                HarnessUpdateManager.Status.UPDATING -> {
                    CircularProgressIndicator(Modifier.size(13.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(6.dp))
                    Text(L.agents.agentStatusUi.updating, fontSize = 10.5.sp, color = muted)
                }
                HarnessUpdateManager.Status.UPDATED -> {
                    VersionText(item.installedVersion ?: item.latestVersion ?: "")
                    Spacer(Modifier.width(6.dp))
                    Text(L.agents.agentStatusUi.updated, fontSize = 10.5.sp, color = ai.antigem.theme.AppColors.success)
                }
                HarnessUpdateManager.Status.NOT_INSTALLED -> Text(L.common.notInstalled, fontSize = 10.5.sp, color = muted)
                HarnessUpdateManager.Status.ERROR -> TextButton(
                    onClick = {
                        if (item.installedVersion != null) HarnessUpdateManager.updateHarness(context, viewModel, kind)
                        else HarnessUpdateManager.checkForUpdates(context, viewModel)
                    },
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                ) { Text(L.common.retry, fontSize = 10.5.sp) }
                HarnessUpdateManager.Status.IDLE -> Unit
            }
        }
        item.message
            ?.takeIf { item.status == HarnessUpdateManager.Status.CHECK_ONLY || item.status == HarnessUpdateManager.Status.ERROR }
            ?.let {
                Text(
                    it,
                    fontSize = 10.sp,
                    lineHeight = 13.sp,
                    color = if (item.status == HarnessUpdateManager.Status.ERROR) MaterialTheme.colorScheme.error else muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 1.dp)
                )
            }
    }
}

@Composable
private fun VersionText(text: String) {
    Text(
        text,
        fontSize = 10.5.sp,
        fontFamily = FontFamily.Monospace,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
private fun UpdatePill(onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
    ) {
        Text(
            L.common.update,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

/** Centered prompt for an agent that is not ready (empty chat screen). */
@Composable
fun AgentSetupPrompt(
    agent: AgentKind,
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    statusColor: Color? = null,
    actionLabel: String? = null,
    onAction: () -> Unit = {},
    secondaryLabel: String? = null,
    onSecondary: () -> Unit = {}
) {
    val accent = agent.accent()
    Column(
        modifier.fillMaxWidth().padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        AgentMark(agent, size = 60.dp, statusColor = statusColor)
        Spacer(Modifier.height(16.dp))
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            // read out when it changes (starting -> signed out -> ready)
            modifier = Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite }
        )
        Spacer(Modifier.height(8.dp))
        Text(
            message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            lineHeight = 20.sp
        )
        if (actionLabel != null) {
            Spacer(Modifier.height(20.dp))
            androidx.compose.material3.Button(
                onClick = onAction,
                shape = RoundedCornerShape(12.dp),
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color.White),
                contentPadding = PaddingValues(horizontal = 24.dp, vertical = 10.dp)
            ) { Text(actionLabel, fontSize = 14.sp, fontWeight = FontWeight.Medium) }
        }
        if (secondaryLabel != null) {
            androidx.compose.material3.TextButton(onClick = onSecondary) {
                Text(secondaryLabel, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f))
            }
        }
    }
}
