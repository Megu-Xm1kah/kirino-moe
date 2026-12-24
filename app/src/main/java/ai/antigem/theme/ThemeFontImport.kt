package ai.antigem.theme

import android.content.ContentResolver
import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileOutputStream

/**
 * Imports a font file picked with Android's document picker (ACTION_OPEN_DOCUMENT, no broad storage access) into
 * the app's private `filesDir/theme-fonts` directory.
 *
 * The file is streamed in bounded chunks (at most [ThemeFonts.MAX_FONT_BYTES]), validated with the same header and
 * typeface checks as [ThemeFonts], and written to a private temporary file in the target directory. Only after every
 * check passes is it atomically renamed to `<unique-safe-id>.ttf` or `.otf`. On any failure or cancellation the
 * temporary file is deleted and existing fonts are never overwritten.
 */
object ThemeFontImport {
    private const val TIMEOUT_MS = 10_000L
    private const val BUFFER_BYTES = 16 * 1024
    private const val MAX_ID_LENGTH = 64
    private const val MAX_SLUG_LENGTH = 48
    private val lock = Any()
    private val UNSAFE_ID_CHARS = Regex("[^a-z0-9_-]+")

    enum class Reason { UNREADABLE, TOO_LARGE, INVALID_FONT, STORAGE, TIMEOUT }

    sealed class Result {
        data class Success(val id: String, val value: String) : Result()
        data class Failure(val reason: Reason) : Result()
    }

    /**
     * Streams, validates and stores the font at [uri]. Runs on [Dispatchers.IO], bounded by [TIMEOUT_MS] and
     * [ThemeFonts.MAX_FONT_BYTES]. Never writes outside `filesDir/theme-fonts`.
     */
    suspend fun import(context: Context, uri: Uri): Result {
        val appContext = context.applicationContext ?: context
        return withTimeoutOrNull(TIMEOUT_MS) {
            withContext(Dispatchers.IO) { importBlocking(appContext, uri) }
        } ?: Result.Failure(Reason.TIMEOUT)
    }

    /** A unique safe id for [uri]'s font, derived from its display name but sanitized. */
    fun idFromName(displayName: String?): String {
        val stem = displayName.orEmpty().substringBeforeLast('.', displayName.orEmpty()).lowercase()
        val slug = stem.replace(UNSAFE_ID_CHARS, "_").trim('_', '-').take(MAX_SLUG_LENGTH)
        return slug.takeIf { it.isNotEmpty() && it[0].isLetterOrDigit() } ?: "font"
    }

    private suspend fun importBlocking(context: Context, uri: Uri): Result {
        val resolver = context.contentResolver
        val baseId = idFromName(displayName(resolver, uri))
        val dir = runCatching { File(context.filesDir, ThemeFonts.FONT_DIR).canonicalFile }.getOrNull()
            ?: return Result.Failure(Reason.STORAGE)
        if (!dir.exists() && !dir.mkdirs()) return Result.Failure(Reason.STORAGE)
        if (!dir.isDirectory) return Result.Failure(Reason.STORAGE)

        val temp = runCatching { File.createTempFile(".import-", ".tmp", dir) }.getOrNull()
            ?: return Result.Failure(Reason.STORAGE)
        if (runCatching { temp.canonicalFile.parentFile }.getOrNull() != dir) {
            temp.delete()
            return Result.Failure(Reason.STORAGE)
        }

        var stored = false
        try {
            val input = runCatching { resolver.openInputStream(uri) }.getOrNull()
                ?: return Result.Failure(Reason.UNREADABLE)
            var total = 0L
            val buffer = ByteArray(BUFFER_BYTES)
            input.use { stream ->
                FileOutputStream(temp).use { out ->
                    while (true) {
                        // honor cancellation (e.g. the timeout) instead of finishing an abandoned import
                        currentCoroutineContext().ensureActive()
                        val read = stream.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        total += read
                        if (total > ThemeFonts.MAX_FONT_BYTES) return Result.Failure(Reason.TOO_LARGE)
                        out.write(buffer, 0, read)
                    }
                    out.flush()
                }
            }
            if (!ThemeFonts.isValidFontFile(temp)) return Result.Failure(Reason.INVALID_FONT)
            if (runCatching { Typeface.createFromFile(temp) }.isFailure) return Result.Failure(Reason.INVALID_FONT)
            // owner read/write only: the file lives in the app's private filesDir
            temp.setReadable(false, false)
            temp.setReadable(true, true)
            temp.setWritable(false, false)
            temp.setWritable(true, true)

            val extension = if (ThemeFonts.fontTag(temp) == 0x4F54544F) "otf" else "ttf"
            synchronized(lock) {
                val id = uniqueId(dir, baseId)
                val target = runCatching { File(dir, "$id.$extension").canonicalFile }.getOrNull()
                    ?: return Result.Failure(Reason.STORAGE)
                if (target.parentFile != dir || target.name != "$id.$extension") return Result.Failure(Reason.STORAGE)
                if (target.exists()) return Result.Failure(Reason.STORAGE)
                // same directory rename: atomic, and never overwrites an existing font
                if (!temp.renameTo(target)) return Result.Failure(Reason.STORAGE)
                stored = true
                return Result.Success(id, ThemeFonts.valueForId(id))
            }
        } finally {
            if (!stored && temp.exists()) temp.delete()
        }
    }

    private fun uniqueId(dir: File, base: String): String {
        var n = 1
        while (n < 10_000) {
            val suffix = if (n == 1) "" else "_$n"
            val id = base.take((MAX_ID_LENGTH - suffix.length).coerceAtLeast(1)) + suffix
            if (ThemeFonts.isSafeId(id) &&
                !File(dir, "$id.ttf").exists() &&
                !File(dir, "$id.otf").exists()
            ) return id
            n++
        }
        var fallback = base.take(MAX_SLUG_LENGTH)
        while (true) {
            val id = (fallback.take(MAX_ID_LENGTH - 9) + "_" + java.util.UUID.randomUUID().toString().replace("-", "").take(8))
            if (ThemeFonts.isSafeId(id) &&
                !File(dir, "$id.ttf").exists() &&
                !File(dir, "$id.otf").exists()
            ) return id
        }
    }

    private fun displayName(resolver: ContentResolver, uri: Uri): String? = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (column >= 0 && cursor.moveToFirst()) cursor.getString(column) else null
        }
    }.getOrNull()
}
