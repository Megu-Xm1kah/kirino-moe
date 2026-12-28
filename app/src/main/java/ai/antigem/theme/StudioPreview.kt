package ai.antigem.theme

import ai.antigem.i18n.L
import ai.antigem.ui.drawer.FocusDialog
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject

internal object StudioPreview {
    private class Draft(val theme: AppTheme, val surface: SurfaceKind, val render: Boolean) {
        val result = CompletableDeferred<String>()
    }
    private var current by mutableStateOf<Draft?>(null)

    suspend fun open(theme: AppTheme, surface: SurfaceKind, render: Boolean): JSONObject {
        require(current == null) { "Close the existing preview first" }
        val draft = Draft(theme, surface, render)
        current = draft
        try {
            val result = withTimeout(10000) { draft.result.await() }
            return if (render) JSONObject().put("png",result) else JSONObject().put("preview","open")
        } catch (failure: Throwable) {
            if (current === draft) current = null
            throw failure
        }
    }

    @Composable
    fun Host() {
        val draft = current ?: return
        key(draft) {
            fun close() {
                if (current === draft) current = null
                draft.result.completeExceptionally(IllegalStateException("Preview closed"))
            }
            FocusDialog(onDismissRequest = { close() }) {
                Column(Modifier.fillMaxWidth().fillMaxHeight(.9f)) {
                    val layer = rememberGraphicsLayer()
                    val drawn = remember { CompletableDeferred<Unit>() }
                    val appearance = remember(draft) {
                        val source = draft.theme.appearance ?: ThemeAppearance()
                        fun safe(style: SurfaceStyle?): SurfaceStyle {
                            val value = style ?: SurfaceStyle()
                            val wallpaper = value.wallpaper ?: source.global?.wallpaper ?: draft.theme.wallpaper
                            return value.copy(wallpaper = wallpaper?.takeIf { it.startsWith("art:") } ?: "none")
                        }
                        if (!draft.render) source else source.copy(chat = safe(source.chat),
                            sidebar = safe(source.sidebar), terminal = safe(source.terminal))
                    }
                    Box(Modifier.weight(1f).fillMaxWidth().drawWithContent {
                        if (draft.render) {
                            layer.record { this@drawWithContent.drawContent() }
                            drawLayer(layer)
                        } else drawContent()
                        drawn.complete(Unit)
                    }) {
                        ThemeDraftPreview(draft.theme, appearance, draft.surface, Modifier.fillMaxSize(), fullScreen = true)
                    }
                    TextButton({ close() }) { Text(L.common.close) }
                    LaunchedEffect(draft) {
                        drawn.await()
                        if (!draft.render) {
                            draft.result.complete("")
                            delay(30000)
                            close()
                        } else {
                            try {
                                val bitmap = layer.toImageBitmap().asAndroidBitmap()
                                val encoded = withContext(Dispatchers.Default) {
                                    val bytes = java.io.ByteArrayOutputStream()
                                    check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, bytes))
                                    android.util.Base64.encodeToString(bytes.toByteArray(), android.util.Base64.NO_WRAP)
                                }
                                draft.result.complete(encoded)
                            } catch (e: Exception) {
                                draft.result.completeExceptionally(e)
                            } finally { close() }
                        }
                    }
                }
            }
        }
    }
}
