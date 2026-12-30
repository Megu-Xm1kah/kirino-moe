package ai.antigem.domain.chat

/**
 * Serializes raw model text and reasoning into chat message content without letting model text imitate the app's
 * own markers: sentinel-like comment lines are made unmatchable with a zero-width non-joiner, and an unclosed fence
 * is closed so the app's closing marker cannot be swallowed by it.
 */
object ChatMarkup {
    private val SENTINEL_START = Regex(
        """^<!--\s*(?:/?thought(?=[\s:]|-->|$)|/?error(?=[\s:]|-->|$)|tool_call:)""",
        RegexOption.IGNORE_CASE
    )

    fun thought(text: String, tag: String = ""): String =
        "<!-- thought$tag -->\n${sanitize(text)}\n<!-- /thought -->"

    fun text(text: String): String = sanitize(text)

    private fun sanitize(raw: String): String {
        if (raw.isEmpty()) return raw
        val lines = raw.split('\n')
        val out = ArrayList<String>(lines.size + 1)
        var fence = 0
        for (line in lines) {
            if (fence == 0) {
                val opener = openerFence(line)
                if (opener != null) {
                    fence = opener
                    out.add(line)
                    continue
                }
                val trimmed = line.trim()
                if (trimmed.startsWith("<!--") && SENTINEL_START.containsMatchIn(trimmed)) {
                    out.add(line.replace("<!--", "<!--\u200C"))
                } else {
                    out.add(line)
                }
            } else {
                out.add(line)
                if (closesFence(line, fence)) fence = 0
            }
        }
        if (fence != 0) out.add(if (fence > 0) "`".repeat(fence) else "~~~")
        return out.joinToString("\n")
    }

    /** Backtick fence length (3+) or -1 for a tilde fence, matching the thought-block parser. */
    private fun openerFence(line: String): Int? {
        val start = line.trimStart()
        val ticks = start.takeWhile { it == '`' }.length
        if (ticks >= 3) return ticks
        if (start.startsWith("~~~")) return -1
        return null
    }

    private fun closesFence(line: String, opener: Int): Boolean {
        val trimmed = line.trim()
        return if (opener > 0) {
            trimmed.length >= opener && trimmed.all { it == '`' }
        } else {
            trimmed.startsWith("~~~")
        }
    }
}
