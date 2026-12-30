package ai.antigem.ui.claude

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.theme.LocalWindowColors
import ai.antigem.theme.ThemeColors
import ai.antigem.theme.isAppInDarkTheme
import ai.antigem.ui.components.ClaudeAccent
import ai.antigem.i18n.L
import ai.antigem.ui.components.LocalTalkBackOn
import ai.antigem.ui.components.a11yMinTouchTarget
import ai.antigem.ui.teams.readableAccentOn

@Composable
fun claudeCardColor(): Color = LocalWindowColors.current.card

/** Navigation card matching the existing settings cards. */
@Composable
fun ClaudeNavCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    badge: String? = null,
    badgeColor: Color = ClaudeAccent,
    tint: Color = ClaudeAccent,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { onClick() },
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = claudeCardColor()),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
    ) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(tint.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center
            ) { Icon(icon, null, tint = tint, modifier = Modifier.size(22.dp)) }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 14.5.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
                Spacer(Modifier.height(2.dp))
                Text(
                    subtitle, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                    maxLines = 2, overflow = TextOverflow.Ellipsis
                )
            }
            if (badge != null) {
                Spacer(Modifier.width(8.dp))
                Surface(shape = RoundedCornerShape(6.dp), color = badgeColor.copy(alpha = 0.12f)) {
                    Text(
                        badge, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = badgeColor,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                    )
                }
            }
            Spacer(Modifier.width(6.dp))
            Icon(Icons.Default.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f), modifier = Modifier.size(20.dp))
        }
    }
}

/** Plain content card. */
@Composable
fun ClaudeCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = claudeCardColor()),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
    ) { Column(Modifier.padding(14.dp)) { content() } }
}

fun usageColor(fraction: Double, colors: ThemeColors): Color = when {
    fraction >= 0.9 -> colors.danger
    fraction >= 0.7 -> colors.warning
    else -> colors.success
}

/** One plan-limit bar: label, percent used, reset time. */
@Composable
fun UsageBar(label: String, usedFraction: Double, resetText: String?, modifier: Modifier = Modifier, compact: Boolean = false) {
    val windowColors = LocalWindowColors.current
    val color = usageColor(usedFraction, windowColors)
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, fontSize = if (compact) 10.5.sp else 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f))
            Text(
                "${(usedFraction * 100).toInt()}% used" + (resetText?.let { " · resets $it" } ?: ""),
                fontSize = if (compact) 10.sp else 11.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
            )
        }
        Spacer(Modifier.height(3.dp))
        Box(
            Modifier.fillMaxWidth().height(if (compact) 4.dp else 6.dp).clip(RoundedCornerShape(3.dp))
                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
        ) {
            Box(
                Modifier.fillMaxWidth(usedFraction.toFloat().coerceIn(0f, 1f)).height(if (compact) 4.dp else 6.dp)
                    .clip(RoundedCornerShape(3.dp)).background(color)
            )
        }
    }
}

/** Small pill used in the chat controls strip. [onLongClick] (with [onLongClickLabel] for TalkBack): a long press too. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun ControlChip(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    color: Color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
    highlighted: Boolean = false,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null
) {
    // Compact controls share an outline, tinted for active modes.
    val active = highlighted
    val compactHarness = ai.antigem.ui.components.LocalCompactHarness.current
    val shape = if (compactHarness) RoundedCornerShape(50) else RoundedCornerShape(14.dp)
    // opaque, theme-derived pill: a see-through tint let a wallpaper show through and washed the text out
    val chipBackground = if (compactHarness) {
        ai.antigem.ui.components.harnessSurface(active)
    } else if (active) {
        color.copy(alpha = 0.09f).compositeOver(MaterialTheme.colorScheme.background)
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.035f).compositeOver(MaterialTheme.colorScheme.background)
    }
    // the accent keeps its hue but is blended only as far as 4.5:1 against the pill needs (never dimmed by opacity)
    val contentColor = color.copy(alpha = 1f).readableAccentOn(chipBackground)
    Surface(
        // TalkBack on: a tappable chip is at least 48dp (nothing changes otherwise)
        modifier = modifier.a11yMinTouchTarget(LocalTalkBackOn.current && (onClick != null || onLongClick != null)).clip(shape).then(
            when {
                ai.antigem.ui.chat.LocalStudioReadOnly.current -> Modifier
                onLongClick != null -> Modifier.combinedClickable(
                    onLongClickLabel = onLongClickLabel,
                    onLongClick = onLongClick,
                    onClick = { onClick?.invoke() }
                )
                onClick != null -> Modifier.clickable { onClick() }
                else -> Modifier
            }
        ),
        shape = shape,
        // the tint mixed onto the background, solid: over a theme's wallpaper a see-through tint let the picture
        // show through and the chip's text got hard to read (OpenCode's green Thinking chip on Mountain Mist)
        color = chipBackground,
        border = when {
            compactHarness -> ai.antigem.ui.components.harnessBorder(if (active) contentColor else null)
            active -> BorderStroke(1.dp, contentColor.copy(alpha = 0.26f))
            else -> null
        }
    ) {
        val compact = ai.antigem.ui.drawer.panelOptions().dense && !LocalTalkBackOn.current
        val row = if (compactHarness) Modifier.heightIn(min = 32.dp) else Modifier
        Row(
            row.padding(horizontal = if (compact) 5.dp else if (compactHarness) 8.dp else 9.dp,
                vertical = if (compactHarness) 2.dp else 5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (icon != null) {
                Icon(icon, null, tint = contentColor, modifier = Modifier.size(if (compactHarness) 17.dp else 13.dp))
                Spacer(Modifier.width(4.dp))
            }
            Text(
                text,
                fontSize = if (compactHarness) 12.sp else 11.5.sp,
                fontWeight = if (compactHarness) FontWeight.Medium else FontWeight.SemiBold,
                color = contentColor,
                maxLines = 1,
                // tabular figures: live values ("Context 25%") never jitter sideways
                style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
            )
        }
    }
}

/** "in 2h 14m" / "Tue 09:00" for an ISO-8601 or epoch-seconds reset time. */
fun formatReset(iso: String?, epochSeconds: Long? = null): String? {
    val millis = epochSeconds?.let { it * 1000 } ?: iso?.let { runCatching { java.time.OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() }
    ?: return null
    val diff = millis - System.currentTimeMillis()
    if (diff <= 0) return "now"
    val mins = diff / 60_000
    return when {
        mins < 60 -> L.claude.uiKit.inMinsM(mins)
        mins < 24 * 60 -> L.claude.uiKit.inValueHValue2M(mins / 60, mins % 60)
        else -> java.text.SimpleDateFormat("EEE HH:mm", java.util.Locale.getDefault()).format(java.util.Date(millis))
    }
}

/** Human label for a Claude permission mode. */
fun permissionModeLabel(mode: String): String = when (mode) {
    "default" -> L.common.manual
    "acceptEdits" -> L.claude.uiKit.acceptEdits
    "plan" -> L.claude.uiKit.plan
    "auto" -> L.common.auto
    "dontAsk" -> L.claude.uiKit.dontAsk
    "bypassPermissions" -> L.claude.uiKit.bypass
    else -> mode
}

fun permissionModeDescription(mode: String): String = when (mode) {
    "default" -> L.claude.uiKit.askBeforeEditsAndCommands
    "acceptEdits" -> L.claude.uiKit.applyFileEditsWithoutAsking
    "plan" -> L.claude.uiKit.exploreAndProposeAPlanNo
    "auto" -> L.claude.uiKit.claudeDecidesWhatIsSafeTo
    "dontAsk" -> L.claude.uiKit.neverAskDenyAnythingNotPre
    "bypassPermissions" -> L.claude.uiKit.allowEverythingSandboxesOnly
    else -> ""
}

fun effortLabel(level: String?): String = when (level) {
    null -> L.common.default
    "xhigh" -> L.claude.uiKit.extraHigh
    else -> level.replaceFirstChar { it.uppercase() }
}
