package ai.antigem.ui.components

import ai.antigem.theme.LocalWindowColors
import ai.antigem.ui.claude.usageColor
import ai.antigem.ui.teams.readableAccentOn
import androidx.compose.foundation.background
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val LocalCompactHarness = staticCompositionLocalOf { false }

@Composable
internal fun CompactContextMeter(fraction: Double, label: String, onClick: () -> Unit) {
    val tint = usageColor(fraction, LocalWindowColors.current)
    val background = tint.copy(alpha = 0.10f).compositeOver(MaterialTheme.colorScheme.background)
    val foreground = tint.copy(alpha = 1f).readableAccentOn(background)
    Box(
        Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Row(
            Modifier.background(background, RoundedCornerShape(10.dp))
                .heightIn(min = 32.dp).padding(horizontal = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            CircularProgressIndicator(
                progress = { fraction.toFloat().coerceIn(0f, 1f) },
                modifier = Modifier.size(15.dp),
                color = foreground,
                trackColor = tint.copy(alpha = 0.2f),
                strokeWidth = 2.dp
            )
            Text(
                label, color = foreground, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
            )
        }
    }
}
