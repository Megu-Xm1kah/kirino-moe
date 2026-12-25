package ai.antigem.theme

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * A picture ready to draw behind the chat: the high-quality copy (always populated for a readable picture; the type
 * stays nullable for callers built against the old API), the tiny copy used only by Soften / as a fallback, and the
 * picture's average colour (for [ChatWallpaper.minFade]).
 */
class WallpaperImage(val sharp: ImageBitmap?, val soft: ImageBitmap, val average: Color)

/**
 * What shows behind the chat, the sidebar and the terminal (Settings → Themes): the theme's own wallpaper (a drawn one,
 * or a custom theme's picture), nothing, or the user's own picture.
 *
 * Pictures are kept as private, metadata-free JPEG files (at most 4096 px on their longest side, turned upright, at
 * most 12 MB): the user's in files/chat_wallpaper.jpg, a custom theme's in files/theme_wallpapers/<theme id>.jpg.
 * Decoding for drawing is screen-aware and off the main thread, with a bounded decoded-picture cache. Each is drawn
 * under a layer of the theme's background ([fade]) never thinner than readability needs ([minFade]). "Soften" draws
 * the tiny copy scaled up: a blur that costs nothing.
 *
 * Every read, write and decode is guarded: a picture that can't be read is skipped (the theme's own wallpaper or none
 * shows instead), never a crash.
 */
object ChatWallpaper {
    enum class Mode { THEME, NONE, PICTURE }

    private const val KEY_MODE = "chat_wallpaper_mode"
    private const val KEY_FADE = "chat_wallpaper_fade"
    private const val KEY_BLUR = "chat_wallpaper_blur"
    private const val KEY_TERMINAL = "chat_wallpaper_terminal"
    private const val FILE = "chat_wallpaper.jpg"
    private const val THEME_DIR = "theme_wallpapers"
    /** Contrast the theme's text keeps against the picture's average under the fade (7: well above the usual 4.5, for the picture's brighter and darker spots). */
    private const val TARGET_CONTRAST = 7f
    /** A picture an AI hands to theme_mcp by link or inline: at most this big. */
    private const val MAX_DOWNLOAD = 20L * 1024 * 1024

    private var sp: SharedPreferences? = null
    private var appContext: Context? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    var mode by mutableStateOf(Mode.THEME)
        private set
    /** How much the theme's background covers the picture, 0..1 (raised to [minFade] when drawn). */
    var fade by mutableFloatStateOf(0.55f)
        private set
    /** Soften is off by default; a saved explicit choice (true or false) is honored. */
    var soften by mutableStateOf(false)
        private set
    /** The wallpaper behind the terminal's text too (Settings → Terminal), more faded there ([terminalWallpaper]). */
    var inTerminal by mutableStateOf(true)
        private set
    /** The user's picture; null while none is set or it is loading. */
    var userImage by mutableStateOf<WallpaperImage?>(null)
        private set
    /** The picture of the custom theme with this id (only the theme on screen is kept). */
    private var themeImage by mutableStateOf<Pair<String, WallpaperImage>?>(null)
    private var themeImageLoading: String? = null
    private var userLoadGeneration = 0L
    private var themeLoadGeneration = 0L

    /** Loads the saved choice (the picture itself in the background); safe to call again. */
    @Synchronized
    fun init(context: Context) {
        if (sp != null) return
        val app = context.applicationContext
        val p = app.getSharedPreferences("anti_gem_sync_prefs", Context.MODE_PRIVATE)
        sp = p
        appContext = app
        mode = runCatching { Mode.valueOf(p.getString(KEY_MODE, Mode.THEME.name)!!) }.getOrDefault(Mode.THEME)
        fade = p.getFloat(KEY_FADE, 0.55f).coerceIn(0f, 0.95f)
        soften = p.getBoolean(KEY_BLUR, false)
        inTerminal = p.getBoolean(KEY_TERMINAL, true)
        if (mode == Mode.PICTURE) launchUserLoad()
    }

    private fun userFile(): File? = appContext?.filesDir?.let { File(it, FILE) }
    private fun themeFile(themeId: String): File? =
        appContext?.filesDir?.let { File(File(it, THEME_DIR), themeId.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".jpg") }

    /**
     * The private picture file location of the custom theme [themeId], or null before the app is initialized.
     *
     * Internal use by bundle code only, for registered themes and newly allocated IDs: returns the location without
     * touching the filesystem (no existence check, no directory or file creation).
     */
    internal fun bundleWallpaperFile(themeId: String): java.io.File? = themeFile(themeId)

    // ------------------------------------------------------------------------------------------------ pictures

    /**
     * Reads a saved picture and makes it ready to draw: the sharp copy is always populated and the small copy is
     * kept only for the explicit Soften choice (or as a fallback if the sharp copy cannot be made); null when
     * unreadable.
     */
    private suspend fun readImage(f: File): WallpaperImage? = withContext(Dispatchers.Default) {
        try {
            if (!f.isFile) return@withContext null
            val bmp = WallpaperDecoder.decodeForDisplay(f, screenMaxSide()) ?: return@withContext null
            val small = WallpaperDecoder.softCopy(bmp) ?: bmp
            val avg = averageOf(small)
            WallpaperImage(bmp.asImageBitmap(), small.asImageBitmap(), avg)
        } catch (_: Throwable) {
            // OutOfMemoryError included: no wallpaper beats a crash
            null
        }
    }

    private fun screenMaxSide(): Int {
        val context = appContext ?: return WallpaperDecoder.MAX_DISPLAY_SIDE
        val metrics = context.resources.displayMetrics
        return WallpaperDecoder.displayMaxSide(metrics.widthPixels, metrics.heightPixels)
    }

    private fun launchUserLoad() {
        val generation = ++userLoadGeneration
        scope.launch { loadUser(generation) }
    }

    private suspend fun loadUser(generation: Long) {
        val f = userFile() ?: return
        val img = readImage(f)
        // a newer pick/reload won while this one was decoding
        if (generation != userLoadGeneration) return
        if (img == null) {
            // the file is gone or unreadable: back to the theme's own
            if (mode == Mode.PICTURE) select(Mode.THEME)
            return
        }
        userImage = img
    }

    private fun averageOf(b: Bitmap): Color {
        if (b.width <= 0 || b.height <= 0) return Color(0, 0, 0)
        // bounded sampling grid: never read a whole full-screen bitmap into an IntArray
        val step = (maxOf(b.width, b.height) / 64).coerceAtLeast(1)
        val row = IntArray(b.width)
        var r = 0L
        var g = 0L
        var bl = 0L
        var count = 0L
        var y = 0
        while (y < b.height) {
            b.getPixels(row, 0, b.width, 0, y, b.width, 1)
            var x = 0
            while (x < b.width) {
                val c = row[x]
                r += (c shr 16) and 0xFF
                g += (c shr 8) and 0xFF
                bl += c and 0xFF
                count++
                x += step
            }
            y += step
        }
        val n = count.coerceAtLeast(1L)
        return Color((r / n).toInt(), (g / n).toInt(), (bl / n).toInt())
    }

    /**
     * Decodes [uri] (upright, high quality, bounded) and atomically replaces [target] with a metadata-free JPEG.
     * False when it can't be read or saved.
     */
    private suspend fun saveFrom(context: Context, uri: Uri, target: File): Boolean {
        val bmp = WallpaperDecoder.decodeSource(context, uri) ?: return false
        return try {
            WallpaperDecoder.saveAtomically(bmp, target)
        } finally {
            bmp.recycle()
        }
    }

    /**
     * Uses the picture at [uri] (decoded upright and saved as the high-quality private wallpaper) and switches to it.
     * False when it can't be read or saved (the wallpaper stays as it was).
     */
    suspend fun setPicture(context: Context, uri: Uri): Boolean {
        val f = userFile() ?: return false
        val generation = ++userLoadGeneration
        if (!saveFrom(context, uri, f)) return false
        val img = readImage(f) ?: return false
        if (generation == userLoadGeneration) userImage = img
        select(Mode.PICTURE)
        return true
    }

    // ------------------------------------------------------------------------------------------------ theme pictures

    /**
     * The picture of the custom theme [t] when it has one and it is loaded; starts loading it otherwise.
     * [wallpaper] is the wallpaper choice to resolve (a surface's own appearance may override [AppTheme.wallpaper]).
     */
    fun themeImageOf(t: AppTheme, wallpaper: String? = t.wallpaper): WallpaperImage? {
        if (wallpaper != AppTheme.WALLPAPER_IMAGE) return null
        themeImage?.let { (id, img) -> if (id == t.id) return img }
        if (themeImageLoading != t.id) {
            themeImageLoading = t.id
            val generation = ++themeLoadGeneration
            scope.launch {
                val img = themeFile(t.id)?.let { readImage(it) }
                if (generation == themeLoadGeneration && themeImageLoading == t.id) {
                    themeImageLoading = null
                    if (img != null) themeImage = t.id to img
                }
            }
        }
        return null
    }

    /**
     * Saves a picture as the custom theme [themeId]'s wallpaper, from [source]: an absolute path on this phone, an
     * http(s) link, or a data: URI (base64). An error message when it can't be used, null when saved.
     */
    suspend fun saveThemeImage(themeId: String, source: String): String? {
        val context = appContext ?: return "the app is not ready yet"
        val target = themeFile(themeId) ?: return "the app is not ready yet"
        val src = source.trim()
        var tmp: File? = null
        try {
            val uri: Uri = when {
                src.startsWith("http://") || src.startsWith("https://") -> {
                    val t = File(context.cacheDir, "theme_wallpaper_${System.nanoTime()}.img")
                    tmp = t
                    download(src, t)?.let { return it }
                    Uri.fromFile(t)
                }
                src.startsWith("data:") -> {
                    val comma = src.indexOf(',')
                    if (comma < 0 || !src.substring(0, comma).contains("base64")) return "a data: URI must be base64 (data:image/png;base64,...)"
                    val encoded = src.substring(comma + 1)
                    if (encoded.length.toLong() * 3L / 4L > MAX_DOWNLOAD) return "the picture is too big (over 20 MB)"
                    val bytes = withContext(Dispatchers.Default) { android.util.Base64.decode(encoded, android.util.Base64.DEFAULT) }
                    if (bytes.size > MAX_DOWNLOAD) return "the picture is too big (over 20 MB)"
                    val t = File(context.cacheDir, "theme_wallpaper_${System.nanoTime()}.img")
                    tmp = t
                    withContext(Dispatchers.IO) { t.writeBytes(bytes) }
                    Uri.fromFile(t)
                }
                src.startsWith("/") || src.startsWith("file://") -> {
                    val f = File(src.removePrefix("file://"))
                    if (!f.isFile) return "no file at $src (give a path on this phone, a link, or a data: URI)"
                    if (!f.canRead()) return "the app can't read $src: put the picture in Kirino's home folder"
                    Uri.fromFile(f)
                }
                else -> return "wallpaper_image must be an absolute path on this phone, an http(s) link or a data: URI"
            }
            if (!saveFrom(context, uri, target)) return "that file is not a picture the phone can open"
            // the theme on screen shows the new picture at once (and an older in-flight load can't overwrite it)
            withContext(Dispatchers.Main) { invalidateThemeImage(themeId) }
            return null
        } catch (e: Throwable) {
            return "could not use the picture: ${e.message ?: e.javaClass.simpleName}"
        } finally {
            tmp?.let { f -> withContext(Dispatchers.IO) { runCatching { f.delete() } } }
        }
    }

    /** Downloads [url] to [to] (an image, at most 20 MB); an error message, or null when done. */
    private suspend fun download(url: String, to: File): String? = withContext(Dispatchers.IO) {
        var conn: java.net.HttpURLConnection? = null
        try {
            conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 20_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Kirino")
            }
            val code = conn.responseCode
            if (code !in 200..299) return@withContext "the link answered HTTP $code"
            val type = conn.contentType.orEmpty()
            if (type.isNotBlank() && !type.startsWith("image/") && !type.startsWith("application/octet-stream")) {
                return@withContext "the link is not a picture ($type)"
            }
            if (conn.contentLengthLong > MAX_DOWNLOAD) return@withContext "the picture is too big (over 20 MB)"
            var total = 0L
            conn.inputStream.use { input ->
                to.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_DOWNLOAD) return@withContext "the picture is too big (over 20 MB)"
                        out.write(buf, 0, n)
                    }
                }
            }
            null
        } catch (e: Throwable) {
            "could not download the picture: ${e.message ?: e.javaClass.simpleName}"
        } finally {
            conn?.disconnect()
        }
    }

    /** The file time of custom theme [themeId]'s picture (0 when it has none): a theme card draws a new one again. */
    suspend fun themeImageStamp(themeId: String): Long = withContext(Dispatchers.IO) {
        themeFile(themeId)?.let { f -> runCatching { f.lastModified() }.getOrDefault(0L) } ?: 0L
    }

    /**
     * A small copy of custom theme [t]'s own picture (its longest side at least [minSide] px, at most twice that) for
     * its card in the theme pickers; null when it has none or it can't be read. Read off the main thread; not kept
     * here (the card keeps its finished picture).
     */
    suspend fun themeThumbnail(t: AppTheme, minSide: Int = WallpaperDecoder.DEFAULT_THUMBNAIL_SIDE): ImageBitmap? {
        if (t.wallpaper != AppTheme.WALLPAPER_IMAGE) return null
        val f = themeFile(t.id) ?: return null
        return withContext(Dispatchers.IO) {
            try {
                if (!f.isFile) return@withContext null
                WallpaperDecoder.decodeThumbnail(f, minSide)?.asImageBitmap()
            } catch (_: Throwable) {
                // OutOfMemoryError included: a plain card beats a crash
                null
            }
        }
    }

    private fun invalidateThemeImage(themeId: String) {
        themeLoadGeneration++
        if (themeImage?.first == themeId) themeImage = null
        if (themeImageLoading == themeId) themeImageLoading = null
    }

    /** Removes the custom theme [themeId]'s picture (the theme is deleted, or its wallpaper removed). */
    fun deleteThemeImage(themeId: String) {
        scope.launch {
            invalidateThemeImage(themeId)
            val f = themeFile(themeId) ?: return@launch
            withContext(Dispatchers.IO) {
                WallpaperDecoder.evict(f.absolutePath)
                runCatching { f.delete() }
            }
        }
    }

    /**
     * Copies theme [from]'s picture to theme [to] (duplicating a theme) by decoding and atomically writing a fresh
     * metadata-free JPEG; false when there was none to copy.
     */
    suspend fun copyThemeImage(from: String, to: String): Boolean = withContext(Dispatchers.IO) {
        val a = themeFile(from) ?: return@withContext false
        val b = themeFile(to) ?: return@withContext false
        runCatching {
            if (!a.isFile) return@runCatching false
            val bmp = WallpaperDecoder.decodeSourceFile(a) ?: return@runCatching false
            WallpaperDecoder.saveAtomically(bmp, b)
        }.getOrDefault(false)
    }

    // ------------------------------------------------------------------------------------------------ settings

    fun select(m: Mode) {
        mode = m
        sp?.edit()?.putString(KEY_MODE, m.name)?.apply()
        if (m == Mode.PICTURE && userImage == null) launchUserLoad()
    }

    fun changeFade(f: Float) {
        fade = f.coerceIn(0f, 0.95f)
        sp?.edit()?.putFloat(KEY_FADE, fade)?.apply()
    }

    fun changeSoften(on: Boolean) {
        soften = on
        sp?.edit()?.putBoolean(KEY_BLUR, on)?.apply()
        // WallpaperImage keeps the sharp copy for every picture, so the rendering switch is immediate
    }

    fun changeInTerminal(on: Boolean) {
        inTerminal = on
        sp?.edit()?.putBoolean(KEY_TERMINAL, on)?.apply()
    }

    /** Whether the user's picture is set and loaded (what's drawn when the mode is [Mode.PICTURE]). */
    val pictureReady: Boolean get() = userImage != null

    /**
     * The thinnest fade that keeps [text] readable on [image] under a layer of [bg]: the text against the picture's
     * average colour mixed with the background reaches [wanted] ([TARGET_CONTRAST]; the terminal asks more), a sharp
     * picture a bit more still.
     */
    fun minFade(image: WallpaperImage?, bg: Color, text: Color, wanted: Float = TARGET_CONTRAST): Float {
        val avg = image?.average ?: return 0.6f
        val target = if (soften) wanted else wanted + 1.5f
        var a = 0f
        while (a < 0.95f) {
            if (contrast(text, bg.copy(alpha = a).compositeOver(avg)) >= target) return a
            a += 0.05f
        }
        return 0.95f
    }

    /** [minFade] for the user's picture. */
    fun minFade(bg: Color, text: Color): Float = minFade(userImage, bg, text)

    private fun contrast(a: Color, b: Color): Float {
        val la = a.luminance() + 0.05f
        val lb = b.luminance() + 0.05f
        return if (la > lb) la / lb else lb / la
    }
}
