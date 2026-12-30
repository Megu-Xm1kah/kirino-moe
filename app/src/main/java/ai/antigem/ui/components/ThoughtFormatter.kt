package ai.antigem.ui.components

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle

private val strong = SpanStyle(fontWeight = FontWeight.Bold)
private val emphasis = SpanStyle(fontStyle = FontStyle.Italic)
private val code = SpanStyle(fontFamily = FontFamily.Monospace)
private val heading = Regex("^ {0,3}#{1,6}[ \\t]+")
private val fenceStart = Regex("^ {0,3}(`{3,}|~{3,})")
// Keep unmatched markers literal. Never interpret links, HTML or intraword underscores.
private val inlineToken = Regex(
    """\\.|`+|(?<![\p{L}\p{N}_])(\*\*|__|\*|_)(?!\s)([^*_`\\]{1,512}?)(?<!\s)\1(?![\p{L}\p{N}_])"""
)

private fun AnnotatedString.Builder.inline(line: String) {
    var pos = 0
    while (pos < line.length) {
        val match = inlineToken.find(line, pos) ?: break
        append(line.substring(pos, match.range.first))
        pos = match.range.last + 1
        when (match.value.first()) {
            '\\' -> append(match.value)
            '`' -> {
                val close = line.indexOf(match.value, pos)
                if (close < 0) {
                    append(line.substring(match.range.first))
                    return
                }
                withStyle(code) { append(line.substring(pos, close)) }
                pos = close + match.value.length
            }
            else -> withStyle(if (match.groupValues[1].length == 2) strong else emphasis) {
                append(match.groupValues[2])
            }
        }
    }
    append(line.substring(pos))
}

private data class ThoughtLines(var fence: String? = null, var gap: Boolean = false) {
    fun add(out: AnnotatedString.Builder, line: String) {
        val open = fence
        if (open == null && line.isBlank()) {
            gap = true
            return
        }
        if (out.length > 0) out.append(if (gap) "\n\n" else "\n")
        gap = false
        val marker = fenceStart.find(line)?.groupValues?.get(1)
        if (open != null || marker != null || line.startsWith("    ") || line.startsWith("\t")) {
            if (open == null) fence = marker
            else if (marker != null && marker.startsWith(open) && line.trim() == marker) fence = null
            out.withStyle(code) { append(line) }
            return
        }
        val prefix = heading.find(line)
        if (prefix == null) out.inline(line)
        else out.withStyle(strong) { inline(line.drop(prefix.value.length)) }
    }
}

// Cache only complete lines. A partial line can still acquire a closing delimiter.
internal class ThoughtFormatter {
    private var previous = ""
    private var offset = 0
    private var complete = AnnotatedString.Builder()
    private var lines = ThoughtLines()

    fun format(source: String): AnnotatedString {
        if (!source.regionMatches(0, previous, 0, offset)) {
            offset = 0
            complete = AnnotatedString.Builder()
            lines = ThoughtLines()
        }
        previous = source
        while (true) {
            val newline = source.indexOf('\n', offset)
            if (newline < 0) break
            lines.add(complete, source.substring(offset, newline).removeSuffix("\r"))
            offset = newline + 1
        }
        val result = AnnotatedString.Builder(complete.toAnnotatedString())
        if (offset < source.length) lines.copy().add(result, source.substring(offset))
        return result.toAnnotatedString()
    }
}
