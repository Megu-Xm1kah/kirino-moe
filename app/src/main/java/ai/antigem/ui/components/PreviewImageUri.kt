package ai.antigem.ui.components

// Tool text can end mid-JPEG even on an exact Base64 quartet boundary.
// Inspect just the final two bytes without decoding the payload on the UI thread.
internal fun isPreviewImageUri(uri: String): Boolean {
    if (!uri.startsWith("data:image/")) return false
    val header = uri.take(96).substringBefore(',')
    if (!header.substringBefore(';').equals("data:image/jpeg", true) &&
        !header.substringBefore(';').equals("data:image/jpg", true)) return true
    if (!header.endsWith(";base64", true)) return true
    val start = header.length + 1
    var bits = 0
    var count = 0
    var padding = 0
    var length = 0
    for (i in uri.lastIndex downTo start) {
        val c = uri[i]
        if (c.isWhitespace()) continue
        if (c == '=' && count == 0 && ++padding <= 2) continue
        if (count < 4) {
            val digit = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".indexOf(c)
            if (digit < 0) return false
            bits = bits or (digit shl (6 * count++))
        }
        length++
    }
    if (length < 6 || length % 4 == 1 || (padding != 0 && (length + padding) % 4 != 0)) return false
    val unused = (length * 6) and 7
    return ((bits ushr unused) and 0xffff) == 0xffd9
}
