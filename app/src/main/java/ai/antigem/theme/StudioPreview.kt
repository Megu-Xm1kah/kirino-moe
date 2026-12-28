package ai.antigem.theme

import ai.antigem.i18n.L
import ai.antigem.ui.drawer.FocusDialog
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

internal object StudioPreview {
    sealed class Target {
        data class Single(val scene: PreviewScene) : Target()
        object Grid : Target()

        val id get() = when (this) {
            is Single -> scene.name.lowercase()
            Grid -> "grid"
        }
    }

    private class Draft(
        val theme: AppTheme,
        val views: List<Target>,
        val render: Boolean,
        val scenario: ChatPreviewScenario,
        val focusOverride: PreviewFocusOverride?
    ) {
        val result = CompletableDeferred<JSONObject>()
    }

    private var current by mutableStateOf<Draft?>(null)

    suspend fun open(
        theme: AppTheme,
        views: List<Target>,
        render: Boolean,
        scenario: ChatPreviewScenario = ChatPreviewScenario.RICH,
        focusOverride: PreviewFocusOverride? = null
    ): JSONObject {
        require(views.size in 1..6 && (render || views.size == 1))
        require(current == null) { "Close the existing preview first" }
        val draft = Draft(theme, views, render, scenario, focusOverride)
        current = draft
        try {
            return withTimeout(if (render) 15000L else 10000L) { draft.result.await() }
        } catch (failure: Throwable) {
            if (current === draft) current = null
            throw failure
        }
    }

    @Composable
    fun Host() {
        val draft = current ?: return
        key(draft) {
            if (draft.render) Capture(draft) else Interactive(draft)
        }
    }

    internal fun sanitizeRenderDraft(theme: AppTheme): Pair<AppTheme, ThemeAppearance> {
        val themeArt = theme.wallpaper?.takeIf { it.startsWith(AppTheme.WALLPAPER_ART) }
            ?: if (theme.wallpaper == null && themeHasArt(theme.id)) AppTheme.WALLPAPER_ART + theme.id else null
        val safeTheme = theme.copy(wallpaper = themeArt)
        val source = theme.appearance ?: ThemeAppearance()
        fun safe(style: SurfaceStyle?): SurfaceStyle {
            val value = style ?: SurfaceStyle()
            val explicit = style?.wallpaper ?: source.global?.wallpaper
            val wallpaper = when {
                explicit == SurfaceStyle.WALLPAPER_NONE -> SurfaceStyle.WALLPAPER_NONE
                explicit != null && explicit.startsWith(AppTheme.WALLPAPER_ART) -> explicit
                explicit == AppTheme.WALLPAPER_IMAGE -> SurfaceStyle.WALLPAPER_NONE
                else -> themeArt ?: SurfaceStyle.WALLPAPER_NONE
            }
            return value.copy(wallpaper = wallpaper)
        }
        return safeTheme to source.copy(global = safe(source.global), chat = safe(source.chat),
            sidebar = safe(source.sidebar), terminal = safe(source.terminal))
    }

    @Composable
    private fun Capture(draft: Draft) {
        val (safeTheme, safeAppearance) = remember(draft) { sanitizeRenderDraft(draft.theme) }
        val images = remember { JSONArray() }
        var index by remember { mutableIntStateOf(0) }
        val target = draft.views[index]
        val config = LocalConfiguration.current
        val w = config.screenWidthDp.coerceIn(360, 460).dp
        val h = if (target == Target.Grid) 900.dp else config.screenHeightDp.coerceIn(740, 960).dp
        key(draft, index) {
            val layer = rememberGraphicsLayer()
            val drawn = remember { CompletableDeferred<Unit>() }
            // Keep nested scrollables outside hit testing and record without painting the layer.
            Box(Modifier.clearAndSetSemantics { }.layout { measurable, constraints ->
                val child = measurable.measure(constraints)
                layout(constraints.minWidth, constraints.minHeight) {
                    child.place(-child.width - 2048, -child.height - 2048)
                }
            }.requiredSize(w, h).drawWithContent {
                layer.record { this@drawWithContent.drawContent() }
                drawn.complete(Unit)
            }) {
                Sample(draft, safeAppearance, target, draft.scenario, safeTheme)
            }
            LaunchedEffect(Unit) {
                try {
                    drawn.await()
                    repeat(2) { withFrameNanos { } }
                    val bitmap = layer.toImageBitmap().asAndroidBitmap()
                    val encoded = withContext(Dispatchers.Default) {
                        val bytes = java.io.ByteArrayOutputStream()
                        check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, bytes))
                        android.util.Base64.encodeToString(bytes.toByteArray(), android.util.Base64.NO_WRAP)
                    }
                    images.put(JSONObject().put("view", target.id).put("png", encoded))
                    if (index < draft.views.lastIndex) {
                        index++
                    } else {
                        draft.result.complete(JSONObject().put("images", images)
                            .put("png", images.getJSONObject(0).getString("png")))
                        if (current === draft) current = null
                    }
                } catch (e: Exception) {
                    draft.result.completeExceptionally(e)
                }
            }
        }
    }

    @Composable
    private fun Sample(draft: Draft, appearance: ThemeAppearance, target: Target, scenario: ChatPreviewScenario,
        theme: AppTheme = draft.theme
    ) {
        when (target) {
            Target.Grid -> MultiSceneGridSample(theme, appearance, Modifier.fillMaxSize().padding(8.dp),
                scenario = scenario, instantBlur = draft.render, focusOverride = draft.focusOverride)
            is Target.Single -> ThemeDraftPreview(theme, appearance, target.scene, Modifier.fillMaxSize(),
                fullScreen = true, scenario = scenario, instantBlur = draft.render, interactive = !draft.render,
                focusOverride = draft.focusOverride, showDockedBar = true)
        }
    }

    @Composable
    private fun <T> Pills(options: List<T>, selected: T, label: (T) -> String, select: (T) -> Unit) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            options.forEach { option ->
                FilterChip(selected == option, { select(option) }, { Text(label(option)) })
            }
        }
    }

    @Composable
    private fun Interactive(draft: Draft) {
        var target by remember { mutableStateOf(draft.views.first()) }
        var scenario by remember { mutableStateOf(draft.scenario) }
        val drawn = remember { CompletableDeferred<Unit>() }
        fun close() {
            if (current === draft) current = null
            draft.result.completeExceptionally(IllegalStateException("Preview closed"))
        }
        FocusDialog(onDismissRequest = { close() }) {
            Column(Modifier.fillMaxWidth().fillMaxHeight(.9f)) {
                val scenes = listOf(PreviewScene.CHAT, PreviewScene.SIDEBAR, PreviewScene.CORE,
                    PreviewScene.SHEET, PreviewScene.DIALOG, PreviewScene.SETTINGS, PreviewScene.TERMINAL)
                Pills(scenes.map { Target.Single(it) } + Target.Grid, target, {
                    if (it.id == "sidebar") "History" else it.id.replaceFirstChar(Char::uppercase)
                }) { target = it }
                Box(Modifier.weight(1f).fillMaxWidth().drawWithContent {
                    drawContent()
                    drawn.complete(Unit)
                }) {
                    key(target, scenario) {
                        Sample(draft, draft.theme.appearance ?: ThemeAppearance(), target, scenario)
                    }
                }
                Pills(ChatPreviewScenario.values().toList(), scenario, {
                    if (it == ChatPreviewScenario.CONVERSATION) "Chat" else it.name.lowercase().replaceFirstChar(Char::uppercase)
                }) { scenario = it }
                TextButton({ close() }) { Text(L.common.close) }
            }
        }
        LaunchedEffect(draft) {
            drawn.await()
            draft.result.complete(JSONObject().put("preview", "open").put("view", draft.views.first().id)
                .put("chat_example", draft.scenario.name.lowercase()))
            delay(30000)
            close()
        }
    }
}
