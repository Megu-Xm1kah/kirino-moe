package ai.antigem.ui.agents

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Login
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SwitchAccount
import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.ui.drawer.FocusDialog as Dialog
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import ai.antigem.data.agent.claude.ClaudeCliStatus
import ai.antigem.data.remote.AgyHubClient
import ai.antigem.domain.model.AgentKind
import ai.antigem.ui.components.accent
import ai.antigem.ui.components.label
import ai.antigem.ui.drawer.parseProfileAvatarModel
import ai.antigem.i18n.L
import ai.antigem.ui.components.LocalTalkBackOn
import ai.antigem.ui.components.a11yMinTouchTarget
import ai.antigem.theme.LocalWindowColors

/**
 * "Sign out of [agentName]?" with Sign out / Cancel, shown before every agent sign-out (a sign-out button can appear right
 * where Check or Sign in was a moment ago, so a quick extra tap must not sign the user out). [account]: the email, if known.
 */
@Composable
fun ConfirmSignOutDialog(agentName: String, account: String?, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(L.agents.accountsUi.signOutOfAgent(agentName)) },
        text = {
            Column {
                account?.takeIf { it.isNotBlank() }?.let {
                    Text(it, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                }
                Text(L.agents.accountsUi.youWillHaveToSignIn(agentName))
            }
        },
        confirmButton = {
            TextButton(onClick = { onDismiss(); onConfirm() }) { Text(L.common.signOut, color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(L.common.cancel) } }
    )
}

/** Account avatar: the profile picture when signed in (the harness mark while it loads), the harness mark otherwise. */
@Composable
private fun AccountAvatar(
    agent: AgentKind,
    entry: AgentStatusEntry,
    pictureUrl: String? = null,
    size: Dp = 26.dp,
    // false when the card already shows a Ready / Stopped badge next to the name
    showStatusDot: Boolean = true,
    // the pill colour behind a stacked avatar: a solid cutout ring so the overlapping neighbour
    // separates cleanly instead of clipping this avatar's glyph (null = no cutout, standalone)
    cutoutColor: Color? = null
) {
    val accent = agent.accent()
    val innerSize = if (cutoutColor != null) size - 3.dp else size
    Box(Modifier.size(size)) {
        val ring = Modifier.fillMaxSize().clip(CircleShape).border(1.5.dp, accent.copy(alpha = 0.7f), CircleShape)
        val content: @Composable () -> Unit = {
            when {
                !entry.isReady -> Box(ring.background(accent.copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
                    if (entry.isSignedOut) {
                        Icon(Icons.AutoMirrored.Outlined.Login, null, tint = accent, modifier = Modifier.size(innerSize * 0.5f))
                    } else {
                        AgentMark(agent, size = innerSize)
                    }
                }
                pictureUrl != null -> SubcomposeAsyncImage(
                    model = ImageRequest.Builder(LocalContext.current).data(parseProfileAvatarModel(pictureUrl)).crossfade(true).build(),
                    contentDescription = null,
                    modifier = ring,
                    contentScale = ContentScale.Crop,
                    loading = { AgentMark(agent, size = innerSize) },
                    error = { AgentMark(agent, size = innerSize) }
                )
                else -> Box(ring) { AgentMark(agent, size = innerSize) }
            }
        }
        if (cutoutColor != null) {
            Box(
                Modifier.size(size).clip(CircleShape).background(cutoutColor).padding(1.5.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(Modifier.fillMaxSize()) { content() }
            }
        } else {
            content()
        }
        if (showStatusDot) {
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = 2.dp, y = 2.dp)
                    .size(size * 0.38f)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(1.5.dp)
                    .clip(CircleShape)
                    .background(entry.color)
            )
        }
    }
}

/**
 * Drawer footer button for the agent accounts: one avatar per enabled agent (sign-in glyph when signed out) with
 * its status badge. Opens [AccountsDialog].
 */
@Composable
fun AccountsButton(
    agy: AgentStatusEntry?,
    claude: AgentStatusEntry?,
    agyAuth: AgyHubClient.AgyAuthInfo,
    claudeStatus: ClaudeCliStatus?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    openCode: AgentStatusEntry? = null,
    codex: AgentStatusEntry? = null,
    codexEmail: String? = null,
    dsh: AgentStatusEntry? = null
) {
    val entries = listOfNotNull(agy, claude, openCode, codex, dsh)
    val needsSignIn = entries.any { it.isSignedOut }
    val single = entries.singleOrNull()
    val stacked = entries.size > 1
    // the pill's own rendered colour (its translucent surface over the drawer surface), used as the
    // cutout ring behind stacked avatars so neighbours overlap cleanly
    val cutout = lerp(MaterialTheme.colorScheme.surface, MaterialTheme.colorScheme.surfaceVariant, 0.5f)
    // one summary dot for the whole stack (per-avatar dots only show for a single avatar): the pending or
    // sign-in entry's colour while anything needs attention, a ready entry's colour when something is live,
    // muted gray when everything is stopped/offline
    val summaryDotColor = when {
        entries.any { it.pending } -> entries.first { it.pending }.color
        needsSignIn -> entries.first { it.isSignedOut }.color
        entries.any { it.isReady } -> entries.first { it.isReady }.color
        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    }
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.18f)),
        modifier = modifier
    ) {
        Row(Modifier.padding(start = 5.dp, end = 10.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(horizontalArrangement = Arrangement.spacedBy((-5).dp)) {
                agy?.let {
                    AccountAvatar(
                        AgentKind.AGY, it, agyAuth.profilePictureUrl?.takeIf { u -> u.isNotBlank() },
                        showStatusDot = !stacked, cutoutColor = if (stacked) cutout else null
                    )
                }
                claude?.let { AccountAvatar(AgentKind.CLAUDE, it, showStatusDot = !stacked, cutoutColor = if (stacked) cutout else null) }
                openCode?.let { AccountAvatar(AgentKind.OPENCODE, it, showStatusDot = !stacked, cutoutColor = if (stacked) cutout else null) }
                codex?.let { AccountAvatar(AgentKind.CODEX, it, showStatusDot = !stacked, cutoutColor = if (stacked) cutout else null) }
                dsh?.let { AccountAvatar(AgentKind.DSH, it, showStatusDot = !stacked, cutoutColor = if (stacked) cutout else null) }
            }
            Spacer(Modifier.width(7.dp))
            if (stacked) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(summaryDotColor))
                Spacer(Modifier.width(5.dp))
            }
            val text = when {
                needsSignIn -> L.common.signIn
                single?.agent == AgentKind.AGY && single.isReady -> agyAuth.displayName.ifBlank { L.common.account }
                single?.agent == AgentKind.CLAUDE && single.isReady -> claudeStatus?.auth?.email?.substringBefore('@') ?: L.common.account
                single?.agent == AgentKind.OPENCODE && single.isReady -> "OpenCode"
                single?.agent == AgentKind.CODEX && single.isReady -> codexEmail?.substringBefore('@') ?: L.common.codex
                single?.agent == AgentKind.DSH && single.isReady -> L.common.deepseekHarness
                single != null -> single.label
                else -> L.agents.accountsUi.accounts
            }
            Text(
                text,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (needsSignIn) (entries.first { it.isSignedOut }.agent.accent()) else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 104.dp)
            )
        }
    }
}

/** Both agents' accounts: who is signed in, plan, and sign in / out (usage lives in Settings and the model picker). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AccountsDialog(
    agy: AgentStatusEntry?,
    claude: AgentStatusEntry?,
    agyAuth: AgyHubClient.AgyAuthInfo,
    claudeStatus: ClaudeCliStatus?,
    onAgySignOut: () -> Unit,
    onAgyCancelSignIn: () -> Unit,
    onAgySettings: () -> Unit = {},
    onClaudeSignOut: () -> Unit,
    onClaudeSettings: () -> Unit,
    onDismiss: () -> Unit,
    openCode: AgentStatusEntry? = null,
    /** Version, connected providers, model count. */
    openCodeFacts: List<String> = emptyList(),
    onOpenCodeSettings: () -> Unit = {},
    codex: AgentStatusEntry? = null,
    codexEmail: String? = null,
    /** Plan, version, usage. */
    codexFacts: List<String> = emptyList(),
    onCodexSignOut: () -> Unit = {},
    onCodexSettings: () -> Unit = {},
    dsh: AgentStatusEntry? = null,
    /** Version, default provider. */
    dshFacts: List<String> = emptyList(),
    onDshSettings: () -> Unit = {}
) {
    // the agent whose Sign out was tapped: asks first
    var confirmSignOut by remember { mutableStateOf<AgentKind?>(null) }
    // Antigravity saved accounts (save / switch / add / delete) in a popup, without going through Settings
    var showAgyAccounts by remember { mutableStateOf(false) }
    // `agy --version`, asked from the bridge (this phone's or the server's) each time the dialog opens
    val agyCli by ai.antigem.data.remote.BridgeInfo.agyCli.collectAsState()
    LaunchedEffect(Unit) { ai.antigem.data.remote.BridgeInfo.refreshAgyCli() }
    val agyVersion = agyCli?.takeIf { it.installed }?.version?.let { v ->
        Regex("\\d+(\\.\\d+)+\\S*").find(v)?.value ?: v.takeIf { it.isNotBlank() }
    }
    Dialog(onDismissRequest = onDismiss) {
        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(L.agents.accountsUi.accounts, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    IconButton(onClick = onDismiss, modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(30.dp)) {
                        Icon(Icons.Outlined.Close, L.common.close, tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                    }
                }
                Spacer(Modifier.height(14.dp))

                agy?.let { entry ->
                    AccountSection(
                        entry = entry,
                        avatar = { AccountAvatar(AgentKind.AGY, entry, agyAuth.profilePictureUrl?.takeIf { it.isNotBlank() }, size = 44.dp, showStatusDot = false) },
                        title = if (entry.isReady) agyAuth.displayName.ifBlank { AgentKind.AGY.label() } else AgentKind.AGY.label(),
                        subtitle = agyAuth.email.ifBlank { null }?.takeIf { entry.isReady },
                        facts = if (entry.isReady) listOfNotNull(
                            agyAuth.userTier.ifBlank { agyAuth.planName }.ifBlank { null },
                            agyVersion?.let { "CLI $it" }
                        ) else listOfNotNull(agyVersion?.let { "CLI $it" })
                    ) {
                        when {
                            entry.isReady -> {
                                // quiet text action: signing out is rare and already asks to confirm
                                SectionButton(L.common.signOut, Icons.AutoMirrored.Outlined.Logout) {
                                    confirmSignOut = AgentKind.AGY
                                }
                            }
                            entry.pending && entry.action != null -> {
                                entry.action.let { SectionButton(it.label, primary = AgentKind.AGY.accent()) { it.onClick() } }
                                SectionButton(L.common.cancel) { onAgyCancelSignIn() }
                            }
                            else -> entry.action?.let {
                                SectionButton(it.label, primary = AgentKind.AGY.accent()) {
                                    it.onClick()
                                    onDismiss()
                                }
                            }
                        }
                        SectionButton(L.common.settings, Icons.Outlined.Settings) {
                            onAgySettings()
                            onDismiss()
                        }
                        SectionButton(L.agents.agyAccountsUi.switch, Icons.Outlined.SwitchAccount) {
                            showAgyAccounts = true
                        }
                    }
                }

                if (agy != null && claude != null) Spacer(Modifier.height(12.dp))

                claude?.let { entry ->
                    val auth = claudeStatus?.auth
                    AccountSection(
                        entry = entry,
                        avatar = { AccountAvatar(AgentKind.CLAUDE, entry, size = 44.dp, showStatusDot = false) },
                        title = AgentKind.CLAUDE.label(),
                        subtitle = if (entry.isReady) auth?.email else null,
                        facts = if (entry.isReady) listOfNotNull(
                            auth?.subscriptionType?.let { claudePlanLabel(it) },
                            claudeStatus?.version?.substringBefore(" ")?.let { "CLI $it" }
                        ) else listOfNotNull(claudeStatus?.version?.substringBefore(" ")?.let { "CLI $it" })
                    ) {
                        if (entry.isReady) {
                            SectionButton(L.common.signOut, Icons.AutoMirrored.Outlined.Logout) { confirmSignOut = AgentKind.CLAUDE }
                        } else {
                            entry.action?.let {
                                SectionButton(it.label, primary = AgentKind.CLAUDE.accent()) {
                                    it.onClick()
                                    onDismiss()
                                }
                            }
                        }
                        SectionButton(L.common.settings, Icons.Outlined.Settings) {
                            onClaudeSettings()
                            onDismiss()
                        }
                    }
                }

                openCode?.let { entry ->
                    if (agy != null || claude != null) Spacer(Modifier.height(12.dp))
                    OpenCodeAccountSection(entry, openCodeFacts, onOpenCodeSettings, onDismiss)
                }

                codex?.let { entry ->
                    if (agy != null || claude != null || openCode != null) Spacer(Modifier.height(12.dp))
                    CodexAccountSection(entry, codexEmail, codexFacts, { confirmSignOut = AgentKind.CODEX }, onCodexSettings, onDismiss)
                }

                dsh?.let { entry ->
                    if (agy != null || claude != null || openCode != null || codex != null) Spacer(Modifier.height(12.dp))
                    DshAccountSection(entry, dshFacts, onDshSettings, onDismiss)
                }
            }
        }
    }
    if (showAgyAccounts && agy != null) {
        Dialog(onDismissRequest = { showAgyAccounts = false }) {
            Card(
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(10.dp)) {
                    // same card as Settings > Antigravity > Account & CLI: save, switch, add, delete, with its prompts
                    AgyAccountsCard(agy, agyAuth)
                    TextButton(onClick = { showAgyAccounts = false }, modifier = Modifier.align(Alignment.End)) { Text(L.common.close) }
                }
            }
        }
    }
    confirmSignOut?.let { agent ->
        ConfirmSignOutDialog(
            agentName = agent.label(),
            account = when (agent) {
                AgentKind.AGY -> agyAuth.email
                AgentKind.CLAUDE -> claudeStatus?.auth?.email
                AgentKind.CODEX -> codexEmail
                else -> null
            },
            onConfirm = {
                when (agent) {
                    AgentKind.AGY -> { onAgySignOut(); onDismiss() }
                    AgentKind.CLAUDE -> onClaudeSignOut()
                    AgentKind.CODEX -> onCodexSignOut()
                    else -> {}
                }
            },
            onDismiss = { confirmSignOut = null }
        )
    }
}

@Composable
private fun CodexAccountSection(
    entry: AgentStatusEntry,
    email: String?,
    facts: List<String>,
    onSignOut: () -> Unit,
    onSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    AccountSection(
        entry = entry,
        avatar = { AccountAvatar(AgentKind.CODEX, entry, size = 44.dp, showStatusDot = false) },
        title = AgentKind.CODEX.label(),
        subtitle = if (entry.isReady) email else null,
        facts = facts
    ) {
        if (entry.isReady) {
            SectionButton(L.common.signOut, Icons.AutoMirrored.Outlined.Logout) { onSignOut() }
        } else {
            entry.action?.let {
                SectionButton(it.label, primary = AgentKind.CODEX.accent()) {
                    it.onClick()
                    onDismiss()
                }
            }
        }
        SectionButton(L.common.settings, Icons.Outlined.Settings) {
            onSettings()
            onDismiss()
        }
    }
}

@Composable
private fun DshAccountSection(entry: AgentStatusEntry, facts: List<String>, onSettings: () -> Unit, onDismiss: () -> Unit) {
    AccountSection(
        entry = entry,
        avatar = { AccountAvatar(AgentKind.DSH, entry, size = 44.dp, showStatusDot = false) },
        title = AgentKind.DSH.label(),
        subtitle = null,
        facts = facts
    ) {
        if (!entry.isReady) entry.action?.let {
            SectionButton(it.label, primary = AgentKind.DSH.accent()) {
                it.onClick()
                onDismiss()
            }
        }
        SectionButton(L.common.settings, Icons.Outlined.Settings) {
            onSettings()
            onDismiss()
        }
    }
}

@Composable
private fun OpenCodeAccountSection(entry: AgentStatusEntry, facts: List<String>, onSettings: () -> Unit, onDismiss: () -> Unit) {
    AccountSection(
        entry = entry,
        avatar = { AccountAvatar(AgentKind.OPENCODE, entry, size = 44.dp, showStatusDot = false) },
        title = AgentKind.OPENCODE.label(),
        subtitle = null,
        facts = facts
    ) {
        if (!entry.isReady) entry.action?.let {
            SectionButton(it.label, primary = AgentKind.OPENCODE.accent()) {
                it.onClick()
                onDismiss()
            }
        }
        SectionButton(L.common.settings, Icons.Outlined.Settings) {
            onSettings()
            onDismiss()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AccountSection(
    entry: AgentStatusEntry,
    avatar: @Composable () -> Unit,
    title: String,
    subtitle: String?,
    facts: List<String>,
    actions: @Composable () -> Unit
) {
    val accent = entry.agent.accent()
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = accent.copy(alpha = 0.05f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.22f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                avatar()
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    subtitle?.let {
                        Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f), maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                }
                Spacer(Modifier.width(8.dp))
                StatusChip(entry)
            }
            if (facts.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    facts.forEach { fact ->
                        Text(
                            fact,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f))
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                // a harness the user stopped gets a direct Start, like the Runtime row
                if (entry.stoppedByUser) {
                    entry.onStart?.let { start ->
                        SectionButton(L.common.start, Icons.Filled.PlayArrow, primary = accent) { start() }
                    }
                }
                actions()
            }
        }
    }
}

@Composable
private fun StatusChip(entry: AgentStatusEntry) {
    Row(
        Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(entry.color.copy(alpha = 0.12f))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(entry.color))
        Spacer(Modifier.width(5.dp))
        Text(entry.label, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = entry.color, maxLines = 1)
    }
}

@Composable
private fun SectionButton(
    text: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    danger: Boolean = false,
    primary: Color? = null,
    onClick: () -> Unit
) {
    val windowColors = LocalWindowColors.current
    val color = when {
        danger -> windowColors.danger
        primary != null -> primary
        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f)
    }
    if (primary != null) {
        Surface(onClick = onClick, shape = RoundedCornerShape(12.dp), color = primary) {
            Text(text, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = Color.White, modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp))
        }
        return
    }
    TextButton(onClick = onClick, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
        icon?.let {
            Icon(it, null, tint = color, modifier = Modifier.size(15.dp))
            Spacer(Modifier.width(5.dp))
        }
        Text(text, fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = color)
    }
}
