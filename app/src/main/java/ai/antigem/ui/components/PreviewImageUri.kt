package ai.antigem.ui.components

// Tool text can end mid-JPEG even on an exact Base64 quartet boundary.
// Only eval returns arbitrary page text that can itself look like a preview.
internal fun isPreviewImageUri(uri: String, toolName: String): Boolean {
    if (!uri.startsWith("data:image/")) return false
    if (!toolName.endsWith("browser_eval_js", ignoreCase = true)) return true
    val header = uri.take(96).substringBefore(',')
    if (!header.substringBefore(';').equals("data:image/jpeg", true) &&
        !header.substringBefore(';').equals("data:image/jpg", true)) return true
    if (!header.endsWith(";base64", true)) return true
    val start = header.length + 1
    // Start at a quartet boundary. Allow trailing data after EOI, including
    // camera metadata, without allocating or decoding a full image.
    val tail = maxOf(start, uri.length - 1024)
    var offset = 0
    for (i in start until tail) if (!uri[i].isWhitespace()) offset++
    var skip = (4 - offset % 4) % 4
    var bits = 0
    var available = 0
    var previous = -1
    for (i in tail until uri.length) {
        val c = uri[i]
        if (c.isWhitespace()) continue
        if (skip > 0) {
            skip--
            continue
        }
        val digit = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".indexOf(c)
        if (digit < 0) return false
        bits = (bits shl 6) or digit
        available += 6
        if (available >= 8) {
            available -= 8
            val byte = (bits ushr available) and 255
            if (previous == 0xff && byte == 0xd9) return true
            previous = byte
        }
    }
    return false
}
