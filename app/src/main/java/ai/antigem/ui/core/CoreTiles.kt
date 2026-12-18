package ai.antigem.ui.core

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.domain.model.AgentKind
import ai.antigem.ui.agents.AgentMark
import ai.antigem.ui.components.LocalTalkBackOn
import ai.antigem.ui.components.a11yMinTouchTarget

/**
 * The shared tile kit of the Core panel (right sidebar). Tiles are plain, reusable composables that
 * take primitives and small data holders, so the panel's tabs stay layout-only and this file does not
 * depend on the catalog or the stat lookup.
 *
 * Every card uses [CoreTileShape] and the app's Material 3 theme, so light and dark themes follow
 * automatically. Labels never hard-clip: they ellipsize or wrap, paths truncate in the middle (the
 * full text is still what TalkBack reads) and grids are expected to give each tile a weighted cell.
 */

/** Corner shape shared by every Core tile and card. */
val CoreTileShape = RoundedCornerShape(16.dp)

/** A small pill on a tile: role (Source / Generated / Copy / Live), Keys, Missing, machine, status. */
@Immutable
data class CoreBadge(
    val text: String,
    val color: Color,
    val icon: ImageVector? = null
)

/** Which empty-ish state a [CoreStateBanner] shows. */
enum class CoreBannerState { Loading, Empty, Offline, Error }

/**
 * A one-cell stat: small label with a colored dot, a big value (with an optional unit suffix), a
 * delta line, and optional slots for a trailing sparkline/bars and a chart under the text.
 */
@Composable
fun StatTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    suffix: String? = null,
    delta: String? = null,
    deltaColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    accent: Color = MaterialTheme.colorScheme.primary,
    trailing: (@Composable () -> Unit)? = null,
    chart: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null
) {
    val spoken = listOfNotNull(label, value + (suffix ?: ""), delta).joinToString(", ")
    CoreCardSurface(
        modifier = modifier,
        onTap = onClick,
        description = if (onClick != null) spoken else null
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(6.dp).clip(CircleShape).background(accent))
                Spacer(Modifier.width(6.dp))
                Text(
                    label,
                    modifier = Modifier.weight(1f),
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                trailing?.let {
                    Spacer(Modifier.width(6.dp))
                    it()
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    value,
                    modifier = Modifier.weight(1f, fill = false),
                    fontSize = 24.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = (-0.5).sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                suffix?.let {
                    Text(
                        it,
                        modifier = Modifier.padding(start = 2.dp, bottom = 2.dp),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }
            delta?.let {
                Spacer(Modifier.height(3.dp))
                Text(
                    it,
                    fontSize = 10.5.sp,
                    color = deltaColor,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            chart?.let {
                Spacer(Modifier.height(8.dp))
                it()
            }
        }
    }
}

/**
 * A compact harness card for the 3-column grid: [AgentMark] with its status dot, name, model and a
 * status chip. [dimmed] fades a harness that is not set up, while the card stays tappable to open its
 * setup.
 */
@Composable
fun HarnessTile(
    agent: AgentKind,
    name: String,
    statusColor: Color,
    modifier: Modifier = Modifier,
    model: String? = null,
    statusLabel: String? = null,
    dimmed: Boolean = false,
    onClick: () -> Unit
) {
    val spoken = listOfNotNull(name, model, statusLabel).joinToString(", ").ifBlank { name }
    CoreCardSurface(modifier = modifier, onTap = onClick, description = spoken) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 12.dp)
                .graphicsLayer { alpha = if (dimmed) 0.55f else 1f },
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            AgentMark(agent, size = 42.dp, statusColor = statusColor)
            Spacer(Modifier.height(8.dp))
            Text(
                name,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                lineHeight = 14.sp
            )
            model?.let {
                Text(
                    it,
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            statusLabel?.let {
                Spacer(Modifier.height(7.dp))
                CoreChip(it, statusColor)
            }
        }
    }
}

/**
 * A file / folder / pin tile: tinted icon, label, a middle-truncated meta or path line, the role badge
 * and optional extra badges (Keys, Missing, machine). Tap opens, long-press opens the tile's menu.
 * [missing] mutes the content but keeps the tile readable and tappable (the entry may still be removed
 * or re-pinned from its menu).
 */
@Composable
fun FileTile(
    label: String,
    meta: String,
    icon: ImageVector,
    iconTint: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    role: CoreBadge? = null,
    badges: List<CoreBadge> = emptyList(),
    missing: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    onLongClickLabel: String? = null
) {
    val spoken = buildList {
        add(label)
        role?.let { add(it.text) }
        addAll(badges.map { it.text })
        add(meta)
    }.joinToString(", ")
    CoreCardSurface(
        modifier = modifier,
        onTap = onClick,
        onLongPress = onLongClick,
        onClickLabel = onClickLabel,
        onLongClickLabel = onLongClickLabel,
        description = spoken
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 96.dp)
                .padding(11.dp)
                .graphicsLayer { alpha = if (missing) 0.55f else 1f },
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Column(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                    Box(
                        Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(iconTint.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(icon, null, tint = iconTint, modifier = Modifier.size(17.dp))
                    }
                    Spacer(Modifier.weight(1f))
                    if (role != null || badges.isNotEmpty()) {
                        Column(
                            horizontalAlignment = Alignment.End,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            role?.let { CoreRoleBadge(it) }
                            if (badges.isNotEmpty()) CoreBadgeRow(badges)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    label,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    lineHeight = 15.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.height(6.dp))
            MiddleTruncatedText(
                meta,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * A two-cell-wide featured card (Core rules, drift): title, subtitle/hint, badges and an optional
 * actions row. The background is a soft gradient of [accent] and [secondaryAccent] over the card.
 *
 * When [actions] holds focusable buttons, leave the card-level [onClick] null: a clickable card merges
 * its children into one TalkBack item, so the buttons inside would not be reachable on their own.
 */
@Composable
fun HeroTile(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    hint: String? = null,
    icon: ImageVector? = null,
    iconTint: Color = MaterialTheme.colorScheme.primary,
    accent: Color = MaterialTheme.colorScheme.primary,
    secondaryAccent: Color = MaterialTheme.colorScheme.tertiary,
    badges: List<CoreBadge> = emptyList(),
    onClick: (() -> Unit)? = null,
    actions: (@Composable RowScope.() -> Unit)? = null
) {
    val spoken = listOfNotNull(title, subtitle, hint).joinToString(", ")
    CoreCardSurface(
        modifier = modifier,
        onTap = onClick,
        description = if (onClick != null) spoken else null
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .clip(CoreTileShape)
                .background(
                    Brush.linearGradient(
                        listOf(accent.copy(alpha = 0.16f), secondaryAccent.copy(alpha = 0.10f))
                    )
                )
        ) {
            Column(Modifier.fillMaxWidth().padding(12.dp)) {
                Row(verticalAlignment = Alignment.Top) {
                    if (icon != null) {
                        Box(
                            Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(iconTint.copy(alpha = 0.18f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(icon, null, tint = iconTint, modifier = Modifier.size(18.dp))
                        }
                        Spacer(Modifier.width(10.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            title,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            lineHeight = 18.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(2.dp))
                        MiddleTruncatedText(
                            subtitle,
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp)
                        )
                    }
                    if (badges.isNotEmpty()) {
                        Spacer(Modifier.width(8.dp))
                        CoreBadgeRow(badges)
                    }
                }
                if (hint != null || actions != null) {
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (hint != null) {
                            Text(
                                hint,
                                modifier = Modifier.weight(1f),
                                fontSize = 10.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        actions?.let {
                            Spacer(Modifier.width(8.dp))
                            it.invoke(this)
                        }
                    }
                }
            }
        }
    }
}

/** A compact quick-run card for the 4-column grid: tinted icon, short label, tap and long-press. */
@Composable
fun ActionTile(
    label: String,
    icon: ImageVector,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null
) {
    CoreCardSurface(
        modifier = modifier,
        onTap = onClick,
        onLongPress = onLongClick,
        onLongClickLabel = onLongClickLabel,
        description = label
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(accent.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, null, tint = accent, modifier = Modifier.size(19.dp))
            }
            Spacer(Modifier.height(6.dp))
            Text(
                label,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                lineHeight = 13.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** Card holding short rows: live items, pending approvals, recent memories. */
@Composable
fun ListCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = CoreTileShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
    ) {
        Column(Modifier.padding(vertical = 2.dp), content = content)
    }
}

/**
 * One row of a [ListCard]: optional leading icon or mark, title, subtitle, a trailing chip, an optional
 * progress bar under the text and an optional trailing slot. [showDivider] draws the separator above
 * the row (pass true for every row after the first).
 */
@Composable
fun ListCardRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    chip: String? = null,
    chipColor: Color = MaterialTheme.colorScheme.primary,
    progress: Float? = null,
    progressColor: Color = MaterialTheme.colorScheme.primary,
    showDivider: Boolean = false,
    onClick: (() -> Unit)? = null
) {
    Column(modifier.fillMaxWidth()) {
        if (showDivider) {
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 12.dp),
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
            )
        }
        Row(
            Modifier
                .fillMaxWidth()
                .then(
                    if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick)
                    else Modifier
                )
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            leading?.let {
                Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) { it() }
                Spacer(Modifier.width(10.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                subtitle?.let {
                    Text(
                        it,
                        fontSize = 10.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                progress?.let {
                    Spacer(Modifier.height(6.dp))
                    CoreProgressBar(it, progressColor)
                }
            }
            if (chip != null) {
                Spacer(Modifier.width(8.dp))
                CoreChip(chip, chipColor)
            }
            trailing?.let {
                Spacer(Modifier.width(8.dp))
                it()
            }
        }
    }
}

/** Card with a title row and a chart slot (ring, heatmap, stacked bars, sparkline). */
@Composable
fun ChartCard(
    title: String,
    modifier: Modifier = Modifier,
    summary: String? = null,
    summaryColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    action: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = CoreTileShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    modifier = Modifier.weight(1f),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                summary?.let {
                    Text(
                        it,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = summaryColor,
                        maxLines = 1
                    )
                }
                action?.let {
                    Spacer(Modifier.width(6.dp))
                    it()
                }
            }
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}

/** Small status / role pill, e.g. "Source", "Keys", "Reviewing", "2 chats". */
@Composable
fun CoreChip(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null
) {
    Surface(modifier = modifier, shape = RoundedCornerShape(50), color = color.copy(alpha = 0.12f)) {
        Row(
            Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (icon != null) {
                Icon(icon, null, tint = color, modifier = Modifier.size(10.dp))
                Spacer(Modifier.width(3.dp))
            }
            Text(
                text,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Bold,
                color = color,
                letterSpacing = 0.2.sp,
                maxLines = 1
            )
        }
    }
}

/** The role badge of a file tile, drawn from a [CoreBadge]. */
@Composable
fun CoreRoleBadge(badge: CoreBadge, modifier: Modifier = Modifier) {
    CoreChip(badge.text, badge.color, modifier, badge.icon)
}

/**
 * A loading / empty / offline / error card. Offline and error show a Retry button when [onRetry] is
 * given; callers pass their own localized [message] and [retryLabel].
 */
@Composable
fun CoreStateBanner(
    state: CoreBannerState,
    message: String,
    modifier: Modifier = Modifier,
    onRetry: (() -> Unit)? = null,
    retryLabel: String = "Retry"
) {
    val accent = when (state) {
        CoreBannerState.Loading -> MaterialTheme.colorScheme.primary
        CoreBannerState.Empty -> MaterialTheme.colorScheme.onSurfaceVariant
        CoreBannerState.Offline -> MaterialTheme.colorScheme.onSurfaceVariant
        CoreBannerState.Error -> MaterialTheme.colorScheme.error
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = CoreTileShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
    ) {
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            when (state) {
                CoreBannerState.Loading ->
                    CircularProgressIndicator(Modifier.size(22.dp), color = accent, strokeWidth = 2.dp)
                CoreBannerState.Empty ->
                    Icon(Icons.Outlined.Inbox, null, tint = accent, modifier = Modifier.size(22.dp))
                CoreBannerState.Offline ->
                    Icon(Icons.Outlined.CloudOff, null, tint = accent, modifier = Modifier.size(22.dp))
                CoreBannerState.Error ->
                    Icon(Icons.Outlined.ErrorOutline, null, tint = accent, modifier = Modifier.size(22.dp))
            }
            Text(
                message,
                fontSize = 12.sp,
                color = if (state == CoreBannerState.Error) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis
            )
            if (onRetry != null && (state == CoreBannerState.Error || state == CoreBannerState.Offline)) {
                TextButton(onClick = onRetry) {
                    Icon(Icons.Outlined.Refresh, null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(retryLabel, fontSize = 12.sp)
                }
            }
        }
    }
}

/**
 * Section label inside a tab: uppercase title, with an optional text action and/or icon action on the
 * right ("Agents menu", "Edit", "+ Add").
 */
@Composable
fun CoreSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    action: String? = null,
    actionIcon: ImageVector? = null,
    onAction: (() -> Unit)? = null
) {
    Row(
        modifier.fillMaxWidth().padding(top = 16.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            title.uppercase(),
            modifier = Modifier.weight(1f).semantics { heading() },
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (onAction != null && (action != null || actionIcon != null)) {
            Row(
                Modifier
                    .a11yMinTouchTarget(LocalTalkBackOn.current)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onAction)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (action != null) {
                    Text(
                        action,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1
                    )
                }
                if (actionIcon != null) {
                    if (action != null) Spacer(Modifier.width(4.dp))
                    Icon(
                        actionIcon,
                        null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
        }
    }
}

/** Wrapping row of badges: extra badges drop to a second line instead of squeezing the label. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CoreBadgeRow(badges: List<CoreBadge>, modifier: Modifier = Modifier) {
    if (badges.isEmpty()) return
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        badges.forEach { CoreRoleBadge(it) }
    }
}

/** The card frame every tile shares: 16dp corners, themed surface, hairline outline. */
@Composable
private fun CoreCardSurface(
    modifier: Modifier = Modifier,
    onTap: (() -> Unit)? = null,
    onLongPress: (() -> Unit)? = null,
    onClickLabel: String? = null,
    onLongClickLabel: String? = null,
    description: String? = null,
    content: @Composable () -> Unit
) {
    val spoken = description
    val interaction = if (onTap != null || onLongPress != null) {
        Modifier
            .combinedClickable(
                role = Role.Button,
                onClickLabel = onClickLabel,
                onLongClickLabel = onLongClickLabel,
                onLongClick = onLongPress,
                onClick = { onTap?.invoke() }
            )
            .then(
                if (spoken != null) Modifier.semantics { this.contentDescription = spoken }
                else Modifier
            )
    } else {
        Modifier
    }
    Surface(
        modifier = modifier.then(interaction),
        shape = CoreTileShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
    ) {
        content()
    }
}

/** Small determinate bar used by [ListCardRow]. */
@Composable
private fun CoreProgressBar(progress: Float, color: Color, modifier: Modifier = Modifier) {
    val fraction = progress.coerceIn(0f, 1f)
    Box(
        modifier
            .fillMaxWidth()
            .height(5.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f) }
    ) {
        Box(
            Modifier
                .fillMaxWidth(fraction)
                .fillMaxHeight()
                .clip(RoundedCornerShape(9.dp))
                .background(color)
        )
    }
}

/**
 * One-line text that keeps both ends of a long string and ellipsizes the middle
 * (`~/.agents/…/AGENTS.core.md`), measured against the width it is given. The full string is what
 * the surrounding tile passes to TalkBack.
 */
@Composable
private fun MiddleTruncatedText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodySmall,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant
) {
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(modifier) {
        val width = constraints.maxWidth
        val shown = remember(text, width, style, measurer) {
            if (width == Constraints.Infinity || width <= 0) text
            else middleEllipsize(text, style, measurer, width)
        }
        Text(
            shown,
            style = style,
            color = color,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip
        )
    }
}

/** Longest `head…tail` of [text] that fits [maxWidth]: the tail (a file name) gets about two thirds. */
private fun middleEllipsize(
    text: String,
    style: TextStyle,
    measurer: TextMeasurer,
    maxWidth: Int
): String {
    fun fits(candidate: String): Boolean =
        measurer.measure(candidate, style, maxLines = 1, softWrap = false).size.width <= maxWidth

    if (fits(text)) return text
    val ellipsis = "…"
    var low = 0
    var high = (text.length - 1).coerceAtLeast(0)
    var best = ellipsis
    while (low <= high) {
        val keep = (low + high) / 2
        val head = keep / 3
        val tail = keep - head
        val candidate = text.safeTake(head) + ellipsis + text.safeTakeLast(tail)
        if (fits(candidate)) {
            best = candidate
            low = keep + 1
        } else {
            high = keep - 1
        }
    }
    return best
}

/** [take] that never splits a surrogate pair. */
private fun String.safeTake(count: Int): String {
    if (count <= 0) return ""
    if (count >= length) return this
    var end = count
    if (this[end - 1].isHighSurrogate() && this[end].isLowSurrogate()) end--
    return take(end)
}

/** [takeLast] that never splits a surrogate pair. */
private fun String.safeTakeLast(count: Int): String {
    if (count <= 0) return ""
    if (count >= length) return this
    var start = length - count
    if (this[start].isLowSurrogate() && this[start - 1].isHighSurrogate()) start++
    return substring(start)
}
