package ai.antigem.ui.agents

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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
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
import ai.antigem.data.agent.claude.ClaudeBridgeClient
import ai.antigem.data.agent.claude.ClaudeCliStatus
import ai.antigem.data.agent.claude.ClaudeStatus
import ai.antigem.data.agent.opencode.OpenCodeState
import ai.antigem.data.agent.codex.CodexState
import ai.antigem.data.agents.HarnessUpdateManager
import ai.antigem.data.local.LocalServerManager
import ai.antigem.data.local.LocalServerStatus
import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.data.remote.AgyHubClient
import ai.antigem.data.remote.SystemConnectionState
import ai.antigem.data.remote.SystemStatus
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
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
            Modifier.size(size).clip(CircleShape).background(accent.copy(alpha = 0.14f))
                .border(if (compact) 0.8.dp else 1.dp, accent.copy(alpha = 0.45f), CircleShape)
                .clearAndSetSemantics { },
            contentAlignment = Alignment.Center
        ) {
            AgentGlyph(agent, accent, if (compact) size * 0.64f else size * 0.58f)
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
 * The harness's own vector glyph, drawn on a square canvas of [glyphSize] with every coordinate relative
 * to its centre and the shorter side, so the stroke proportions are identical at any size.
 */
@Composable
private fun AgentGlyph(agent: AgentKind, accent: Color, glyphSize: Dp) {
    val surface = MaterialTheme.colorScheme.surface
    Canvas(Modifier.size(glyphSize)) {
        val u = size.minDimension
        val cx = size.width / 2f
        val cy = size.height / 2f
        val sw = u * 0.09f
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun x(v: Float) = cx + v * u
        fun y(v: Float) = cy + v * u
        when (agent) {
            // Antigravity: a sleek A delta-arch with an orbital arc and its satellite dot over the apex.
            AgentKind.AGY -> {
                val a = Path().apply {
                    moveTo(x(0f), y(-0.40f))
                    lineTo(x(-0.33f), y(0.36f))
                    moveTo(x(0f), y(-0.40f))
                    lineTo(x(0.33f), y(0.36f))
                }
                drawPath(a, accent, style = stroke)
                drawLine(
                    accent, Offset(x(-0.165f), y(0.09f)), Offset(x(0.165f), y(0.09f)),
                    strokeWidth = sw, cap = StrokeCap.Round
                )
                drawArc(
                    accent.copy(alpha = 0.75f), startAngle = 205f, sweepAngle = 135f, useCenter = false,
                    topLeft = Offset(x(-0.42f), y(-0.47f)), size = Size(0.84f * u, 0.94f * u),
                    style = Stroke(width = sw * 0.8f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
                drawCircle(accent, radius = 0.055f * u, center = Offset(x(0.40f), y(-0.17f)))
            }
            // OpenCode: the layered nested-frame mark, a filled square inside an open double frame.
            AgentKind.OPENCODE -> {
                drawRoundRect(
                    accent, topLeft = Offset(x(-0.37f), y(-0.37f)), size = Size(0.74f * u, 0.74f * u),
                    cornerRadius = CornerRadius(0.15f * u, 0.15f * u),
                    style = Stroke(width = sw * 1.1f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
                drawRoundRect(
                    accent, topLeft = Offset(x(-0.16f), y(-0.16f)), size = Size(0.32f * u, 0.32f * u),
                    cornerRadius = CornerRadius(0.07f * u, 0.07f * u)
                )
            }
            // Codex: six interlocking petals rotated around the centre, the hexagonal knot rosette.
            AgentKind.CODEX -> {
                for (i in 0 until 6) {
                    rotate(i * 60f, pivot = Offset(cx, cy)) {
                        drawOval(
                            accent, topLeft = Offset(x(-0.14f), y(-0.45f)), size = Size(0.28f * u, 0.48f * u),
                            style = stroke
                        )
                    }
                }
            }
            // DeepSeek Harness: the whale silhouette, head to the left and the fluked tail to the right.
            AgentKind.DSH -> {
                val whale = Path().apply {
                    moveTo(x(-0.42f), y(0.04f))
                    cubicTo(x(-0.36f), y(-0.26f), x(-0.02f), y(-0.36f), x(0.26f), y(-0.22f))
                    lineTo(x(0.45f), y(-0.36f))
                    lineTo(x(0.34f), y(-0.08f))
                    lineTo(x(0.45f), y(0.12f))
                    cubicTo(x(0.30f), y(0.24f), x(0.05f), y(0.30f), x(-0.18f), y(0.24f))
                    cubicTo(x(-0.32f), y(0.20f), x(-0.42f), y(0.14f), x(-0.42f), y(0.04f))
                    close()
                }
                drawPath(whale, accent)
                val fin = Path().apply {
                    moveTo(x(-0.04f), y(0.22f))
                    lineTo(x(0.08f), y(0.38f))
                    lineTo(x(0.16f), y(0.20f))
                    close()
                }
                drawPath(fin, accent.copy(alpha = 0.8f))
                drawCircle(surface, radius = 0.045f * u, center = Offset(x(-0.25f), y(-0.03f)))
            }
            // Claude Code: the eight-ray sunburst with a solid centre.
            AgentKind.CLAUDE -> {
                for (i in 0 until 8) {
                    val rad = Math.toRadians((i * 45 - 90).toDouble()).toFloat()
                    val c = cos(rad)
                    val s = sin(rad)
                    drawLine(
                        accent,
                        Offset(cx + c * 0.13f * u, cy + s * 0.13f * u),
                        Offset(cx + c * 0.42f * u, cy + s * 0.42f * u),
                        strokeWidth = sw * 1.3f, cap = StrokeCap.Round
                    )
                }
                drawCircle(accent, radius = 0.085f * u, center = Offset(cx, cy))
            }
            // On-device: a smartphone outline with speaker slit and home dot.
            AgentKind.LOCAL -> {
                drawRoundRect(
                    accent, topLeft = Offset(x(-0.20f), y(-0.38f)), size = Size(0.40f * u, 0.76f * u),
                    cornerRadius = CornerRadius(0.09f * u, 0.09f * u), style = stroke
                )
                drawLine(
                    accent, Offset(x(-0.07f), y(-0.26f)), Offset(x(0.07f), y(-0.26f)),
                    strokeWidth = sw * 0.85f, cap = StrokeCap.Round
                )
                drawCircle(accent, radius = 0.04f * u, center = Offset(x(0f), y(0.27f)))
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
    onStopRequest: (AgentStatusEntry) -> Unit = {}
) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        AgentMark(entry.agent, size = 34.dp, statusColor = entry.color)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) { }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(entry.agent.label(), fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                if (entry.agent == AgentKind.DSH) {
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        Icons.Filled.Cloud,
                        contentDescription = L.chat.remoteTarget.cloud,
                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                        modifier = Modifier.size(14.dp)
                    )
                }
                Spacer(Modifier.width(6.dp))
                Text(entry.label, fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = entry.color, maxLines = 1)
            }
            entry.detail?.let {
                Text(
                    it,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        val name = entry.agent.label()
        val start = entry.onStart
        val restart = entry.onRestart
        val stop = entry.onStop
        val action = entry.action
        when {
            // stopped by the user: one Start
            entry.stoppedByUser && start != null -> {
                Spacer(Modifier.width(6.dp))
                AgentControlIcon(Icons.Filled.PlayArrow, entry.agent.accent(), "${L.common.start} $name", start)
            }
            // not ready for another reason (install, sign in, start): its pill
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
            // installed but not running: start it
            restart != null -> {
                Spacer(Modifier.width(6.dp))
                AgentControlIcon(Icons.Filled.PlayArrow, entry.agent.accent(), "${L.common.start} $name", restart)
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
    viewModel: ChatViewModel? = null
) {
    var stopEntry by remember { mutableStateOf<AgentStatusEntry?>(null) }
    var showStopAllConfirm by remember { mutableStateOf(false) }
    val context = LocalContext.current
    // the view model keeps its AgentPreferences private, so this menu reads its own instance of the same prefs
    val agentPrefs = remember(context) { AgentPreferences(context) }
    val enabledAgents by agentPrefs.enabled.collectAsState()
    val serverStatus by LocalServerManager.status.collectAsState()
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
    val runningCount = entries.count { it.running }
    val anyHarnessRunning = entries.any { (it.agent == AgentKind.AGY || it.agent == AgentKind.CLAUDE) && it.running } ||
        viewModel?.openCodeBackend?.status?.value?.running == true ||
        viewModel?.codexBackend?.status?.value?.running == true
    val localHarnessRunning = !serverStoppedOrOffline && (serverRunning || anyHarnessRunning)
    val anyLatched = entries.any {
        (it.agent == AgentKind.AGY || it.agent == AgentKind.CLAUDE) && it.stoppedByUser
    } ||
        viewModel?.claudeAccount?.status?.value?.stopped_by_user == true ||
        viewModel?.openCodeBackend?.status?.value?.stopped_by_user == true ||
        viewModel?.codexBackend?.status?.value?.stopped_by_user == true
    val showStopAllAction = localBulkActions && localHarnessRunning
    val showStartAllAction = localBulkActions && !showStopAllAction && viewModel != null &&
        enabledAgents.any { it in AgentPreferences.LOCAL_LAUNCH_HARNESSES } &&
        (serverStoppedOrOffline || anyLatched || !localHarnessRunning)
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
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 8.dp),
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
                if (entries.isNotEmpty()) {
                    Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)) {
                        Text(
                            "$runningCount/${entries.size}",
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                }
                when {
                    showStopAllAction -> AgentActionPill(
                        text = L.agents.agentStatusUi.stopAll,
                        color = MaterialTheme.colorScheme.error,
                        onClick = {
                            onDismiss()
                            showStopAllConfirm = true
                        },
                        spokenLabel = L.agents.agentStatusUi.stopAll
                    )

                    showStartAllAction -> AgentActionPill(
                        text = L.agents.agentStatusUi.startAll,
                        color = MaterialTheme.colorScheme.primary,
                        onClick = {
                            onDismiss()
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
                                // In the view-model scope, not a composition scope: this outlives the menu
                                // being dismissed (onDismiss above) and keeps polling after it closes.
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
                                }
                            }
                        },
                        spokenLabel = L.agents.agentStatusUi.startAll
                    )
                }
            }
            Column(Modifier.padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                entries.forEach {
                    AgentStatusRow(it, onActionDone = { onDismiss() }, onStopRequest = { e ->
                        onDismiss()
                        stopEntry = e
                    })
                }
            }
            HorizontalDivider(
                Modifier.padding(top = 12.dp),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
            )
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
                            onDismiss()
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
            if (viewModel != null) {
                HorizontalDivider(
                    Modifier.padding(top = 4.dp),
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
                )
                HarnessUpdateSection(viewModel)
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
            Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp))
                .clickable(role = Role.Button) { HarnessUpdateManager.checkForUpdates(context, viewModel) }
                .padding(horizontal = 6.dp, vertical = 10.dp),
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
        IconButton(onClick = { showSelector = !showSelector }, modifier = Modifier.size(48.dp)) {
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
                        .padding(horizontal = 4.dp, vertical = 4.dp),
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
