package ai.antigem.ui.homescreen

import ai.antigem.R
import ai.antigem.data.homescreen.HomeIcons
import ai.antigem.data.homescreen.ShortcutIconPicker
import ai.antigem.data.homescreen.ShortcutIcons
import ai.antigem.data.jarvis.JarvisAvatar
import ai.antigem.i18n.L
import ai.antigem.ui.components.AvatarCropDialog
import android.content.Context
import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Image
import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.IconCompat
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The built-in icons: AntiGem's home-screen glyphs (white on the chosen color). */
private val GLYPHS = listOf(
    R.drawable.ic_home_chat, R.drawable.ic_home_add_chat, R.drawable.ic_home_terminal, R.drawable.ic_home_code,
    R.drawable.ic_home_browser, R.drawable.ic_home_notes, R.drawable.ic_home_folder, R.drawable.ic_home_task,
    R.drawable.ic_home_run, R.drawable.ic_home_apps, R.drawable.ic_home_window, R.drawable.ic_home_float,
    R.drawable.ic_home_settings, R.drawable.ic_home_refresh, R.drawable.ic_home_pin, R.drawable.ic_home_check,
    R.drawable.ic_home_add,
)

private val COLORS = listOf(
    0xFF3B82F6, 0xFF0EA5E9, 0xFF10B981, 0xFF0F766E, 0xFF8B5CF6, 0xFFEC4899, 0xFFEF4444, 0xFFD97757, 0xFFF59E0B, 0xFF334155,
).map { it.toInt() }

/**
 * Shows the icon dialog for the "Add to home screen" asked in this Activity ([ShortcutIconPicker]); [fallback]: also
 * the ones asked without an Activity (MainActivity).
 */
@Composable
fun ShortcutIconHost(fallback: Boolean = false) {
    val r by ShortcutIconPicker.request.collectAsState()
    val activity = ShortcutIconPicker.activityOf(LocalContext.current)
    val req = r ?: return
    val mine = if (req.owner == 0) fallback else activity != null && System.identityHashCode(activity) == req.owner
    if (mine) ShortcutIconDialog(req) { ShortcutIconPicker.done(req) }
}

/** The launcher's look of [icon] (adaptive icons cut to the phone's shape), for the preview. */
private fun preview(context: Context, icon: IconCompat, px: Int): ImageBitmap? =
    runCatching { icon.loadDrawable(context)?.toBitmap(px, px)?.asImageBitmap() }.getOrNull()

/**
 * Before a shortcut goes on the home screen: keep its own icon, pick a built-in one (glyph and color) or a picture
 * (cropped). The choice is saved under the shortcut's id, then [ShortcutIconPicker.Request.pin] asks the launcher.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ShortcutIconDialog(request: ShortcutIconPicker.Request, onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val previewPx = (64 * context.resources.displayMetrics.density).toInt().coerceAtLeast(64)
    // null: the shortcut's own icon; else the icon picked here (or the one picked last time for this shortcut)
    var chosen by remember(request) { mutableStateOf<Bitmap?>(null) }
    var loadedSaved by remember(request) { mutableStateOf(false) }
    var glyph by remember(request) { mutableStateOf<Int?>(null) }
    var color by remember(request) { mutableIntStateOf(COLORS.first()) }
    var defaultPreview by remember(request) { mutableStateOf<ImageBitmap?>(null) }
    var cropSource by remember { mutableStateOf<Bitmap?>(null) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(request) {
        val saved = withContext(Dispatchers.IO) { ShortcutIcons.bitmap(context, request.id) }
        if (saved != null) chosen = saved
        loadedSaved = true
        defaultPreview = withContext(Dispatchers.Default) { runCatching { request.defaultIcon(context) }.getOrNull()?.let { preview(context, it, previewPx) } }
    }
    val chosenPreview = remember(chosen) { chosen?.let { preview(context, IconCompat.createWithAdaptiveBitmap(it), previewPx) } }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val bmp = JarvisAvatar.decodeSource(context, uri)
            if (bmp == null) Toast.makeText(context, L.homescreen.shortcutIcon.couldntReadThatPicture, Toast.LENGTH_SHORT).show()
            else cropSource = bmp
        }
    }

    fun pickGlyph(g: Int, c: Int) {
        glyph = g
        color = c
        chosen = HomeIcons.glyphBitmap(context, c, g)
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDone() },
        title = { Text(L.homescreen.shortcutIcon.homeScreenIcon) },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val shown = if (chosen != null) chosenPreview else defaultPreview
                    Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) {
                        if (shown != null && loadedSaved) Image(shown, null, Modifier.size(64.dp))
                    }
                    Spacer(Modifier.width(14.dp))
                    Text(request.label, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(
                        selected = chosen == null,
                        onClick = { chosen = null; glyph = null },
                        label = { Text(L.common.default) }
                    )
                    OutlinedButton(enabled = !busy, onClick = {
                        try { picker.launch("image/*") } catch (_: Throwable) {
                            Toast.makeText(context, L.homescreen.shortcutIcon.noAppToPickAPicture, Toast.LENGTH_SHORT).show()
                        }
                    }) {
                        Icon(Icons.Outlined.Image, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(L.homescreen.shortcutIcon.yourPicture)
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text(L.common.builtIn, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                Spacer(Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    GLYPHS.forEachIndexed { i, g ->
                        val sel = glyph == g && chosen != null
                        val label = L.homescreen.shortcutIcon.iconNumber((i + 1).toString())
                        Box(
                            Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(Color(color))
                                .border(if (sel) BorderStroke(2.5.dp, MaterialTheme.colorScheme.onSurface) else BorderStroke(0.dp, Color.Transparent), CircleShape)
                                .clickable(enabled = !busy) { pickGlyph(g, color) }
                                .semantics { contentDescription = label; selected = sel },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(painterResource(g), null, tint = Color.White, modifier = Modifier.size(20.dp))
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(L.homescreen.shortcutIcon.color, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                Spacer(Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    COLORS.forEachIndexed { i, c ->
                        val sel = color == c
                        val label = L.homescreen.shortcutIcon.colorNumber((i + 1).toString())
                        Box(
                            Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(Color(c))
                                .border(if (sel) BorderStroke(2.5.dp, MaterialTheme.colorScheme.onSurface) else BorderStroke(0.dp, Color.Transparent), CircleShape)
                                .clickable(enabled = !busy) {
                                    // recolors the picked built-in icon; before one is picked it only colors the choices
                                    val g = glyph
                                    if (g != null && chosen != null) pickGlyph(g, c) else color = c
                                }
                                .semantics { contentDescription = label; selected = sel }
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(enabled = !busy && loadedSaved, onClick = {
                busy = true
                val icon = chosen
                scope.launch {
                    val ok = withContext(Dispatchers.IO) {
                        if (icon == null) { ShortcutIcons.clear(context, request.id); true } else ShortcutIcons.save(context, request.id, icon)
                    }
                    if (!ok) {
                        busy = false
                        Toast.makeText(context, L.homescreen.shortcutIcon.couldntSaveTheIcon, Toast.LENGTH_SHORT).show()
                        return@launch
                    }
                    runCatching { request.pin(context) }
                    onDone()
                }
            }) { Text(L.common.addToHomeScreen) }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDone) { Text(L.common.cancel) } }
    )

    cropSource?.let { src ->
        AvatarCropDialog(
            src,
            onDismiss = { cropSource = null },
            title = L.homescreen.shortcutIcon.cropTheIcon,
            hint = L.homescreen.shortcutIcon.dragToMoveItPinchOr,
            render = ShortcutIcons::renderPicture
        ) { _, icon ->
            cropSource = null
            glyph = null
            chosen = icon
        }
    }
}
