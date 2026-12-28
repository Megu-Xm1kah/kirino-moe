package ai.antigem.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@Composable
internal fun Modifier.headerPress(
    enabled: Boolean = true,
    onClickLabel: String? = null,
    selected: Boolean? = null,
    onClick: () -> Unit
): Modifier {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val amount = remember { Animatable(0f) }
    LaunchedEffect(source) {
        source.interactions.collect { interaction ->
            when (interaction) {
                // Finish the short press even if a quick tap delivers both events together.
                is PressInteraction.Press -> amount.animateTo(1f, tween(65))
                is PressInteraction.Release, is PressInteraction.Cancel -> launch {
                    amount.animateTo(0f, spring(dampingRatio = .82f, stiffness = 560f))
                }
            }
        }
    }
    val target = if (selected == null) {
        clickable(source, indication = null, enabled = enabled, role = Role.Button,
            onClickLabel = onClickLabel, onClick = onClick)
    } else {
        selectable(selected, interactionSource = source, indication = null, enabled = enabled,
            role = Role.Tab, onClick = onClick)
    }
    // Transform only the artwork inside the stationary hit area.
    return target.then(if (focused) Modifier.border(2.dp, MaterialTheme.colorScheme.primary,
        RoundedCornerShape(12.dp)) else Modifier).graphicsLayer {
        scaleX = 1f - .065f * amount.value
        scaleY = scaleX
        alpha = (1f - .12f * amount.value).coerceIn(0f, 1f)
    }
}

@Composable
internal fun HeaderButton(onClick: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(modifier.size(48.dp).headerPress(onClick = onClick), contentAlignment = Alignment.Center) {
        content()
    }
}
