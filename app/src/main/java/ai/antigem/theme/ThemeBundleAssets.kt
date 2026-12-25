package ai.antigem.theme

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.ZipInputStream

/** A theme bundle problem with a message fit for Result.failure. */
internal class ThemeBundleException(message: String) : Exception(message)

/**
 * Low-level, bounded and private-storage-only helpers for `.kirinotheme` theme bundles.
 *
 * The archive entry allowlist is fixed: `manifest.json`, `theme.json`, `resolved-colors.json`, optionally
 * `assets/wallpaper.jpg`, and optionally `assets/fonts/<safe-id>.ttf|.otf|.ttc`. Anything else, duplicate entries,
 * traversal/unsafe names, and oversized entries are rejected. Extraction writes only to fixed names inside a private
 * staging directory.
 */
internal object ThemeBundleAssets {
    const val ENTRY_MANIFEST = "manifest.json"
    const val ENTRY_THEME = "theme.json"
    const val ENTRY_RESOLVED = "resolved-colors.json"
    const val ENTRY_WALLPAPER = "assets/wallpaper.jpg"
    const val ENTRY_FONTS_PREFIX = "assets/fonts/"

    // 3 JSON files + optional wallpaper + up to 3 distinct font references (uiFont, chatFont, monoFont).
    const val MAX_ENTRIES = 8
    const val MAX_ARCHIVE_BYTES = 64L * 1024L * 1024L
    const val MAX_TOTAL_BYTES = 64L * 1024L * 1024L
    const val MAX_JSON_BYTES = 256L * 1024L
    const val MAX_WALLPAPER_BYTES = 12L * 1024L * 1024L
    const val MAX_FONTS = 3
    const val MAX_WALLPAPER_SIDE = 8192
    const val MAX_WALLPAPER_PIXELS = 32_000_000L
    private const val BUFFER_BYTES = 16 * 1024

    private const val ENTRY_NAME =
        "^(manifest\\.json|theme\\.json|resolved-colors\\.json|assets/wallpaper\\.jpg|assets/fonts/[A-Za-z0-9][A-Za-z0-9_-]{0,63}\\.(ttf|otf|ttc))$"
    private val ALLOWED_NAME = Regex(ENTRY_NAME)

    /** The archive entry name for a safe local font id and extension ("ttf", "otf" or "ttc"). */
    fun fontEntry(id: String, extension: String): String {
        if (!ThemeFonts.isSafeId(id)) throw ThemeBundleException("Unsafe font id \"$id\"")
        val ext = extension.lowercase()
        if (ext !in ThemeFontFiles.EXTENSIONS) throw ThemeBundleException("Unsupported font type \"$extension\"")
        return "$ENTRY_FONTS_PREFIX$id.$ext"
    }

    /** Rejects traversal, unsafe names, and anything outside the fixed v1 entry allowlist. */
    fun checkEntryName(name: String) {
        if (name.isEmpty() || name.length > 128 || name.startsWith("/") || name.contains('\\') ||
            name.indexOf('\u0000') >= 0 || name.split('/').any { it == ".." || it == "." }
        ) {
            throw ThemeBundleException("Unsafe archive entry name \"$name\"")
        }
        if (!ALLOWED_NAME.matches(name)) {
            throw ThemeBundleException("Unknown or unsupported archive entry \"$name\"")
        }
    }

    /** Streams a content URI into [target] in bounded chunks, refusing more than [maxBytes]. */
    suspend fun copyUriToPrivateFile(context: Context, uri: Uri, target: File, maxBytes: Long) {
        val input = context.contentResolver.openInputStream(uri)
            ?: throw ThemeBundleException("Couldn't open the selected file")
        input.use { stream ->
            FileOutputStream(target).use { out ->
                val buffer = ByteArray(BUFFER_BYTES)
                var total = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = stream.read(buffer)
                    if (n < 0) break
                    if (n == 0) continue
                    total += n
                    if (total > maxBytes) {
                        throw ThemeBundleException("The bundle is too large (max ${maxBytes / (1024 * 1024)} MB)")
                    }
                    out.write(buffer, 0, n)
                }
                if (total <= 0L) throw ThemeBundleException("The selected file is empty")
            }
        }
    }

    /** Extracts the ZIP archive into [stagingDir], enforcing the allowlist, no duplicates, and size/count bounds. */
    suspend fun extract(bundleFile: File, stagingDir: File): Map<String, File> {
        val entries = LinkedHashMap<String, File>()
        var totalBytes = 0L
        ZipInputStream(bundleFile.inputStream().buffered()).use { zip ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val entry = zip.nextEntry ?: break
                val name = entry.name
                if (entry.isDirectory) throw ThemeBundleException("Unknown or unsupported archive entry \"$name\"")
                checkEntryName(name)
                if (entries.containsKey(name)) throw ThemeBundleException("Duplicate archive entry \"$name\"")
                if (entries.size >= MAX_ENTRIES) throw ThemeBundleException("Too many archive entries (max $MAX_ENTRIES)")
                val maxForEntry = when {
                    name == ENTRY_WALLPAPER -> MAX_WALLPAPER_BYTES
                    name.startsWith(ENTRY_FONTS_PREFIX) -> ThemeFonts.MAX_FONT_BYTES
                    else -> MAX_JSON_BYTES
                }
                if (entry.size > maxForEntry) throw ThemeBundleException("Archive entry \"$name\" is too large")
                // fixed private staging file name, never built from the archive path
                val extension = when {
                    name == ENTRY_WALLPAPER -> "jpg"
                    name.endsWith(".json") -> "json"
                    name.endsWith(".ttf") -> ThemeFontFiles.TTF
                    name.endsWith(".otf") -> ThemeFontFiles.OTF
                    name.endsWith(".ttc") -> ThemeFontFiles.TTC
                    else -> "bin"
                }
                val outFile = File(stagingDir, "entry_${entries.size}.$extension")
                FileOutputStream(outFile).use { out ->
                    val buffer = ByteArray(BUFFER_BYTES)
                    var size = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = zip.read(buffer)
                        if (n < 0) break
                        if (n == 0) continue
                        size += n
                        totalBytes += n
                        if (size > maxForEntry) throw ThemeBundleException("Archive entry \"$name\" is too large")
                        if (totalBytes > MAX_TOTAL_BYTES) throw ThemeBundleException("The bundle is too large when unpacked")
                        out.write(buffer, 0, n)
                    }
                }
                zip.closeEntry()
                entries[name] = outFile
            }
        }
        if (entries.isEmpty()) throw ThemeBundleException("The archive is empty")
        return entries
    }

    /** Reads a JSON object from a bounded private staging file. */
    fun readJson(file: File, label: String): JSONObject {
        if (file.length() > MAX_JSON_BYTES) throw ThemeBundleException("$label is too large")
        val text = try {
            file.readText(Charsets.UTF_8)
        } catch (_: Exception) {
            throw ThemeBundleException("Couldn't read $label")
        }
        return try {
            JSONObject(text)
        } catch (_: Exception) {
            throw ThemeBundleException("$label is not valid JSON")
        }
    }

    /** Validates font header/parsing off main; throws a bundle error when invalid (collections included). */
    fun validateFont(file: File, label: String) {
        if (!ThemeFonts.isValidFontFile(file)) throw ThemeBundleException("$label is not a valid TrueType/OpenType font or collection")
        try {
            Typeface.createFromFile(file)
        } catch (_: Throwable) {
            throw ThemeBundleException("$label could not be read as a font")
        }
    }

    /** Reads a private file into memory with a hard byte cap (call off the main thread). */
    fun readBoundedBytes(file: File, maxBytes: Long, label: String): ByteArray {
        if (!file.isFile || !file.canRead()) throw ThemeBundleException("$label is missing or unreadable")
        val length = file.length()
        if (length <= 0L) throw ThemeBundleException("$label is empty")
        if (length > maxBytes) throw ThemeBundleException("$label is too large (max ${maxBytes / (1024 * 1024)} MB)")
        val out = ByteArrayOutputStream(length.toInt())
        file.inputStream().use { input ->
            val buffer = ByteArray(BUFFER_BYTES)
            var total = 0L
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                if (n == 0) continue
                total += n
                if (total > maxBytes) throw ThemeBundleException("$label is too large (max ${maxBytes / (1024 * 1024)} MB)")
                out.write(buffer, 0, n)
            }
        }
        return out.toByteArray()
    }

    /**
     * Validates a theme picture: JPEG format, bounded dimensions, and a bounded decode (so a corrupt picture is
     * rejected without allocating its full size). Used on both export and import.
     */
    fun validateWallpaperBytes(bytes: ByteArray, label: String) {
        if (bytes.size <= 4) throw ThemeBundleException("$label is empty or too short")
        if (bytes.size.toLong() > MAX_WALLPAPER_BYTES) throw ThemeBundleException("$label is too large")
        if (bytes[0] != 0xFF.toByte() || bytes[1] != 0xD8.toByte()) {
            throw ThemeBundleException("$label is not a JPEG picture")
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        } catch (_: Throwable) {
            throw ThemeBundleException("$label is not a readable picture")
        }
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width <= 0 || height <= 0) throw ThemeBundleException("$label is not a readable picture")
        val mime = bounds.outMimeType
        if (mime != null && !mime.equals("image/jpeg", ignoreCase = true)) {
            throw ThemeBundleException("$label is not a JPEG picture")
        }
        if (width > MAX_WALLPAPER_SIDE || height > MAX_WALLPAPER_SIDE ||
            width.toLong() * height.toLong() > MAX_WALLPAPER_PIXELS
        ) {
            throw ThemeBundleException("$label is too large ($width x $height)")
        }
        var sample = 1
        while (maxOf(width, height) / (sample * 2) >= 256) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888
        }
        val decoded = try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        } catch (_: Throwable) {
            null
        } ?: throw ThemeBundleException("$label could not be decoded")
        decoded.recycle()
    }

    /**
     * Validates a theme wallpaper and removes EXIF/GPS and all other metadata before it is written into a bundle or
     * stored as a private theme picture. A clean JPEG is returned unchanged (no lossy recompression); a picture that
     * needs sanitization is decoded upright and re-encoded through [WallpaperDecoder]. Fails closed with
     * [ThemeBundleException] when sanitization cannot complete, and keeps the same size/format bounds.
     */
    fun sanitizeWallpaperBytes(bytes: ByteArray, label: String): ByteArray {
        validateWallpaperBytes(bytes, label)
        val clean = WallpaperDecoder.sanitizeForBundle(bytes)
            ?: throw ThemeBundleException("$label could not be sanitized")
        if (clean !== bytes) validateWallpaperBytes(clean, label)
        return clean
    }

    /** Writes [bytes] into an already exclusively created private file, cancellation-checked per chunk. */
    suspend fun writeBytes(file: File, bytes: ByteArray) {
        FileOutputStream(file).use { out ->
            var offset = 0
            while (offset < bytes.size) {
                currentCoroutineContext().ensureActive()
                val n = minOf(BUFFER_BYTES, bytes.size - offset)
                out.write(bytes, offset, n)
                offset += n
            }
            out.flush()
            out.fd.sync()
        }
    }

    /**
     * Stores a validated staged font under a fresh safe id in `filesDir/theme-fonts`, atomically and without
     * overwriting any existing font. Returns the new id and the created file.
     */
    suspend fun storeFontAsset(
        context: Context,
        stagedFont: File,
        sourceId: String,
        extension: String,
        label: String
    ): kotlin.Pair<String, File> {
        if (!ThemeFonts.isSafeId(sourceId)) throw ThemeBundleException("Unsafe font id \"$sourceId\"")
        val ext = extension.lowercase()
        if (ext !in ThemeFontFiles.EXTENSIONS) throw ThemeBundleException("Unsupported font type \"$extension\"")
        validateFont(stagedFont, label)
        val dir = try {
            File(context.filesDir, ThemeFonts.FONT_DIR).canonicalFile
        } catch (_: IOException) {
            throw ThemeBundleException("Couldn't prepare private font storage")
        }
        if (!dir.exists() && !dir.mkdirs()) throw ThemeBundleException("Couldn't prepare private font storage")
        if (!dir.isDirectory) throw ThemeBundleException("Couldn't prepare private font storage")

        val tmp = try {
            File.createTempFile(".bundle-", ".tmp", dir)
        } catch (_: IOException) {
            throw ThemeBundleException("Couldn't prepare private font storage")
        }
        if (runCatching { tmp.canonicalFile.parentFile }.getOrNull() != dir) {
            tmp.delete()
            throw ThemeBundleException("Couldn't prepare private font storage")
        }
        var created: File? = null
        try {
            stagedFont.inputStream().use { input ->
                FileOutputStream(tmp).use { out ->
                    val buffer = ByteArray(BUFFER_BYTES)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        if (n == 0) continue
                        out.write(buffer, 0, n)
                    }
                    out.flush()
                }
            }
            tmp.setReadable(false, false)
            tmp.setReadable(true, true)
            tmp.setWritable(false, false)
            tmp.setWritable(true, true)
            synchronized(ThemeFonts.fontStorageLock) {
                val newId = uniqueFontId(dir, sourceId)
                val target = File(dir, "$newId.$ext").canonicalFile
                if (target.parentFile != dir || target.name != "$newId.$ext") {
                    throw ThemeBundleException("Couldn't prepare private font storage")
                }
                if (target.exists()) throw ThemeBundleException("Font storage collision for \"$newId\"")
                if (!tmp.renameTo(target)) throw ThemeBundleException("Couldn't save the bundled font")
                created = target
                return newId to target
            }
        } finally {
            if (created == null && tmp.exists()) tmp.delete()
        }
    }

    internal fun uniqueFontId(dir: File, base: String): String {
        var n = 1
        while (n < 10_000) {
            val suffix = if (n == 1) "" else "_$n"
            val id = base.take((64 - suffix.length).coerceAtLeast(1)) + suffix
            if (ThemeFonts.isSafeId(id) && !ThemeFontFiles.isIdTaken(dir, id)) return id
            n++
        }
        throw ThemeBundleException("Couldn't allocate a unique font id")
    }

    fun deleteTree(file: File?) {
        if (file == null || !file.exists()) return
        runCatching { file.deleteRecursively() }
    }
}
