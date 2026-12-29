package ai.antigem.ui.models

import ai.antigem.data.agent.ModelProfile
import ai.antigem.domain.model.AgentKind
import ai.antigem.i18n.L
import ai.antigem.ui.drawer.FocusMenu
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddComment
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Stable
internal class ModelProfileState(
    private val read: () -> ModelProfile,
    private val write: (String, String?) -> Unit,
    private val effortsProvider: () -> List<String>
) {
    private var raw by mutableStateOf(read())

    val profile: ModelProfile
        get() = ModelProfile(raw.mode, raw.effort?.takeIf { it in effortsProvider() })

    fun save(field: String, value: String?) {
        write(field, value)
        raw = read()
    }
}

@Composable
internal fun rememberModelProfile(
    kind: AgentKind,
    id: String,
    efforts: List<String>
): ModelProfileState {
    val context = LocalContext.current
    val currentEfforts by rememberUpdatedState(efforts)
    return remember(context, kind, id) {
        ModelProfileState(
            read = { ModelProfile.read(context, kind, id) },
            write = { field, value -> ModelProfile.save(context, kind, id, field, value) },
            effortsProvider = { currentEfforts }
        )
    }
}

/**
 * Compact per-model default controls (`Mode`, `Thinking`, and optional `New chat`) rendered inside a model card.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ModelDefaultsRow(
    state: ModelProfileState,
    modes: List<String>,
    efforts: List<String>,
    accent: Color,
    effortNames: Map<String, String> = emptyMap(),
    enabled: Boolean = true,
    newChat: ((ModelProfile) -> Unit)? = null,
    note: String? = null,
    modifier: Modifier = Modifier
) {
    if (modes.isEmpty() && efforts.isEmpty()) return
    var menu by remember(state) { mutableStateOf("") }
    val profile = state.profile
    val mode = profile.mode
    val effort = profile.effort

    Column(modifier.fillMaxWidth()) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (modes.isNotEmpty()) {
                val display = mode ?: L.chat.profile.keep
                val highlighted = mode != null && mode != "build" && mode != "default"
                Box {
                    ProfileChip(
                        icon = modeIcon(mode),
                        text = "${L.chat.profile.mode} · $display",
                        accent = accent,
                        highlighted = highlighted,
                        enabled = enabled,
                        showChevron = true,
                        onClick = { menu = "mode" }
                    )
                    if (menu == "mode") {
                        FocusMenu(expanded = true, onDismissRequest = { menu = "" }) {
                            val choices: List<String?> = (listOf(null, "") + modes).distinct()
                            for (choice in choices) {
                                val name = when (choice) {
                                    null -> L.common.auto
                                    "" -> L.chat.profile.keep
                                    else -> choice
                                }
                                val isCurrent = when (choice) {
                                    "" -> mode == null
                                    null -> false
                                    else -> choice == mode
                                }
                                DropdownMenuItem(
                                    leadingIcon = {
                                        Icon(
                                            imageVector = modeIcon(choice?.ifBlank { null }),
                                            contentDescription = null,
                                            tint = if (isCurrent) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    },
                                    text = { Text(name) },
                                    trailingIcon = if (isCurrent) {
                                        { Icon(Icons.Outlined.Check, null, tint = accent, modifier = Modifier.size(16.dp)) }
                                    } else null,
                                    onClick = {
                                        state.save("mode", choice)
                                        menu = ""
                                    }
                                )
                            }
                        }
                    }
                }
            }
            if (efforts.isNotEmpty()) {
                val effortAccent = if (LocalCompactModelPicker.current) ai.antigem.theme.LocalWindowColors.current.accentAlt else accent
                val display = effort?.let { effortNames[it] ?: it } ?: L.common.auto
                Box {
                    ProfileChip(
                        icon = Icons.Outlined.Psychology,
                        text = "${L.chat.profile.effort} · $display",
                        accent = effortAccent,
                        highlighted = effort != null,
                        enabled = enabled,
                        showChevron = true,
                        onClick = { menu = "effort" }
                    )
                    if (menu == "effort") {
                        FocusMenu(expanded = true, onDismissRequest = { menu = "" }) {
                            val choices: List<String?> = (listOf<String?>(null) + efforts).distinct()
                            for (choice in choices) {
                                val name = choice?.let { effortNames[it] ?: it } ?: L.common.auto
                                val isCurrent = choice == effort
                                DropdownMenuItem(
                                    text = { Text(name) },
                                    trailingIcon = if (isCurrent) {
                                        { Icon(Icons.Outlined.Check, null, tint = effortAccent, modifier = Modifier.size(16.dp)) }
                                    } else null,
                                    onClick = {
                                        state.save("effort", choice)
                                        menu = ""
                                    }
                                )
                            }
                        }
                    }
                }
            }
            if (mode == "notools" && newChat != null) {
                ProfileChip(
                    icon = Icons.Outlined.AddComment,
                    text = L.chat.screen.newChat,
                    accent = accent,
                    highlighted = true,
                    enabled = enabled,
                    showChevron = false,
                    onClick = { newChat(profile) }
                )
            }
        }
        if (!note.isNullOrBlank()) {
            Spacer(Modifier.height(5.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Outlined.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f),
                    modifier = Modifier.size(12.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = note,
                    fontSize = 10.5.sp,
                    lineHeight = 14.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun ProfileChip(
    icon: ImageVector,
    text: String,
    accent: Color,
    highlighted: Boolean,
    enabled: Boolean,
    showChevron: Boolean,
    onClick: () -> Unit
) {
    val compact = LocalCompactModelPicker.current
    val containerColor = when {
        highlighted -> accent.copy(alpha = if (enabled) 0.14f else 0.07f)
        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 0.06f else 0.03f)
    }
    val borderColor = when {
        highlighted -> accent.copy(alpha = if (enabled) 0.34f else 0.16f)
        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 0.10f else 0.05f)
    }
    val contentColor = when {
        highlighted -> accent.copy(alpha = if (enabled) 1f else 0.45f)
        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 0.78f else 0.38f)
    }
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(if (compact) 10.dp else 8.dp),
        color = containerColor,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Row(
            modifier = Modifier.heightIn(min = if (compact) 32.dp else 0.dp).padding(
                start = 7.dp,
                end = if (showChevron) 4.dp else 7.dp,
                top = 4.dp,
                bottom = 4.dp
            ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, contentDescription = null, tint = contentColor, modifier = Modifier.size(if (compact) 15.dp else 13.dp))
            Spacer(Modifier.width(4.dp))
            Text(
                text = text,
                fontSize = if (compact) 12.sp else 11.sp,
                lineHeight = if (compact) 16.sp else 14.sp,
                fontWeight = FontWeight.Medium,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (showChevron) {
                Spacer(Modifier.width(2.dp))
                Icon(
                    Icons.Outlined.KeyboardArrowDown,
                    contentDescription = null,
                    tint = contentColor.copy(alpha = 0.7f),
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}

private fun modeIcon(mode: String?): ImageVector = when (mode) {
    "plan" -> Icons.Outlined.Lightbulb
    "build" -> Icons.Outlined.SmartToy
    "notools" -> Icons.Outlined.ChatBubbleOutline
    null, "default" -> Icons.Outlined.Tune
    else -> Icons.Outlined.Psychology
}
