package ai.antigem.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.domain.model.AgentKind
import ai.antigem.i18n.L
import ai.antigem.ui.agents.AgentMark

val ClaudeAccent = Color(0xFFD97757)

/** Antigravity's color across the app (same blue as its settings group). */
val AgyAccent = Color(0xFF3B82F6)

/** OpenCode's color across the app. */
val OpenCodeAccent = Color(0xFF10B981)

/** Codex's color across the app. */
val CodexAccent = Color(0xFF8B5CF6)

/** The Local agent's (on-device models) color across the app. */
val LocalAccent = Color(0xFF0EA5E9)

/** DeepSeek Harness's color across the app (DeepSeek's blue). */
val DshAccent = Color(0xFF4D6BFE)


fun AgentKind.label(): String = when (this) {
    AgentKind.AGY -> L.common.antigravity
    AgentKind.CLAUDE -> L.common.claudeCode
    AgentKind.OPENCODE -> "OpenCode"
    AgentKind.CODEX -> L.common.codex
    AgentKind.LOCAL -> L.common.onDevice
    AgentKind.DSH -> L.common.deepseekHarness
}

fun AgentKind.accent(): Color = when (this) {
    AgentKind.AGY -> AgyAccent
    AgentKind.CLAUDE -> ClaudeAccent
    AgentKind.OPENCODE -> OpenCodeAccent
    AgentKind.CODEX -> CodexAccent
    AgentKind.LOCAL -> LocalAccent
    AgentKind.DSH -> DshAccent
}

/**
 * Picker for the agent of a new chat: a row of round badges (the agent's letters in its color, its name below, a ring
 * on the chosen one). Shows only [agents] (the enabled ones) and nothing when there is a single one; [statusColors]
 * adds each agent's status dot and [statusLabels] its status for TalkBack ("Codex, Not installed"). More agents than
 * fit the width scroll sideways.
 */
@Composable
fun AgentPicker(
    selected: AgentKind,
    onSelect: (AgentKind) -> Unit,
    modifier: Modifier = Modifier,
    agents: Collection<AgentKind> = AgentKind.entries,
    statusColors: Map<AgentKind, Color> = emptyMap(),
    statusLabels: Map<AgentKind, String> = emptyMap(),
    /** Harnesses the user stopped: their badge shows a power icon instead of the status dot. */
    stoppedAgents: Set<AgentKind> = emptySet()
) {
    if (agents.size < 2) return
    Row(
        // the whole width, the badges centered in it: a sideways drag bounces them (like Settings' lists), also when
        // they all fit, and slides them within the full width instead of cutting them at the row's own edges
        modifier = modifier
            .fillMaxWidth()
            .bouncyHorizontalScroll(rememberScrollState())
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.Top
    ) {
        AgentKind.entries.filter { it in agents }.forEach { agent ->
            AgentBadge(
                agent = agent,
                isSelected = agent == selected,
                statusColor = statusColors[agent],
                statusLabel = statusLabels[agent],
                stopped = agent in stoppedAgents,
                onClick = { onSelect(agent) }
            )
        }
    }
}

/**
 * The empty chat's column: its last child (the slot of the new chat's [AgentPicker]) at the bottom, the others centered
 * as a group in the space above it, so the picker doesn't move when the card above it changes. Stacked from the top
 * when they don't fit (the column then scrolls).
 */
val CenteredAbovePinnedLast: Arrangement.Vertical = object : Arrangement.Vertical {
    override fun Density.arrange(totalSize: Int, sizes: IntArray, outPositions: IntArray) {
        if (sizes.isEmpty()) return
        val last = sizes.size - 1
        var group = 0
        for (i in 0 until last) group += sizes[i]
        var y = ((totalSize - sizes[last] - group) / 2).coerceAtLeast(0)
        for (i in 0 until last) {
            outPositions[i] = y
            y += sizes[i]
        }
        outPositions[last] = (totalSize - sizes[last]).coerceAtLeast(y)
    }
}

/** The letters on an agent's badge; On-device has a phone instead (no brand name to shorten). */
private fun AgentKind.badgeLetters(): String? = when (this) {
    AgentKind.AGY -> "AGY"
    AgentKind.CLAUDE -> "CC"
    AgentKind.OPENCODE -> "OC"
    AgentKind.CODEX -> "CX"
    AgentKind.LOCAL -> null
    AgentKind.DSH -> "DS"
}

@Composable
private fun AgentBadge(
    agent: AgentKind,
    isSelected: Boolean,
    statusColor: Color?,
    statusLabel: String?,
    stopped: Boolean,
    onClick: () -> Unit
) {
    val accent = agent.accent()
    val name = agent.label()
    val description = if (statusLabel.isNullOrBlank()) name else "$name, $statusLabel"
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(58.dp)
            .clip(RoundedCornerShape(12.dp))
            // selectable: TalkBack says which agent is chosen (same tap and ripple as clickable)
            .selectable(selected = isSelected, role = Role.Tab, onClick = onClick)
            .semantics { contentDescription = description }
            .padding(vertical = 4.dp)
    ) {
        // the ring around the chosen agent, 2dp off its circle
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(52.dp)
                .clearAndSetSemantics {}
                .then(if (isSelected) Modifier.border(2.dp, accent, CircleShape) else Modifier)
        ) {
            // the harness mark itself, with the status dot when there is one (a power badge when stopped)
            AgentMark(agent, size = 44.dp, statusColor = if (stopped) null else statusColor)
            if (stopped) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(17.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(1.5.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Outlined.PowerSettingsNew,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                        modifier = Modifier.size(11.dp)
                    )
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = name,
            fontSize = 10.5.sp,
            lineHeight = 12.sp,
            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (isSelected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 2,
            modifier = Modifier.clearAndSetSemantics {}
        )
    }
}

/** Shown above the picker when the chosen harness is stopped by the user: nothing starts it until they do. */
@Composable
fun HarnessStoppedCard(agent: AgentKind, onStart: () -> Unit, modifier: Modifier = Modifier) {
    val accent = agent.accent()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(accent.copy(alpha = 0.08f))
            .border(1.dp, accent.copy(alpha = 0.25f), RoundedCornerShape(14.dp))
            .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AgentMark(agent, size = 30.dp)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                L.agents.agentStatusUi.harnessIsStopped(agent.label()),
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                L.agents.agentStatusUi.startItToChat,
                fontSize = 11.5.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
            )
        }
        TextButton(onClick = onStart) {
            Text(L.common.start, color = accent, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** Small badge marking a Claude Code conversation in lists. */
@Composable
fun ClaudeBadge(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .background(ClaudeAccent.copy(alpha = 0.16f))
            .padding(horizontal = 5.dp, vertical = 1.dp)
    ) {
        Text(text = L.common.claude, fontSize = 9.5.sp, fontWeight = FontWeight.SemiBold, color = ClaudeAccent)
    }
}
