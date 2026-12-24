package ai.antigem.ui.settings.chroot

import ai.antigem.theme.LocalWindowColors
import ai.antigem.ui.components.mergedIntoRow
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** A section card of the chroot pages. */
@Composable
internal fun ChrootSection(
    title: String,
    subtitle: String? = null,
    icon: ImageVector? = null,
    tint: Color = Color.Unspecified,
    cardBg: Color = Color.Unspecified,
    border: BorderStroke? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val windowColors = LocalWindowColors.current
    val resolvedTint = if (tint == Color.Unspecified) windowColors.primary else tint
    val resolvedCardBg = if (cardBg == Color.Unspecified) windowColors.card else cardBg
    val resolvedBorder = border ?: BorderStroke(1.dp, windowColors.border.copy(alpha = 0.6f))
    Surface(shape = RoundedCornerShape(16.dp), color = resolvedCardBg, border = resolvedBorder, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (icon != null) {
                    Box(
                        Modifier.size(32.dp).clip(RoundedCornerShape(9.dp)).background(resolvedTint.copy(alpha = 0.13f)),
                        contentAlignment = Alignment.Center
                    ) { Icon(icon, null, tint = resolvedTint, modifier = Modifier.size(18.dp)) }
                    Spacer(Modifier.width(10.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(title, fontSize = 14.5.sp, fontWeight = FontWeight.Bold, color = windowColors.onBackground)
                    if (subtitle != null) Text(subtitle, fontSize = 11.5.sp, lineHeight = 15.sp, color = windowColors.textSecondary)
                }
            }
            Spacer(Modifier.padding(top = 10.dp))
            content()
        }
    }
}

@Composable
internal fun ChrootRadioRow(
    title: String,
    description: String? = null,
    selected: Boolean,
    enabled: Boolean = true,
    tag: String? = null,
    tagColor: Color = Color.Unspecified,
    onClick: () -> Unit
) {
    val windowColors = LocalWindowColors.current
    val resolvedTagColor = if (tagColor == Color.Unspecified) windowColors.success else tagColor
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.Top
    ) {
        RadioButton(selected = selected, onClick = onClick, enabled = enabled,
            colors = RadioButtonDefaults.colors(selectedColor = windowColors.primary))
        Column(Modifier.weight(1f).padding(top = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold,
                    color = if (enabled) windowColors.onBackground else windowColors.textSecondary,
                    modifier = Modifier.weight(1f, fill = false))
                if (tag != null) {
                    Spacer(Modifier.width(6.dp))
                    ChrootTag(tag, resolvedTagColor)
                }
            }
            if (description != null) Text(description, fontSize = 11.5.sp, lineHeight = 15.sp, color = windowColors.textSecondary)
        }
    }
}

@Composable
internal fun ChrootTag(text: String, color: Color) {
    Box(Modifier.clip(RoundedCornerShape(5.dp)).background(color.copy(alpha = 0.15f)).padding(horizontal = 6.dp, vertical = 1.dp)) {
        Text(text, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = color)
    }
}

@Composable
internal fun ChrootSwitchRow(
    title: String,
    description: String? = null,
    checked: Boolean,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit
) {
    val windowColors = LocalWindowColors.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(enabled = enabled) { onChange(!checked) }
            .semantics { role = Role.Switch; toggleableState = ToggleableState(checked) }
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold,
                color = if (enabled) windowColors.onBackground else windowColors.textSecondary)
            if (description != null) Text(description, fontSize = 11.5.sp, lineHeight = 15.sp, color = windowColors.textSecondary)
        }
        Spacer(Modifier.width(10.dp))
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled,
            colors = SwitchDefaults.colors(checkedTrackColor = windowColors.primary), modifier = Modifier.mergedIntoRow())
    }
}

@Composable
internal fun ChrootKeyValue(label: String, value: String, valueColor: Color = Color.Unspecified, mono: Boolean = false) {
    val windowColors = LocalWindowColors.current
    val resolvedValueColor = if (valueColor == Color.Unspecified) windowColors.onBackground else valueColor
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.Top) {
        Text(label, fontSize = 12.sp, color = windowColors.textSecondary, modifier = Modifier.width(110.dp))
        Text(value, fontSize = 12.sp, color = resolvedValueColor, fontWeight = FontWeight.Medium,
            fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default, modifier = Modifier.weight(1f))
    }
}

@Composable
internal fun ChrootNote(text: String, color: Color = Color.Unspecified) {
    val windowColors = LocalWindowColors.current
    val resolvedColor = if (color == Color.Unspecified) windowColors.textSecondary else color
    Text(text, fontSize = 11.5.sp, lineHeight = 15.sp, color = resolvedColor, modifier = Modifier.padding(top = 4.dp))
}

/** A scrolling log (monospace), following its end. */
@Composable
internal fun ChrootLog(lines: List<String>, maxHeight: Int = 260) {
    val windowColors = LocalWindowColors.current
    val scroll = rememberScrollState()
    LaunchedEffect(lines.size) { scroll.scrollTo(scroll.maxValue) }
    Surface(shape = RoundedCornerShape(10.dp), color = windowColors.codeBg, modifier = Modifier.fillMaxWidth()) {
        Box(Modifier.heightIn(max = maxHeight.dp).verticalScroll(scroll).horizontalScroll(rememberScrollState()).padding(10.dp)) {
            Text(
                lines.takeLast(400).joinToString("\n").ifEmpty { "…" },
                fontSize = 10.5.sp, lineHeight = 14.sp, fontFamily = FontFamily.Monospace, color = windowColors.codeText
            )
        }
    }
}

internal fun formatKb(kb: Long): String = when {
    kb >= 1024L * 1024L -> "%.2f GB".format(kb / 1024.0 / 1024.0)
    kb >= 1024L -> "%.1f MB".format(kb / 1024.0)
    else -> "$kb KB"
}

internal fun formatBytes(bytes: Long): String = formatKb(bytes / 1024)

internal val chrootColumnSpacing = Arrangement.spacedBy(14.dp)
