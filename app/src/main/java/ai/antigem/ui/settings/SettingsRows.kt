package ai.antigem.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.ui.components.bouncyVerticalScroll

/**
 * One row of a settings list: an icon in a soft colored square, the title (with an optional subtitle under it), an
 * optional short value on the right (a soft status pill when [valueColor] is set) and a chevron.
 */
class SettingsRowItem(
    val icon: ImageVector,
    val tint: Color,
    val title: String,
    val value: String? = null,
    val valueColor: Color? = null,
    val subtitle: String? = null,
    val onClick: () -> Unit
)

/** A page of settings rows: rounded groups (no titles) like a phone's settings app; empty groups are skipped. */
@Composable
fun SettingsRowList(
    groups: List<List<SettingsRowItem>>,
    cardBg: Color,
    modifier: Modifier = Modifier,
    scrollState: ScrollState = rememberScrollState(),
    // above the groups, scrolling with them (a search pill, a hero, quick tiles)
    header: (@Composable () -> Unit)? = null
) {
    // iOS-style bounce, also when the page is short and cannot scroll
    Column(
        modifier.fillMaxSize()
            .bouncyVerticalScroll(scrollState)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        header?.invoke()
        groups.filter { it.isNotEmpty() }.forEach { SettingsRowGroup(it, cardBg) }
    }
}

/** One titled section of a settings page: rows in a card, optionally collapsible. */
class SettingsSectionSpec(
    val title: String? = null,
    val items: List<SettingsRowItem>,
    val collapsible: Boolean = false,
    val initiallyExpanded: Boolean = true,
    val collapsedSummary: String? = null,
    // hoisted expansion state (kept by the caller, so it survives leaving the page); null keeps it in rememberSaveable
    val expanded: Boolean? = null,
    val onToggleExpanded: (() -> Unit)? = null
)

/**
 * A settings page as titled sections: a crisp header label over each rounded card, or a collapsible card.
 * [header] scrolls with the sections (search pill, quick status tiles, a sub-page hero). Empty sections are skipped.
 */
@Composable
fun SettingsSectionList(
    sections: List<SettingsSectionSpec>,
    cardBg: Color,
    modifier: Modifier = Modifier,
    scrollState: ScrollState = rememberScrollState(),
    header: (@Composable () -> Unit)? = null
) {
    Column(
        modifier.fillMaxSize()
            .bouncyVerticalScroll(scrollState)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        header?.invoke()
        sections.filter { it.items.isNotEmpty() }.forEach { section ->
            if (section.collapsible) CollapsibleSectionCard(section, cardBg) else SectionCard(section, cardBg)
        }
    }
}

/** A section header label above its rounded card (no label when the section has no title). */
@Composable
private fun SectionCard(section: SettingsSectionSpec, cardBg: Color) {
    Column(Modifier.fillMaxWidth()) {
        section.title?.let { title ->
            Text(
                title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                modifier = Modifier.padding(start = 6.dp, bottom = 6.dp)
            )
        }
        SettingsRowGroup(section.items, cardBg)
    }
}

/** A card whose header row toggles its rows: title, a summary pill while collapsed, and a rotating chevron. */
@Composable
private fun CollapsibleSectionCard(section: SettingsSectionSpec, cardBg: Color) {
    // survives recomposition; keyed by title so two collapsible sections keep separate states
    var localExpanded by rememberSaveable(section.title) { mutableStateOf(section.initiallyExpanded) }
    // a caller that hoists the state (to keep it across pages) wins over the local one
    val expanded = section.expanded ?: localExpanded
    val toggleExpanded: () -> Unit = {
        val onToggle = section.onToggleExpanded
        if (onToggle != null) onToggle() else localExpanded = !localExpanded
    }
    val onSurface = MaterialTheme.colorScheme.onSurface
    val shape = RoundedCornerShape(18.dp)
    val chevron by animateFloatAsState(if (expanded) 180f else 0f, label = "settingsSectionChevron")
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(cardBg)
            .border(BorderStroke(1.dp, onSurface.copy(alpha = 0.06f)), shape)
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable { toggleExpanded() }
                .padding(start = 16.dp, end = 12.dp, top = 13.dp, bottom = 13.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                section.title.orEmpty(), fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold,
                color = onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
            )
            if (!expanded && !section.collapsedSummary.isNullOrBlank()) {
                Text(
                    section.collapsedSummary, fontSize = 11.sp, fontWeight = FontWeight.Medium,
                    color = onSurface.copy(alpha = 0.6f), maxLines = 1,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(onSurface.copy(alpha = 0.06f))
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                )
                Spacer(Modifier.width(6.dp))
            }
            Icon(
                Icons.Filled.ExpandMore, null, tint = onSurface.copy(alpha = 0.45f),
                modifier = Modifier.size(20.dp).graphicsLayer { rotationZ = chevron }
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column {
                HorizontalDivider(thickness = 0.6.dp, color = onSurface.copy(alpha = 0.07f))
                SettingsRowColumn(section.items)
            }
        }
    }
}

/** Rows in one rounded card, split by thin dividers that start after the icon. */
@Composable
fun SettingsRowGroup(items: List<SettingsRowItem>, cardBg: Color) {
    val shape = RoundedCornerShape(18.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(cardBg)
            .border(BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)), shape)
    ) {
        SettingsRowColumn(items)
    }
}

/** The rows of a card with their thin dividers, without the card itself (shared with the collapsible section). */
@Composable
private fun SettingsRowColumn(items: List<SettingsRowItem>) {
    items.forEachIndexed { i, item ->
        SettingsRow(item)
        if (i < items.lastIndex) {
            HorizontalDivider(
                modifier = Modifier.padding(start = 60.dp),
                thickness = 0.6.dp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f)
            )
        }
    }
}

@Composable
private fun SettingsRow(item: SettingsRowItem) {
    val onSurface = MaterialTheme.colorScheme.onSurface
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = item.onClick)
            .heightIn(min = 52.dp)
            .padding(start = 14.dp, end = 10.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(32.dp).clip(RoundedCornerShape(10.dp)).background(item.tint.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(item.icon, null, tint = item.tint, modifier = Modifier.size(19.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                item.title, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = onSurface,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            if (!item.subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(1.dp))
                Text(
                    item.subtitle, fontSize = 12.sp, color = onSurface.copy(alpha = 0.5f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
        }
        val value = item.value
        if (!value.isNullOrBlank()) {
            Spacer(Modifier.width(8.dp))
            val valueColor = item.valueColor
            if (valueColor != null) {
                // compact soft-tinted status pill: dot + short state text
                Row(
                    Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(valueColor.copy(alpha = 0.12f))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(valueColor))
                    Spacer(Modifier.width(5.dp))
                    Text(
                        value, fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = valueColor,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 130.dp)
                    )
                }
            } else {
                Text(
                    value, fontSize = 12.5.sp, color = onSurface.copy(alpha = 0.55f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 150.dp)
                )
            }
        }
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight, null,
            tint = onSurface.copy(alpha = 0.35f), modifier = Modifier.padding(start = 2.dp).size(20.dp)
        )
    }
}

/**
 * A compact tappable status tile for the horizontal quick-status strip on the main Settings page:
 * an icon, a small label, the current value and an optional status dot.
 */
@Composable
fun SettingsQuickTile(
    icon: ImageVector,
    tint: Color,
    label: String,
    value: String,
    statusColor: Color? = null,
    cardBg: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val onSurface = MaterialTheme.colorScheme.onSurface
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(cardBg)
            .border(BorderStroke(1.dp, onSurface.copy(alpha = 0.06f)), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(24.dp).clip(RoundedCornerShape(8.dp)).background(tint.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, null, tint = tint, modifier = Modifier.size(15.dp))
            }
            Spacer(Modifier.weight(1f))
            if (statusColor != null) Box(Modifier.size(6.dp).clip(CircleShape).background(statusColor))
        }
        Spacer(Modifier.height(7.dp))
        Text(
            label, fontSize = 10.5.sp, fontWeight = FontWeight.Medium,
            color = onSurface.copy(alpha = 0.5f), maxLines = 1, overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(1.dp))
        Text(
            value, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = onSurface,
            maxLines = 1, overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * A compact header card for a Settings sub-page: a big tinted icon, the page title and subtitle,
 * and an optional status badge on the right.
 */
@Composable
fun SettingsSubPageHero(
    icon: ImageVector,
    tint: Color,
    title: String,
    subtitle: String,
    badge: String? = null,
    badgeColor: Color? = null,
    cardBg: Color
) {
    val onSurface = MaterialTheme.colorScheme.onSurface
    val shape = RoundedCornerShape(20.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(cardBg)
            .border(BorderStroke(1.dp, onSurface.copy(alpha = 0.06f)), shape)
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(42.dp).clip(RoundedCornerShape(13.dp)).background(tint.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(23.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = onSurface,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(
                subtitle, fontSize = 12.sp, color = onSurface.copy(alpha = 0.55f),
                maxLines = 2, overflow = TextOverflow.Ellipsis
            )
        }
        if (!badge.isNullOrBlank()) {
            Spacer(Modifier.width(10.dp))
            val color = badgeColor ?: onSurface.copy(alpha = 0.6f)
            Row(
                Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(color.copy(alpha = 0.12f))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.size(5.dp).clip(CircleShape).background(color))
                Spacer(Modifier.width(4.dp))
                Text(badge, fontSize = 10.5.sp, fontWeight = FontWeight.Medium, color = color, maxLines = 1)
            }
        }
    }
}
