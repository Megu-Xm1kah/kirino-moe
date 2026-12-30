package ai.antigem.ui.components

import ai.antigem.i18n.L
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import ai.antigem.ui.teams.readableAccentOn
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val HarnessMode = Color(0xFF45D9D0)
internal val HarnessPermission = Color(0xFFFFBA58)
internal val HarnessEffort = Color(0xFFB59AFF)

@Composable
internal fun harnessSurface(active: Boolean = false): Color {
    val scheme = MaterialTheme.colorScheme
    return scheme.onSurface.copy(alpha = if (active) 0.065f else 0.045f).compositeOver(scheme.background)
}

@Composable
internal fun harnessBorder(accent: Color? = null) = BorderStroke(
    1.dp,
    accent?.copy(alpha = 0.22f) ?: MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
)

internal val LocalCompactHarness = staticCompositionLocalOf { false }

@Composable
internal fun CompactContextMeter(fraction: Double?, fresh: Boolean, restored: Boolean = false, onClick: () -> Unit) {
    val tint = Color(0xFF65E6B6)
    val prefix = if (restored) "~" else ""
    val percent = fraction?.let { (it * 100).toInt() }
    val text = when {
        percent != null -> "${L.common.context} $prefix$percent%"
        fresh -> "${L.dsh.chatUi.context} ${L.notes.screen.new}"
        else -> "${L.dsh.chatUi.context} —"
    }
    val description = percent?.let { prefix + L.chat.agyChatControls.contextPercent(it) } ?: text
    val background = harnessSurface()
    val foreground = tint.copy(alpha = 1f).readableAccentOn(background)
    Box(
        Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).clickable(
            enabled = !ai.antigem.ui.chat.LocalStudioReadOnly.current, role = Role.Button, onClick = onClick
        ),
        contentAlignment = Alignment.Center
    ) {
        Row(
            Modifier.clearAndSetSemantics { contentDescription = description }
                .background(background, RoundedCornerShape(50))
                .border(harnessBorder(), RoundedCornerShape(50))
                .heightIn(min = 32.dp).padding(horizontal = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            CircularProgressIndicator(
                progress = { (fraction ?: 0.0).toFloat().coerceIn(0f, 1f) },
                modifier = Modifier.size(16.dp),
                color = foreground,
                trackColor = foreground.copy(alpha = 0.28f),
                strokeWidth = 2.dp
            )
            Text(
                text, color = foreground, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
            )
        }
    }
}
