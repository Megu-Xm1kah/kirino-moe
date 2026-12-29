package ai.antigem.data.remote

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipInputStream
import org.json.JSONObject

internal object ConversationArchive {
    const val MAX_BYTES = 1L shl 30
    private const val MANIFEST_BYTES = 1024 * 1024

    fun read(input: InputStream, limit: Int): ByteArray {
        val output = ByteArrayOutputStream()
        copyLimited(input, limit.toLong(), output)
        return output.toByteArray()
    }

    suspend fun copyImport(file: File, open: () -> InputStream): Long {
        val context = currentCoroutineContext()
        return runInterruptible(kotlinx.coroutines.Dispatchers.IO) {
            open().use { input ->
                file.outputStream().use { output ->
                    copyLimited(input, MAX_BYTES, output) { context.ensureActive() }
                }
            }
        }
    }

    fun copyLimited(input: InputStream, limit: Long, output: OutputStream?, checkActive: () -> Unit = {}): Long {
        val buffer = ByteArray(8192)
        var total = 0L
        while (true) {
            checkActive()
            val count = input.read(buffer, 0, minOf(buffer.size.toLong(), limit - total + 1).toInt())
            checkActive()
            if (count < 0) return total
            total += count
            if (total > limit) throw IOException("Conversation archive exceeds size limit")
            output?.write(buffer, 0, count)
        }
    }

    fun title(input: InputStream): String? {
        ZipInputStream(input.buffered()).use { zip ->
            var remaining = 2L shl 30
            var entries = 0
            while (true) {
                val entry = zip.nextEntry ?: return null
                if (++entries > 10_000) throw IOException("Too many archive entries")
                if (entry.name == "manifest.json") {
                    val manifest = read(zip, MANIFEST_BYTES)
                    return JSONObject(manifest.toString(Charsets.UTF_8))
                        .optString("title").trim().take(80).ifBlank { null }
                }
                // nextEntry would otherwise inflate and discard this entry without a limit.
                remaining -= copyLimited(zip, remaining, null)
            }
        }
    }
}
