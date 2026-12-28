package ai.antigem.ui.components

import ai.antigem.data.debug.PerfMeter
import ai.antigem.data.debug.PerfProcess
import ai.antigem.i18n.L
import ai.antigem.theme.LocalWindowColors
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt

private fun pct(v: Float): String = if (v >= 10f) "${v.roundToInt()}%" else "%.1f%%".format(v)

private fun mb(bytes: Long): String = if (bytes >= 1L shl 30) "%.1f GB".format(bytes / (1L shl 30).toDouble())
    else "${bytes / (1L shl 20)} MB"

/**
 * Developer options → CPU & processes: a draggable pill with the CPU the app and what it started (bridge, agents,
 * tools) use; a tap opens every process with its CPU, memory and command. Only composed while it is on (MainActivity).
 */
@Composable
fun PerfMeterOverlay(window: android.view.Window) {
    // Only observe rendered frames while diagnostics are explicitly enabled. No synthetic frame loop.
    var timing by remember(window) { mutableStateOf("") }
    androidx.compose.runtime.DisposableEffect(window) {
        val samples = LongArray(120)
        var count = 0
        var last = android.os.SystemClock.elapsedRealtime()
        val listener = android.view.Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
            val duration = metrics.getMetric(android.view.FrameMetrics.TOTAL_DURATION)
            if (duration > 0) {
                samples[count % samples.size] = duration
                count++
            }
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - last >= 1500 && count >= 10) {
                val sorted = samples.copyOf(minOf(count, samples.size)).apply { sort() }
                val p95 = sorted[(sorted.size * 95 - 1) / 100] / 1_000_000f
                timing = "p95 ${p95.roundToInt()} ms"
                last = now
                count = 0
            }
        }
        window.addOnFrameMetricsAvailableListener(listener, android.os.Handler(android.os.Looper.getMainLooper()))
        onDispose { window.removeOnFrameMetricsAvailableListener(listener) }
    }
    val windowColors = LocalWindowColors.current
    val s by PerfMeter.sample.collectAsState()
    var open by rememberSaveable { mutableStateOf(false) }

    val density = LocalDensity.current
    val config = LocalConfiguration.current
    val maxX = with(density) { (config.screenWidthDp.dp - 120.dp).toPx() }
    val maxY = with(density) { (config.screenHeightDp.dp - 60.dp).toPx() }
    var x by remember { mutableFloatStateOf(with(density) { 12.dp.toPx() }) }
    var y by remember { mutableFloatStateOf(maxY * 0.3f) }

    val total = s.cpuApp + s.cpuOthers
    val cpuColor = when {
        total >= 50f -> windowColors.danger
        total >= 20f -> windowColors.warning
        else -> windowColors.editorText
    }

    Box(Modifier.fillMaxSize().zIndex(9998f)) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = windowColors.editorPanel.copy(alpha = 0.93f),
            border = BorderStroke(1.dp, cpuColor.copy(alpha = 0.45f)),
            shadowElevation = 6.dp,
            modifier = Modifier
                .offset { IntOffset(x.roundToInt(), y.roundToInt()) }
                .pointerInput(Unit) {
                    detectDragGestures { change, d ->
                        change.consume()
                        x = (x + d.x).coerceIn(0f, maxX.coerceAtLeast(0f))
                        y = (y + d.y).coerceIn(0f, maxY.coerceAtLeast(0f))
                    }
                }
                .clickable { open = !open }
        ) {
            Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "CPU ${pct(total)} (${pct(s.cpuApp)} + ${pct(s.cpuOthers)}) · ${L.components.perfMeter.processes(s.processes.size)}" +
                        if (timing.isEmpty()) "" else "\n${L.workspacePanel.frame} · $timing",
                    fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = cpuColor
                )
            }
        }

        if (open) ProcessPanel(s.processes, s.cpuApp, s.cpuOthers, s.cores, onClose = { open = false })
    }
}

@Composable
private fun ProcessPanel(processes: List<PerfProcess>, app: Float, others: Float, cores: Int, onClose: () -> Unit) {
    val windowColors = LocalWindowColors.current
    val config = LocalConfiguration.current
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = windowColors.editorPanel.copy(alpha = 0.97f),
        border = BorderStroke(1.dp, windowColors.editorText.copy(alpha = 0.12f)),
        shadowElevation = 10.dp,
        modifier = Modifier
            .statusBarsPadding()
            .padding(12.dp)
            .fillMaxWidth()
            .heightIn(max = (config.screenHeightDp * 0.6f).dp)
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        L.components.perfMeter.processes(processes.size),
                        fontSize = 14.sp, fontWeight = FontWeight.Bold, color = windowColors.editorText
                    )
                    Text(
                        "${L.components.perfMeter.app} ${pct(app)} · ${L.components.perfMeter.others} ${pct(others)}",
                        fontSize = 11.5.sp, fontFamily = FontFamily.Monospace, color = windowColors.editorMuted
                    )
                }
                TextButton(onClick = { PerfMeter.switchTo(false) }) { Text(L.components.perfMeter.turnOff, color = windowColors.danger) }
                TextButton(onClick = onClose) { Text(L.common.close) }
            }
            Text(
                L.components.perfMeter.note(cores),
                fontSize = 10.5.sp, lineHeight = 14.sp, color = windowColors.editorMuted,
                modifier = Modifier.padding(vertical = 6.dp)
            )
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(processes, key = { it.pid }) { p -> ProcessRow(p) }
            }
        }
    }
}

@Composable
private fun ProcessRow(p: PerfProcess) {
    val windowColors = LocalWindowColors.current
    // the whole command on a tap (long ones are cut to two lines)
    var full by remember { mutableStateOf(false) }
    val cpuColor = when {
        p.cpu >= 25f -> windowColors.danger
        p.cpu >= 5f -> windowColors.warning
        else -> windowColors.editorText
    }
    Column(Modifier.fillMaxWidth().clickable { full = !full }.padding(vertical = 2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                p.name + if (p.isApp) " (${L.components.perfMeter.thisApp})" else "",
                fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = windowColors.editorText,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
            )
            Text("${p.pid}", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = windowColors.editorMuted)
            Spacer(Modifier.width(10.dp))
            Text(mb(p.rssBytes), fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = windowColors.editorMuted)
            Spacer(Modifier.width(10.dp))
            Text(pct(p.cpu), fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = cpuColor)
        }
        Text(
            p.command,
            fontSize = 10.5.sp, lineHeight = 13.sp, fontFamily = FontFamily.Monospace,
            color = windowColors.editorText.copy(alpha = 0.7f),
            maxLines = if (full) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis
        )
    }
}
