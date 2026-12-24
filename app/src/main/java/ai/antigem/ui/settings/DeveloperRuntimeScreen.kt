package ai.antigem.ui.settings

import ai.antigem.BuildConfig
import ai.antigem.i18n.L
import ai.antigem.theme.LocalWindowColors
import ai.antigem.ui.components.bouncyVerticalScroll
import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.SystemClock
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Lan
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/** One measurement of the running app (taken off the main thread when the page opens, and on Refresh). */
private class RuntimeSnapshot(
    val app: List<Pair<String, String>>,
    val memory: List<Pair<String, String>>,
    val process: List<Pair<String, String>>,
    val ports: List<Int>,
)

/**
 * Developer options → Runtime info: the app's memory, threads, open files, listening ports, WebView and the size of its
 * folders. Nothing runs until the page is open; folder sizes only on Measure (walking the Linux environment takes a while).
 */
@Composable
internal fun DeveloperRuntimeScreen(cardBg: Color, cardBorder: BorderStroke) {
    val windowColors = LocalWindowColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var snapshot by remember { mutableStateOf<RuntimeSnapshot?>(null) }
    var folders by remember { mutableStateOf<List<Pair<String, Long>>?>(null) }
    var measuring by remember { mutableStateOf(false) }

    LaunchedEffect(tick) {
        snapshot = withContext(Dispatchers.Default) { runCatching { measure(context) }.getOrNull() }
    }

    Column(
        Modifier.fillMaxSize().bouncyVerticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = { tick++ }) { Text(L.common.refresh) }
        }
        val s = snapshot
        if (s == null) {
            CircularProgressIndicator(Modifier.size(28.dp).align(Alignment.CenterHorizontally), strokeWidth = 2.5.dp)
        } else {
            InfoCard(cardBg, cardBorder, Icons.Outlined.Info, L.settings.developer.runtime.app, s.app)
            InfoCard(cardBg, cardBorder, Icons.Outlined.Memory, L.settings.developer.runtime.memory, s.memory)
            InfoCard(cardBg, cardBorder, Icons.Outlined.Settings, L.settings.developer.runtime.process, s.process)
            InfoCard(cardBg, cardBorder, Icons.Outlined.Lan, L.settings.developer.runtime.ports,
                listOf("127.0.0.1" to if (s.ports.isEmpty()) L.settings.developer.runtime.none else s.ports.joinToString(", ")))
        }
        DevCard(cardBg, cardBorder) {
            DevCardTitle(Icons.Outlined.Folder, L.settings.developer.runtime.folders)
            val f = folders
            if (f == null) {
                Text(L.settings.developer.runtime.foldersHint, fontSize = 11.5.sp, lineHeight = 15.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
            } else {
                f.forEach { (name, size) -> InfoRow(name, formatBytes(size)) }
            }
            TextButton(
                onClick = {
                    measuring = true
                    scope.launch {
                        folders = withContext(Dispatchers.IO) { runCatching { folderSizes(context) }.getOrDefault(emptyList()) }
                        measuring = false
                    }
                },
                enabled = !measuring
            ) { Text(if (measuring) L.settings.developer.runtime.measuring else L.settings.developer.runtime.measure, color = windowColors.primary) }
        }
    }
}

@Composable
private fun InfoCard(cardBg: Color, cardBorder: BorderStroke, icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, rows: List<Pair<String, String>>) {
    DevCard(cardBg, cardBorder) {
        DevCardTitle(icon, title)
        rows.forEach { (k, v) -> InfoRow(k, v) }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Text(label, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f), modifier = Modifier.weight(0.45f))
        Text(value, fontSize = 12.5.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(0.55f))
    }
}

private fun measure(context: Context): RuntimeSnapshot {
    val T = L.settings.developer.runtime
    val rt = Runtime.getRuntime()
    val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    val device = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
    val mi = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
    val status = runCatching { File("/proc/self/status").readLines() }.getOrDefault(emptyList())
    val threads = status.firstOrNull { it.startsWith("Threads:") }?.substringAfter(':')?.trim() ?: Thread.activeCount().toString()
    val fds = runCatching { File("/proc/self/fd").list()?.size?.toString() }.getOrNull() ?: "-"
    val upMs = SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime()
    val webView = runCatching {
        if (Build.VERSION.SDK_INT >= 26) android.webkit.WebView.getCurrentWebViewPackage()?.let { "${it.packageName} ${it.versionName}" } else null
    }.getOrNull() ?: "-"

    return RuntimeSnapshot(
        app = listOf(
            "Kirino" to "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) ${BuildConfig.BUILD_TYPE}",
            T.packageName to context.packageName,
            "Android" to "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            T.device to "${Build.MANUFACTURER} ${Build.MODEL}",
            "ABI" to Build.SUPPORTED_ABIS.joinToString(", "),
            "WebView" to webView,
        ),
        memory = listOf(
            T.javaHeap to "${formatBytes(rt.totalMemory() - rt.freeMemory())} / ${formatBytes(rt.maxMemory())}",
            T.nativeHeap to formatBytes(Debug.getNativeHeapAllocatedSize()),
            T.total to formatBytes(mi.totalPss * 1024L),
            T.deviceFree to "${formatBytes(device.availMem)} / ${formatBytes(device.totalMem)}",
        ),
        process = listOf(
            "PID" to android.os.Process.myPid().toString(),
            T.threads to threads,
            T.openFiles to fds,
            T.uptime to formatDuration(upMs),
        ),
        ports = listeningPorts(),
    )
}

/** TCP ports this app's user listens on (the app, its bridge and agents run as the same Linux user). */
private fun listeningPorts(): List<Int> {
    val uid = android.os.Process.myUid().toString()
    val out = sortedSetOf<Int>()
    for (name in listOf("/proc/net/tcp", "/proc/net/tcp6")) {
        runCatching {
            File(name).readLines().drop(1).forEach { line ->
                val f = line.trim().split(Regex("\\s+"))
                // sl local rem st tx:rx tr:when retrnsmt uid …; st 0A = LISTEN
                if (f.size > 7 && f[3] == "0A" && f[7] == uid) f[1].substringAfterLast(':').toIntOrNull(16)?.let { out += it }
            }
        }
    }
    return out.toList()
}

/**
 * The app's folders and their sizes, biggest first. Symbolic links aren't followed and other file systems mounted inside
 * (a chroot's /proc, /sdcard) aren't entered.
 */
private fun folderSizes(context: Context): List<Pair<String, Long>> {
    val dataDir = context.filesDir.parentFile ?: return emptyList()
    val roots = (dataDir.listFiles()?.toList().orEmpty() + listOfNotNull(context.externalCacheDir?.parentFile))
        .filter { it.isDirectory }
    return roots.map { dir ->
        val label = if (dir.absolutePath.startsWith(dataDir.absolutePath)) dir.name else "external/${dir.name}"
        label to sizeOf(dir.toPath())
    }.sortedByDescending { it.second }
}

private fun sizeOf(root: Path): Long {
    var total = 0L
    val rootDev = runCatching { android.system.Os.lstat(root.toString()).st_dev }.getOrNull()
    runCatching {
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (rootDev != null && dir != root) {
                    val dev = runCatching { android.system.Os.lstat(dir.toString()).st_dev }.getOrNull()
                    if (dev != null && dev != rootDev) return FileVisitResult.SKIP_SUBTREE
                }
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (attrs.isRegularFile) total += attrs.size()
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, exc: java.io.IOException): FileVisitResult = FileVisitResult.CONTINUE
        })
    }
    return total
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "%.2f GB".format(bytes / (1L shl 30).toDouble())
    bytes >= 1L shl 20 -> "%.1f MB".format(bytes / (1L shl 20).toDouble())
    bytes >= 1L shl 10 -> "%.0f KB".format(bytes / (1L shl 10).toDouble())
    else -> "$bytes B"
}

private fun formatDuration(ms: Long): String {
    val s = ms / 1000
    val h = s / 3600
    val m = (s % 3600) / 60
    return if (h > 0) "${h}h ${m}m" else "${m}m ${s % 60}s"
}
