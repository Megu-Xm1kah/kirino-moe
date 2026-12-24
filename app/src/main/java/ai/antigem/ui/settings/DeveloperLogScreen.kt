package ai.antigem.ui.settings

import ai.antigem.data.debug.Troubleshoot
import ai.antigem.i18n.L
import ai.antigem.theme.LocalWindowColors
import ai.antigem.theme.ThemeColors
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The most lines kept (older ones drop off). */
private const val MAX_LINES = 3000
private val LEVELS = listOf('V', 'D', 'I', 'W', 'E')
// "12-07 10:00:00.123  1234  5678 I Tag: message" (logcat -v threadtime)
private val LEVEL_RE = Regex("""^\S+\s+\S+\s+\d+\s+\d+\s+([VDIWEFA])\s""")

private class LogLine(val text: String, val level: Char)

private fun levelRank(c: Char): Int = when (c) {
    'V' -> 0; 'D' -> 1; 'I' -> 2; 'W' -> 3; 'E', 'F', 'A' -> 4; else -> 2
}

/**
 * Developer options → App log: this app's own logcat (Android lets an app read its own lines), live. The reader runs
 * only while the page is open; lines come in batches a few times a second. A filter, a lowest level, pause, clear, and
 * share (with keys, e-mail and public IP addresses hidden).
 */
@Composable
internal fun DeveloperLogScreen(cardBg: Color, cardBorder: BorderStroke) {
    val windowColors = LocalWindowColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // not snapshot state: [version] says when they changed
    val lines = remember { ArrayDeque<LogLine>() }
    val incoming = remember { ArrayList<LogLine>() }
    var version by remember { mutableIntStateOf(0) }
    var paused by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf("") }
    var minLevel by remember { mutableStateOf('V') }
    var error by remember { mutableStateOf<String?>(null) }
    val process = remember { arrayOfNulls<Process>(1) }
    // the page is closing: the reader's stream ends on purpose, not an error
    val closing = remember { booleanArrayOf(false) }

    // the reader: the last 500 lines, then every new one
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            runCatching {
                val p = ProcessBuilder("logcat", "-v", "threadtime", "-T", "500", "--pid", android.os.Process.myPid().toString())
                    .redirectErrorStream(true).start()
                process[0] = p
                p.inputStream.bufferedReader().useLines { seq ->
                    for (raw in seq) {
                        val level = LEVEL_RE.find(raw)?.groupValues?.get(1)?.firstOrNull() ?: 'I'
                        synchronized(incoming) {
                            incoming.add(LogLine(raw, level))
                            if (incoming.size > MAX_LINES) incoming.subList(0, incoming.size - MAX_LINES).clear()
                        }
                    }
                }
            }.onFailure { if (!closing[0]) error = it.message ?: it.toString() }
        }
    }
    // the page closed: the reader's logcat ends (and with it the loop above)
    DisposableEffect(Unit) { onDispose { closing[0] = true; process[0]?.destroy() } }
    // new lines onto the screen a few times a second (held while paused)
    LaunchedEffect(paused) {
        while (!paused) {
            val batch = synchronized(incoming) { if (incoming.isEmpty()) null else ArrayList(incoming).also { incoming.clear() } }
            if (batch != null) {
                lines.addAll(batch)
                while (lines.size > MAX_LINES) lines.removeFirst()
                version++
            }
            delay(250)
        }
    }

    val shown = remember(version, filter, minLevel) {
        val q = filter.trim()
        val min = levelRank(minLevel)
        lines.filter { levelRank(it.level) >= min && (q.isEmpty() || it.text.contains(q, ignoreCase = true)) }
    }
    val listState = rememberLazyListState()
    // follows the end while it is there (scrolled up: stays put)
    val atEnd by remember { derivedStateOf { !listState.canScrollForward } }
    LaunchedEffect(shown) { if (atEnd && shown.isNotEmpty()) listState.scrollToItem(shown.lastIndex) }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
            value = filter,
            onValueChange = { filter = it },
            label = { Text(L.settings.developer.logs.filter) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            LEVELS.forEach { lv ->
                FilterChip(selected = minLevel == lv, onClick = { minLevel = lv }, label = { Text(lv.toString(), fontFamily = FontFamily.Monospace) })
            }
            TextButton(onClick = { paused = !paused }) { Text(if (paused) L.settings.developer.logs.resume else L.common.pause) }
            TextButton(onClick = { lines.clear(); version++ }) { Text(L.common.clear) }
            TextButton(onClick = { scope.launch { shareLog(context, shown.joinToString("\n") { it.text }) } }) { Text(L.common.share) }
        }
        Text(
            "${L.settings.developer.logs.lines(shown.size)} · ${L.settings.developer.logs.shareNote}",
            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
        )
        Card(
            modifier = Modifier.fillMaxWidth().weight(1f),
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(containerColor = cardBg),
            border = cardBorder
        ) {
            when {
                error != null -> Message(L.settings.developer.logs.failed(error))
                shown.isEmpty() -> Message(if (lines.isEmpty()) L.settings.developer.logs.empty else L.settings.developer.logs.noMatch)
                else -> SelectionContainer {
                    LazyColumn(state = listState, modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 6.dp)) {
                        items(shown) { line ->
                            Text(
                                line.text,
                                fontSize = 10.5.sp,
                                lineHeight = 14.sp,
                                fontFamily = FontFamily.Monospace,
                                color = levelColor(line.level, windowColors),
                                modifier = Modifier.padding(vertical = 1.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Message(text: String) {
    Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
        Text(text, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
    }
}

@Composable
private fun levelColor(level: Char, colors: ThemeColors): Color = when (level) {
    'E', 'F', 'A' -> colors.danger
    'W' -> colors.warning
    'I' -> MaterialTheme.colorScheme.onSurface
    'D' -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f)
    else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
}

/** The lines as a .txt file to another app, scrubbed first (as the troubleshoot report). */
private suspend fun shareLog(context: Context, text: String) {
    val file = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "devlog").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        File(dir, "antigem-log-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())}.txt").apply {
            writeText(Troubleshoot.scrubForShare(context, text))
        }
    }
    val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, file.name)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(send, L.common.share).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
