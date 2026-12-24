package ai.antigem.ui.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.i18n.L
import ai.antigem.theme.AppTheme
import ai.antigem.theme.ThemeBundle
import ai.antigem.theme.ThemeManager
import ai.antigem.ui.settings.search.SearchableSetting
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private enum class ThemeBundleAction { EXPORT, IMPORT }

private data class ThemeBundleNotice(val text: String, val isError: Boolean)

/**
 * Settings → Themes: export a theme to a `.kirinotheme` ZIP through Android's document picker, or import one.
 *
 * Imported themes are added as saved custom copies and are never selected automatically. The bundle format and
 * wallpaper file handling live in [ThemeBundle].
 */
@Composable
fun ThemeBundleSettings(theme: AppTheme, cardBg: Color) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf<ThemeBundleAction?>(null) }
    var notice by remember { mutableStateOf<ThemeBundleNotice?>(null) }
    var operationJob by remember { mutableStateOf<Job?>(null) }

    fun startExport(uri: Uri) {
        if (busy != null) return
        busy = ThemeBundleAction.EXPORT
        notice = null
        val capturedTheme = theme
        val job = scope.launch {
            try {
                ThemeBundle.exportTo(context, capturedTheme, uri)
                    .onSuccess {
                        notice = ThemeBundleNotice(L.settings.themeBundles.exportSuccess(capturedTheme.name), false)
                    }
                    .onFailure { error ->
                        if (error is CancellationException) throw error
                        notice = ThemeBundleNotice(L.settings.themeBundles.exportFailed(errorText(error)), true)
                    }
            } catch (e: CancellationException) {
                notice = ThemeBundleNotice(L.settings.themeBundles.cancelled, false)
                throw e
            } finally {
                busy = null
            }
        }
        operationJob = job
    }

    fun startImport(uri: Uri) {
        if (busy != null) return
        busy = ThemeBundleAction.IMPORT
        notice = null
        val job = scope.launch {
            try {
                ThemeBundle.importFrom(context, uri)
                    .onSuccess { imported ->
                        runCatching { ensureSavedCustomCopy(imported) }
                            .onSuccess { saved ->
                                notice = ThemeBundleNotice(L.settings.themeBundles.importSuccess(saved.name), false)
                            }
                            .onFailure { error ->
                                notice = ThemeBundleNotice(L.settings.themeBundles.importFailed(errorText(error)), true)
                            }
                    }
                    .onFailure { error ->
                        if (error is CancellationException) throw error
                        notice = ThemeBundleNotice(L.settings.themeBundles.importFailed(errorText(error)), true)
                    }
            } catch (e: CancellationException) {
                notice = ThemeBundleNotice(L.settings.themeBundles.cancelled, false)
                throw e
            } finally {
                busy = null
            }
        }
        operationJob = job
    }

    val createLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        if (uri != null) startExport(uri)
    }
    val openLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) startImport(uri)
    }

    DisposableEffect(Unit) {
        onDispose {
            operationJob?.cancel()
            operationJob = null
        }
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = cardBg,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column {
                Text(
                    text = L.settings.themeBundles.title,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = L.settings.themeBundles.hint,
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                )
            }

            SearchableSetting(
                SettingsSection.THEMES,
                L.settings.themeBundles.exportTitle,
                hint = L.settings.themeBundles.exportHint,
                keywords = "export save share theme bundle kirinotheme zip"
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = L.settings.themeBundles.exportTitle,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = L.settings.themeBundles.exportHint,
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                    )
                    OutlinedButton(
                        onClick = { createLauncher.launch(safeBundleFileName(theme)) },
                        enabled = busy == null,
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text(L.settings.themeBundles.exportAction, fontSize = 13.sp)
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))

            SearchableSetting(
                SettingsSection.THEMES,
                L.settings.themeBundles.importTitle,
                hint = L.settings.themeBundles.importHint,
                keywords = "import add restore theme bundle kirinotheme zip"
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = L.settings.themeBundles.importTitle,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = L.settings.themeBundles.importHint,
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                    )
                    OutlinedButton(
                        onClick = { openLauncher.launch(arrayOf("*/*")) },
                        enabled = busy == null,
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text(L.settings.themeBundles.importAction, fontSize = 13.sp)
                    }
                }
            }

            busy?.let { action ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(3.dp))
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = if (action == ThemeBundleAction.EXPORT) L.settings.themeBundles.exporting
                            else L.settings.themeBundles.importing,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { operationJob?.cancel() }) {
                            Text(L.common.cancel)
                        }
                    }
                }
            }

            notice?.let { result ->
                Text(
                    text = result.text,
                    fontSize = 12.sp,
                    color = if (result.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

/**
 * Ensures an imported theme is a saved custom copy without replacing an existing custom theme of the same id.
 * If [ThemeBundle.importFrom] already saved the copy, it is returned as is (no duplicate).
 */
private fun ensureSavedCustomCopy(imported: AppTheme): AppTheme {
    val existing = ThemeManager.customThemes.firstOrNull { it.id == imported.id }
    if (existing != null && existing == imported && !imported.builtIn) return existing
    val id = imported.id.takeIf { it.isNotBlank() && ThemeManager.all().none { t -> t.id == it } }
        ?: ThemeManager.newId(imported.name)
    return ThemeManager.saveCustom(imported.copy(id = id, builtIn = false))
}

/** A safe, readable file name for the exported theme: no path separators or reserved characters. */
private fun safeBundleFileName(theme: AppTheme): String {
    val raw = theme.name.ifBlank { theme.id }.trim()
    val cleaned = raw
        .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
        .replace(Regex("\\s+"), " ")
        .trim('.', ' ')
        .take(60)
        .ifBlank { "theme" }
    return "$cleaned.kirinotheme"
}

private fun errorText(error: Throwable): String =
    error.message?.trim()?.takeIf { it.isNotEmpty() } ?: error.javaClass.simpleName
