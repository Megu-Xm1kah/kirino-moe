package ai.antigem.ui.core.tabs

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.data.attention.AttentionHub
import ai.antigem.data.core.UsageStore
import ai.antigem.data.local.LocalEnvironmentManager
import ai.antigem.domain.model.AgentKind
import ai.antigem.ui.components.accent
import ai.antigem.ui.components.label
import ai.antigem.ui.core.ChartCard
import ai.antigem.ui.core.CoreBannerState
import ai.antigem.ui.core.CoreSectionHeader
import ai.antigem.ui.core.CoreStateBanner
import ai.antigem.ui.core.ListCard
import ai.antigem.ui.core.ListCardRow
import ai.antigem.ui.core.StackedBarChart
import ai.antigem.ui.core.StackedDay
import ai.antigem.ui.core.StackedValue
import ai.antigem.ui.core.StatTile
import java.io.File
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

/**
 * Today's chat numbers for the Activity tab. The panel host fills them from the chat layer it already
 * holds (the conversation list for chats, the day's tool calls), so this tab never touches
 * ChatViewModel and stays cheap to compose.
 */
data class ActivityToday(
    val chats: Int = 0,
    val toolCalls: Int = 0
)

/**
 * Activity tab of the Core panel (docs/right-sidebar.md, tab 4): a stat row for today, a stacked bar
 * chart of tokens per harness over 7 days from [UsageStore], and everything waiting on the user
 * across chats from [AttentionHub] with Approve / Answer chips that jump to the chat.
 *
 * Chats today and tool calls today come in through [today]. Commits are read from the current
 * project only, on open (and when [projectPath] changes): `git log --since=midnight` for today's
 * commits and `git rev-list HEAD --not --remotes` for the unpushed count, run in the app's local
 * environment on Dispatchers.IO. A missing project or a non-repo shows "–" instead of a made-up zero.
 */
@Composable
fun ActivityTab(
    modifier: Modifier = Modifier,
    today: ActivityToday = ActivityToday(),
    projectPath: String? = null,
    onOpenChat: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme

    var git by remember(projectPath) { mutableStateOf<GitToday?>(null) }
    var gitLoading by remember(projectPath) { mutableStateOf(false) }
    LaunchedEffect(projectPath) {
        val path = projectPath?.takeIf { it.isNotBlank() && File(it).isDirectory }
        if (path == null) {
            git = null
            gitLoading = false
            return@LaunchedEffect
        }
        gitLoading = true
        git = runCatching { readGitToday(context, path) }.getOrNull()
        gitLoading = false
    }

    val usage = remember(context) {
        UsageStore.init(context)
        UsageStore.last7DaysByHarness()
    }
    val fallbackColor = colors.outline
    val harnessNames = usage.flatMap { day -> day.byHarness.keys }.distinct()
    val legend = harnessNames.map { name ->
        val kind = harnessKind(name)
        (kind?.label() ?: name) to (kind?.accent() ?: fallbackColor)
    }
    val stackedDays = usage.map { day ->
        StackedDay(
            label = weekdayLabel(day.date),
            values = harnessNames.mapNotNull { name ->
                val tokens = day.byHarness[name] ?: return@mapNotNull null
                if (tokens <= 0) return@mapNotNull null
                val kind = harnessKind(name)
                StackedValue(
                    value = tokens.toFloat(),
                    color = kind?.accent() ?: fallbackColor,
                    label = kind?.label() ?: name
                )
            }
        )
    }
    val totalTokens = usage.sumOf { it.total }

    val chats by AttentionHub.chats.collectAsState()
    val waiting = remember(chats) {
        chats.values
            .flatMap { chat -> chat.waiting.map { Waiting(chat.id, chat.agent, it) } }
            .sortedByDescending { it.item.since }
    }

    val gitNow = git
    val commitsValue = when {
        gitLoading -> "…"
        gitNow == null || !gitNow.isRepo -> "–"
        else -> gitNow.commits.toString()
    }
    val commitsDelta = when {
        gitLoading -> "reading git…"
        gitNow == null -> "no project"
        !gitNow.isRepo -> "not a git repo"
        gitNow.unpushed > 0 -> "${gitNow.unpushed} unpushed"
        else -> "all pushed"
    }

    Column(
        modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp)
            .padding(bottom = 24.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile(
                label = "Chats",
                value = today.chats.toString(),
                modifier = Modifier.weight(1f),
                delta = "today",
                accent = colors.primary
            )
            StatTile(
                label = "Tool calls",
                value = today.toolCalls.toString(),
                modifier = Modifier.weight(1f),
                delta = "today",
                accent = colors.tertiary
            )
            StatTile(
                label = "Commits",
                value = commitsValue,
                modifier = Modifier.weight(1f),
                delta = commitsDelta,
                deltaColor = if ((gitNow?.unpushed ?: 0) > 0) colors.error else colors.onSurfaceVariant,
                accent = colors.secondary
            )
        }

        Spacer(Modifier.height(8.dp))

        ChartCard(title = "Tokens by harness, last 7 days", summary = compactCount(totalTokens)) {
            if (stackedDays.all { day -> day.values.isEmpty() }) {
                CoreStateBanner(
                    state = CoreBannerState.Empty,
                    message = "No token usage recorded yet."
                )
            } else {
                StackedBarChart(days = stackedDays)
                if (legend.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    HarnessLegend(legend)
                }
            }
        }

        CoreSectionHeader("Waiting on you", action = waiting.size.takeIf { it > 0 }?.toString())

        if (waiting.isEmpty()) {
            CoreStateBanner(
                state = CoreBannerState.Empty,
                message = "Nothing is waiting on you."
            )
        } else {
            val waitingColors = colors
            ListCard {
                waiting.forEachIndexed { index, row ->
                    val question = row.item.kind == AttentionHub.QUESTION
                    val chipColor = if (question) waitingColors.tertiary else waitingColors.primary
                    ListCardRow(
                        title = row.item.text.ifBlank { row.item.tool }.ifBlank { "Needs you" },
                        subtitle = listOf(row.agent.label(), row.item.tool, ago(row.item.since))
                            .filter { it.isNotBlank() }
                            .joinToString(" · "),
                        leading = {
                            Icon(
                                if (question) Icons.Outlined.ChatBubbleOutline else Icons.Outlined.HourglassEmpty,
                                null,
                                tint = chipColor,
                                modifier = Modifier.size(17.dp)
                            )
                        },
                        trailing = {
                            WaitingChip(
                                label = if (question) "Answer" else "Approve",
                                color = chipColor,
                                onClick = { onOpenChat(row.chatId) }
                            )
                        },
                        showDivider = index > 0
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HarnessLegend(items: List<Pair<String, Color>>) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        items.forEach { (name, color) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(color))
                Spacer(Modifier.width(4.dp))
                Text(name, fontSize = 9.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** A chip that jumps to the chat instead of answering in place: the chat owns the approval flow. */
@Composable
private fun WaitingChip(label: String, color: Color, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = color.copy(alpha = 0.12f)
    ) {
        Text(
            label,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Bold,
            color = color
        )
    }
}

private data class Waiting(
    val chatId: String,
    val agent: AgentKind,
    val item: AttentionHub.Item
)

private data class GitToday(
    val isRepo: Boolean = false,
    val commits: Int = 0,
    val unpushed: Int = 0
)

/** Today's commits and the unpushed count of [projectPath], from git's own metadata in the local shell. */
private suspend fun readGitToday(context: Context, projectPath: String): GitToday {
    val result = LocalEnvironmentManager.executeCommand(
        command = """
            if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
              printf 'repo=1\n'
              printf 'commits=%s\n' "${'$'}(git log --since=midnight --pretty=oneline 2>/dev/null | wc -l)"
              printf 'unpushed=%s\n' "${'$'}(git rev-list --count HEAD --not --remotes 2>/dev/null || echo 0)"
            else
              printf 'repo=0\n'
            fi
        """.trimIndent(),
        context = context,
        workingDir = projectPath,
        timeoutSeconds = 20L
    )
    val values = result.output.lineSequence()
        .mapNotNull { line ->
            val text = line.trim()
            if (!text.contains('=')) return@mapNotNull null
            val (key, value) = text.split('=', limit = 2)
            key to value.trim()
        }
        .toMap()
    return GitToday(
        isRepo = values["repo"] == "1",
        commits = values["commits"]?.toIntOrNull() ?: 0,
        unpushed = values["unpushed"]?.toIntOrNull() ?: 0
    )
}

/** "agy", "OpenCode", "claude"… from the usage store to the app's harness enum. */
private fun harnessKind(name: String): AgentKind? =
    AgentKind.entries.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }

/** "Mon" for a stored yyyy-MM-dd date; the last two characters when it cannot be parsed. */
private fun weekdayLabel(date: String): String =
    runCatching { LocalDate.parse(date).format(DateTimeFormatter.ofPattern("EEE", Locale.getDefault())) }
        .getOrElse { date.takeLast(2) }

private fun ago(at: Long): String {
    if (at <= 0) return ""
    val diff = (System.currentTimeMillis() - at).coerceAtLeast(0)
    return when {
        diff < 60_000 -> "just now"
        diff < 3_600_000 -> "${diff / 60_000}m ago"
        diff < 86_400_000 -> "${diff / 3_600_000}h ago"
        diff < 7 * 86_400_000 -> "${diff / 86_400_000}d ago"
        else -> SimpleDateFormat("MMM d", Locale.getDefault()).format(Date(at))
    }
}

private fun compactCount(value: Long): String = when {
    value >= 1_000_000 -> String.format(Locale.US, "%.1fM", value / 1_000_000.0)
    value >= 1_000 -> String.format(Locale.US, "%.1fK", value / 1_000.0)
    else -> value.toString()
}
