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
    private val ENCRYPTED_REASONING = Regex("""^rt1\.[A-Za-z0-9._+/=-]+$""")
    private val SECTION_TAG = Regex(
        """\[(?:ANSWER|PLAN|EXECUTE|UPDATE|VERIFY|NOTE|RISK|DEFER|FAIL|BLOCKED|QUESTION|DONE|NEXT|ASSUME)\]\s"""
    )
    // An unreadable reasoning blob cannot show where it was cut: a long answer part right after it and before a tool
    // call is the continuation, while a short backtick lead-in (a full `code` span) is ordinary assistant text.
    private const val ENCRYPTED_CONTINUATION_MIN_CHARS = 400

    /**
     * SubQ returns its reasoning as an opaque encrypted string starting with "rt1." (the API docs say not to parse
     * or display it). It is never thought text to show.
     */
    fun isEncryptedReasoning(text: String): Boolean {
        val trimmed = text.trim()
        return trimmed.length >= 16 && ENCRYPTED_REASONING.matches(trimmed)
    }

    /** [text] without encrypted reasoning blobs (one blob, or reasoning parts joined with a blank line). */
    fun visibleReasoning(text: String): String {
        if (!text.contains("rt1.")) return text
        val parts = text.split("\n\n")
        val visible = parts.filterNot { isEncryptedReasoning(it) }
        return if (visible.size == parts.size) text else visible.joinToString("\n\n").trim()
    }

    /** A text part that starts with the rest of a thought: [reasoning] belongs in the thought, [answer] in the body. */
    data class Continuation(val reasoning: String, val answer: String)

    /**
     * Splits [text], the answer part right after [reasoning], when it is the rest of a sentence cut off because the
     * model wrote a closing think token inside its own reasoning. Plain reasoning shows it by ending inside an inline
     * code span; encrypted reasoning cannot be read, so only an obvious continuation in a step that still calls a
     * tool counts, or a closing-backtick continuation whose final answer starts at a section tag. Returns null when
     * the text is an ordinary answer.
     */
    fun splitReasoningContinuation(reasoning: String, text: String, followedByTool: Boolean): Continuation? {
        if (!text.startsWith("`")) return null
        val encrypted = isEncryptedReasoning(reasoning)
        if (!encrypted && !endsInsideInlineCode(reasoning)) return null

        val startsByClosing = startsByClosingInlineCode(text)
        val whole = encrypted && followedByTool &&
            (startsByClosing || text.length >= ENCRYPTED_CONTINUATION_MIN_CHARS || oddBackticksOnFirstLine(text))
        if (whole || (!encrypted && followedByTool)) return Continuation(text, "")
        if (!startsByClosing) return null
        return splitAtSectionTag(text)
    }

    private fun endsInsideInlineCode(reasoning: String): Boolean {
        val lastLine = reasoning.trimEnd().lineSequence().lastOrNull().orEmpty().trim()
        return lastLine.count { it == '`' } % 2 == 1 && !(lastLine.length >= 3 && lastLine.all { it == '`' })
    }

    /** A backtick followed by whitespace or another non-code character is closing a span the reasoning opened. */
    private fun startsByClosingInlineCode(text: String): Boolean {
        if (!text.startsWith("`") || text.startsWith("```")) return false
        if (text.length == 1) return true
        val next = text[1]
        if (next.isWhitespace()) return true
        if (next == '.' && text.getOrNull(2) == '.') return true
        if (next == '/' && (text.getOrNull(2) == '`' || text.getOrNull(2)?.isWhitespace() == true)) return true
        return false
    }

    private fun oddBackticksOnFirstLine(text: String): Boolean =
        text.lineSequence().firstOrNull().orEmpty().count { it == '`' } % 2 == 1

    /**
     * Splits [text] at the first assistant section tag (such as `[ANSWER]`) followed by content, the boundary of the
     * real reply after a leaked reasoning prefix. A tag followed by punctuation (`[ANSWER].`) is prose, not a section.
     */
    private fun splitAtSectionTag(text: String): Continuation? {
        val match = SECTION_TAG.find(text) ?: return null
        val reasoning = text.substring(0, match.range.first).trimEnd()
        val answer = text.substring(match.range.first).trim()
        if (reasoning.isBlank() || answer.isBlank()) return null
        return Continuation(reasoning, answer)
    }

    fun thought(text: String, tag: String = ""): String {
        val visible = visibleReasoning(text)
        if (visible.isBlank()) return ""
        return "<!-- thought$tag -->\n${sanitize(visible)}\n<!-- /thought -->"
    }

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
