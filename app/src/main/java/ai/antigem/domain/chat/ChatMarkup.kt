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

    private const val THOUGHT_ATTRIBUTES =
        """(?:[:\s]+(streaming))?(?:[:\s]+(?:duration=)?["']?([0-9]+)["']?)?"""
    private val thoughtComment = Regex("""<!--\s*thought$THOUGHT_ATTRIBUTES\s*-->""", RegexOption.IGNORE_CASE)
    private val thoughtClose = Regex("""<!--\s*/thought\s*-->""", RegexOption.IGNORE_CASE)
    private val thoughtTag = Regex("""^<thought$THOUGHT_ATTRIBUTES>""", RegexOption.IGNORE_CASE)
    private val tagClose = Regex("</thought>$", RegexOption.IGNORE_CASE)

    /** Consume exactly the same thought block for Markdown and for activity counters. */
    internal fun readThought(
        lines: List<String>, start: Int, captureText: Boolean = true,
        emit: (String, Long?, Boolean) -> Unit
    ): Int {
        val line = lines[start].trim()
        if (!line.startsWith('<') || !line.contains("thought", ignoreCase = true)) return start
        val comment = line.startsWith("<!--")
        val opener = if (comment) thoughtComment.find(line, 0)?.takeIf { it.range.first == 0 }
            else thoughtTag.find(line)
        if (opener == null) return start
        fun report(header: MatchResult, raw: String, closed: Boolean) {
            val text = visibleReasoning(raw.trim())
            val streaming = !closed || header.groups[1] != null
            if (text.isNotBlank() || (streaming && raw.isBlank())) {
                emit(text, header.groups[2]?.value?.toLongOrNull(), streaming)
            }
        }
        if (comment && opener.value.length < line.length) {
            // Several inline blocks may be concatenated. Never treat prose after a marker as metadata.
            if (!line.endsWith("-->")) return start
            var header: MatchResult = opener
            val blocks = mutableListOf<Pair<MatchResult, String>>()
            while (true) {
                val from = header.range.last + 1
                val close = thoughtClose.find(line, from) ?: return start
                blocks.add(header to line.substring(from, close.range.first))
                var next = close.range.last + 1
                while (next < line.length && line[next].isWhitespace()) next++
                if (next == line.length) break
                header = thoughtComment.find(line, next)?.takeIf { it.range.first == next } ?: return start
            }
            blocks.forEach { (head, text) -> report(head, text, true) }
            return start + 1
        }
        // Counting ordinary blocks needs only the first non-blank line. Encrypted payloads
        // still use the complete body so visibleReasoning applies its paragraph rules.
        val body = if (captureText) StringBuilder() else null
        var firstText = ""
        fun appendPart(part: String) {
            if (body != null) body.appendLine(part)
            else if (firstText.isEmpty() && part.isNotBlank()) firstText = part
        }
        if (!comment) {
            val rest = line.substring(opener.value.length)
            val end = tagClose.find(rest)
            if (end != null) {
                report(opener, rest.substring(0, end.range.first), true)
                return start + 1
            }
            if (rest.isNotBlank()) appendPart(rest.trim())
        }
        var fence = 0
        var index = start + 1
        while (index < lines.size) {
            val part = lines[index++]
            val trimmed = part.trim()
            if (fence != 0) {
                if (closesFence(part, fence)) fence = 0
            } else {
                fence = openerFence(part) ?: 0
                if (fence == 0 && (if (comment) thoughtClose.matches(trimmed) else tagClose.containsMatchIn(trimmed))) {
                    if (!comment) appendPart(trimmed.replace(tagClose, "").trim())
                    report(opener, body?.toString() ?: firstText, true)
                    return index
                }
            }
            appendPart(part)
        }
        report(opener, body?.toString() ?: firstText, false)
        return index
    }

    internal data class ThoughtActivity(val count: Int, val streaming: Boolean)

    /** Only inspect possible marker lines in one assistant message. Skip literal and nested payloads. */
    internal fun thoughtActivity(content: String, fallback: String? = null, live: Boolean = false): ThoughtActivity {
        var count = 0
        var streaming = false
        if (content.contains('<') && content.contains("thought", ignoreCase = true)) {
            val lines = content.lines()
            val encrypted = content.contains("rt1.")
            var fence = 0
            var hiddenUntil: String? = null
            var i = 0
            while (i < lines.size) {
                val line = lines[i].trim()
                val hidden = hiddenUntil
                if (fence != 0) {
                    if (closesFence(line, fence)) fence = 0
                } else if (hidden != null) {
                    if (line.endsWith(hidden, true)) hiddenUntil = null
                } else {
                    fence = openerFence(line) ?: 0
                    if (fence == 0 && line.startsWith('<')) {
                        val next = readThought(lines, i, captureText = encrypted) { _, _, active ->
                            count++
                            streaming = active
                        }
                        if (next > i) {
                            i = next
                            continue
                        }
                        hiddenUntil = when {
                            line.startsWith("<details", true) -> "</details>"
                            line.startsWith("<error", true) -> "</error>"
                            line.startsWith("<!-- error", true) -> "<!-- /error -->"
                            line.startsWith("<!--") -> "-->"
                            else -> null
                        }?.takeUnless { line.endsWith(it, true) }
                    }
                }
                i++
            }
        }
        if (count == 0 && visibleReasoning(fallback.orEmpty()).isNotBlank()) return ThoughtActivity(1, live)
        return ThoughtActivity(count, live && streaming)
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
