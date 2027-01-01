package ai.antigem.ui.components

import ai.antigem.data.clipboard.SafeClipboard
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DataObject
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.Functions
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.AttachMoney
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Tag
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import ai.antigem.ui.drawer.FocusSheet as ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.domain.model.TokenUsage
import ai.antigem.theme.LocalWindowColors
import ai.antigem.i18n.L

/** The model name as the usage pill shows it (short); the sheet shows the full id. */
fun shortModelName(model: String): String = model.substringAfterLast('/').removePrefix("claude-")

private fun grouped(n: Int): String = String.format(java.util.Locale.US, "%,d", n)

@Composable
private fun ApiCallMetric(icon: ImageVector, tokens: Int, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        Icon(icon, null, tint = color, modifier = Modifier.size(13.dp))
        Text(grouped(tokens), fontSize = 12.sp, fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold, color = color, maxLines = 1, softWrap = false)
    }
}

private fun durationText(ms: Long): String = when {
    ms < 1000 -> "$ms ms"
    ms < 60_000 -> String.format(java.util.Locale.US, "%.1f s", ms / 1000.0)
    else -> L.components.tokenUsageDetails.valueMinValue2S(ms / 60_000, (ms % 60_000) / 1000)
}

/**
 * Details of one reply's usage (tap the token pill under a reply): the full model id, input / output / cache tokens,
 * time and cost. Same for every agent; values an agent does not report are left out.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TokenUsageDetailsSheet(usage: TokenUsage, onViewPayload: (() -> Unit)?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val muted = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
    val c = LocalWindowColors.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        // full height while TalkBack is on (half height as before otherwise)
        sheetState = ai.antigem.ui.components.rememberSheetStateFullUnderTalkBack(),
        containerColor = MaterialTheme.colorScheme.background,
        tonalElevation = 0.dp,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(bottom = 22.dp).navigationBarsPadding()) {
            Text(L.components.tokenUsageDetails.replyDetails, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Text(if (usage.isEstimated) L.components.tokenUsageDetails.tokenCountsAreEstimates else L.components.tokenUsageDetails.whatThisReplyUsed, fontSize = 12.sp, color = muted)
            Spacer(Modifier.height(14.dp))

            // model: full id, selectable, with a copy button
            usage.model?.takeIf { it.isNotBlank() }?.let { model ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(Modifier.padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(c.accentAlt.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
                            Icon(Icons.Outlined.Memory, null, tint = c.accentAlt, modifier = Modifier.size(19.dp))
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(L.components.tokenUsageDetails.model, fontSize = 11.sp, color = muted)
                            SelectionContainer {
                                Text(model.substringAfter('/').takeIf { model.contains('/') } ?: model, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace)
                            }
                            if (model.contains('/')) Text(L.components.tokenUsageDetails.providerSubstringbefore(model.substringBefore('/')), fontSize = 11.5.sp, color = muted)
                        }
                        IconButton(onClick = {
                            if (SafeClipboard.copy(context, "Model", model)) Toast.makeText(context, L.components.tokenUsageDetails.modelNameCopied, Toast.LENGTH_SHORT).show()
                        }) { Icon(Icons.Outlined.ContentCopy, L.components.tokenUsageDetails.copyModelName, tint = muted, modifier = Modifier.size(18.dp)) }
                    }
                }
                Spacer(Modifier.height(10.dp))
            }

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 6.dp)) {
                    val totalInput = usage.promptTokens.toLong() + usage.cachedTokens.toLong() + usage.cacheCreationTokens.toLong()
                    val cachePct = if (usage.cachedTokens > 0 && totalInput > 0L) {
                        ((usage.cachedTokens.toDouble() / totalInput.toDouble()) * 100.0).toInt().coerceIn(0, 100)
                    } else 0
                    val rows = buildList<Triple<ImageVector, Pair<String, String>, Color>> {
                        add(Triple(Icons.Outlined.ArrowDownward, L.components.tokenUsageDetails.inputTokens to grouped(usage.promptTokens), c.info))
                        add(Triple(Icons.Outlined.ArrowUpward, L.components.tokenUsageDetails.outputTokens to grouped(usage.outputTokens), c.success))
                        // the thinking part of the output, when the agent counts it apart
                        if (usage.reasoningTokens > 0) add(Triple(Icons.Outlined.Psychology, L.components.tokenUsageDetails.reasoningTokens to grouped(usage.reasoningTokens), c.success))
                        if (usage.cachedTokens > 0) {
                            add(Triple(Icons.Outlined.Bolt, L.components.tokenUsageDetails.cacheRead to if (usage.isAcpTurn) grouped(usage.cachedTokens) else L.components.tokenUsageDetails.groupedPctOfTheInput(grouped(usage.cachedTokens), cachePct), c.warning))
                        }
                        if (usage.cacheCreationTokens > 0) add(Triple(Icons.Outlined.Save, L.components.tokenUsageDetails.cacheWrite to grouped(usage.cacheCreationTokens), c.warning))
                        val total = usage.totalTokens.takeIf { it > 0 }
                            ?: (usage.promptTokens + usage.outputTokens + usage.cachedTokens + usage.cacheCreationTokens)
                        if (!usage.isAcpTurn || usage.totalTokens > 0) add(Triple(Icons.Outlined.Functions, L.components.tokenUsageDetails.total to grouped(total), MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f)))
                        if (usage.durationMs > 0) add(Triple(Icons.Outlined.Schedule, L.components.tokenUsageDetails.time to durationText(usage.durationMs), MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f)))
                        usage.costUsd?.takeIf { it > 0 }?.let { add(Triple(Icons.Outlined.AttachMoney, L.components.tokenUsageDetails.cost to formatCostFull(it), c.accentTeal)) }
                        // how the reply ended and was made (Claude history): plain rows, like Total and Time
                        val plain = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f)
                        usage.stopReason?.takeIf { it.isNotBlank() }?.let { add(Triple(Icons.Outlined.Flag, L.components.tokenUsageDetails.stopReason to it, plain)) }
                        usage.permissionMode?.takeIf { it.isNotBlank() }?.let { add(Triple(Icons.Outlined.Shield, L.components.tokenUsageDetails.permissionMode to it, plain)) }
                        if (usage.requestIds.isNotEmpty()) add(Triple(Icons.Outlined.Tag, L.components.tokenUsageDetails.apiRequests to
                            (usage.requestIds.size.toString() + " · " + usage.requestIds.last()), plain))
                    }
                    rows.forEachIndexed { i, (icon, kv, color) ->
                        if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f))
                        Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(icon, null, tint = color, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(10.dp))
                            Text(kv.first, fontSize = 13.5.sp, modifier = Modifier.weight(1f))
                            Text(kv.second, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
            }

            // each API call of the reply (a reply that ran tools made several)
            if (usage.apiCalls.size > 1) {
                Spacer(Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp).heightIn(max = 260.dp).verticalScroll(rememberScrollState())) {
                        Text(L.components.tokenUsageDetails.eachApiCall(usage.apiCalls.size), fontSize = 12.sp, color = muted, modifier = Modifier.padding(bottom = 4.dp))
                        usage.apiCalls.forEachIndexed { i, call ->
                            if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f))
                            // a row reads like the reply's footer: the same signs and colours
                            val spoken = L.components.tokenUsageDetails.apiCallLine(grouped(call.input), grouped(call.output), grouped(call.cacheRead)) +
                                (if (call.cacheWrite > 0) L.components.tokenUsageDetails.apiCallCacheWrite(grouped(call.cacheWrite)) else "")
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 6.dp).clearAndSetSemantics { contentDescription = "#${i + 1} $spoken" },
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text("#${i + 1}", fontSize = 12.sp, color = muted, fontFamily = FontFamily.Monospace, modifier = Modifier.width(30.dp))
                                ApiCallMetric(Icons.Outlined.ArrowDownward, call.input, c.info)
                                ApiCallMetric(Icons.Outlined.ArrowUpward, call.output, c.success)
                                if (call.cacheRead > 0) {
                                    ApiCallMetric(Icons.Outlined.Bolt, call.cacheRead, c.warning)
                                }
                                if (call.cacheWrite > 0) {
                                    ApiCallMetric(Icons.Outlined.Save, call.cacheWrite, muted)
                                }
                                Spacer(Modifier.weight(1f))
                                call.cost?.takeIf { it > 0 }?.let {
                                    Text(formatCostFull(it), fontSize = 12.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, color = c.accentTeal, maxLines = 1, softWrap = false)
                                }
                            }
                        }
                    }
                }
            }

            if (onViewPayload != null) {
                Spacer(Modifier.height(12.dp))
                OutlinedButton(onClick = { onDismiss(); onViewPayload() }, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Outlined.DataObject, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(L.components.tokenUsageDetails.viewRawPayload)
                }
            }
        }
    }
}
