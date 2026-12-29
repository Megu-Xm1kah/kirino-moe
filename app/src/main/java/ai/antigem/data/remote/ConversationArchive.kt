package ai.antigem.data.remote

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipInputStream
import org.json.JSONObject

internal object ConversationArchive {
    const val MAX_BYTES = 64 * 1024 * 1024
    private const val MANIFEST_BYTES = 1024 * 1024

    fun read(input: InputStream, limit: Int = MAX_BYTES): ByteArray {
        val output = ByteArrayOutputStream()
        copyLimited(input, limit, output)
        return output.toByteArray()
    }

    private fun copyLimited(input: InputStream, limit: Int, output: ByteArrayOutputStream?): Int {
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val count = input.read(buffer, 0, minOf(buffer.size, limit - total + 1))
            if (count < 0) return total
            total += count
            if (total > limit) throw IOException("Conversation archive exceeds size limit")
            output?.write(buffer, 0, count)
        }
    }

    fun title(bytes: ByteArray): String? {
        require(bytes.size <= MAX_BYTES)
        // Legacy trajectory files are plain JSON lines.
        if (bytes.size < 2 || bytes[0] != 80.toByte() || bytes[1] != 75.toByte()) return null
        ZipInputStream(bytes.inputStream()).use { zip ->
            var remaining = 512 * 1024 * 1024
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
