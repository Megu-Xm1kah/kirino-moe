package ai.antigem.companion.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.i18n.L
import ai.antigem.theme.LocalWindowColors
import ai.antigem.ui.components.a11yMinTouchTarget

/**
 * A companion session is live while it still has a harness or model identity. Blank rows mean the
 * runtime has not reported a live session yet, so the sheet shows the inactive identity state.
 */
internal fun companionSessionActive(harness: String, model: String): Boolean =
    harness.isNotBlank() || model.isNotBlank()

/** Trims a live info value and falls back to [fallback] (usually the themed "unknown" label). */
internal fun companionInfoValue(raw: String, fallback: String): String =
    raw.trim().ifEmpty { fallback }

/** True when at least one long-term memory category holds an entry. */
internal fun companionHasMemory(
    preferences: Int,
    relationships: Int,
    ongoing: Int,
    episodes: Int
): Boolean = preferences > 0 || relationships > 0 || ongoing > 0 || episodes > 0

/**
 * Collapsible live info panel under the sheet header: identity and session status with a reset action,
 * live workspace counts, today's runtime digest, and memory category sizes. Everything is read from
 * [LocalCompanionSidebarState]; values are rendered as plain labels only (no snapshot text is echoed).
 * Expansion is smooth unless the system asks for reduced motion, in which case it snaps open and shut.
 */
@Composable
internal fun CompanionInfoPanel(
    state: CompanionSidebarState,
    visible: Boolean,
    expanded: Boolean,
    maxHeight: Dp,
    accent: Color,
    reducedMotion: Boolean,
    talkBackOn: Boolean,
    onResetSession: (() -> Unit)?
) {
    AnimatedVisibility(
        visible = visible,
        enter = if (reducedMotion) {
            EnterTransition.None
        } else {
            fadeIn(tween(140)) + expandVertically(tween(180))
        },
        exit = if (reducedMotion) {
            ExitTransition.None
        } else {
            fadeOut(tween(120)) + shrinkVertically(tween(160))
        }
    ) {
        CompanionInfoCard(
            state = state,
            expanded = expanded,
            maxHeight = maxHeight,
            accent = accent,
            talkBackOn = talkBackOn,
            onResetSession = onResetSession
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CompanionInfoCard(
    state: CompanionSidebarState,
    expanded: Boolean,
    maxHeight: Dp,
    accent: Color,
    talkBackOn: Boolean,
    onResetSession: (() -> Unit)?
) {
    val windowColors = LocalWindowColors.current
    val unknown = L.settings.companionSheet.infoUnknown
    val active = companionSessionActive(state.harness, state.model)
    val statusColor = if (active) windowColors.success else windowColors.textSecondary
    val digest = state.digest.trim()
    val hasMemory = companionHasMemory(
        preferences = state.preferences,
        relationships = state.relationships,
        ongoing = state.ongoing,
        episodes = state.episodes
    )
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .heightIn(max = maxHeight),
        shape = RoundedCornerShape(14.dp),
        color = accent.copy(alpha = 0.06f).compositeOver(windowColors.background.copy(alpha = 0.85f)),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.22f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            CompanionInfoSection(L.settings.companionSheet.infoIdentity, accent) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .padding(end = 6.dp)
                            .size(7.dp)
                            .background(statusColor, CircleShape)
                    )
                    Text(
                        text = L.settings.companionSheet.infoSession,
                        fontSize = 11.5.sp,
                        color = windowColors.textSecondary
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (active) L.settings.companionSheet.infoActive else L.settings.companionSheet.infoInactive,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = statusColor,
                        maxLines = 1,
                        modifier = Modifier.weight(1f)
                    )
                    if (onResetSession != null) {
                        TextButton(
                            onClick = onResetSession,
                            modifier = Modifier.a11yMinTouchTarget(talkBackOn),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                        ) {
                            Text(
                                text = L.settings.companionSheet.infoNewSession,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = accent,
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            CompanionInfoSection(L.settings.companionSheet.infoWorkspace, accent) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CompanionInfoPill(L.settings.companionSheet.infoAgents, state.runningAgents, windowColors.primary)
                    CompanionInfoPill(L.settings.companionSheet.infoWorkers, state.runningWorkers, windowColors.textSecondary)
                    CompanionInfoPill(L.settings.companionSheet.infoApprovals, state.approvals, windowColors.warning)
                    CompanionInfoPill(L.settings.companionSheet.infoQuestions, state.questions, windowColors.warning)
                }
            }

            CompanionInfoSection(L.settings.companionSheet.infoRuntime, accent) {
                CompanionInfoRow(L.settings.companionSheet.infoScreen, companionInfoValue(state.screen, unknown))
                CompanionInfoRow(L.settings.companionSheet.infoProject, companionInfoValue(state.project, unknown))
                CompanionInfoRow(L.settings.companionSheet.infoHarness, companionInfoValue(state.harness, unknown))
                CompanionInfoRow(L.settings.companionSheet.infoModel, companionInfoValue(state.model, unknown))
                CompanionInfoRow(L.settings.companionSheet.infoEffort, companionInfoValue(state.effort, unknown))
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(8.dp),
                    color = windowColors.fill.copy(alpha = 0.55f)
                ) {
                    SelectionContainer {
                        Text(
                            text = digest.ifEmpty { L.settings.companionSheet.infoEmptyRuntime },
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.5.sp,
                            lineHeight = 14.sp,
                            color = if (digest.isEmpty()) {
                                windowColors.textSecondary
                            } else {
                                windowColors.onBackground.copy(alpha = 0.9f)
                            },
                            maxLines = if (expanded) 8 else 5,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                        )
                    }
                }
            }

            CompanionInfoSection(L.settings.companionSheet.infoMemory, accent) {
                if (!hasMemory) {
                    Text(
                        text = L.settings.companionSheet.infoNoMemory,
                        fontSize = 11.5.sp,
                        color = windowColors.textSecondary
                    )
                } else {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        CompanionInfoPill(L.settings.companionSheet.infoPreferences, state.preferences, windowColors.primary)
                        CompanionInfoPill(L.settings.companionSheet.infoRelationships, state.relationships, windowColors.accentAlt)
                        CompanionInfoPill(L.settings.companionSheet.infoOngoing, state.ongoing, windowColors.success)
                        CompanionInfoPill(L.settings.companionSheet.infoEpisodes, state.episodes, windowColors.info)
                    }
                }
            }
        }
    }
}

@Composable
private fun CompanionInfoSection(
    title: String,
    accent: Color,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = title,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.8.sp,
            color = accent.copy(alpha = 0.9f),
            maxLines = 1,
            modifier = Modifier.semantics { heading() }
        )
        content()
    }
}

@Composable
private fun CompanionInfoRow(label: String, value: String) {
    val windowColors = LocalWindowColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            fontSize = 11.5.sp,
            color = windowColors.textSecondary,
            maxLines = 1
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = value,
            fontSize = 12.sp,
            color = windowColors.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun CompanionInfoPill(label: String, count: Int, tint: Color) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = tint.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, tint.copy(alpha = 0.25f))
    ) {
        Text(
            text = "$label $count",
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = tint,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
        )
    }
}
