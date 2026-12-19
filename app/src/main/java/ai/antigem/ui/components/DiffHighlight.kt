package ai.antigem.ui.components

import ai.antigem.data.nativecore.NativeDiff
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle

/**
 * Colours for a file edit's diff in a tool card: added lines green, removed lines red, hunk headers ("@@ … @@") in
 * the accent colour, everything else as plain text.
 */
internal class DiffColors(
    val addedText: Color,
    val addedBg: Color,
    val removedText: Color,
    val removedBg: Color,
    val hunk: Color,
    /** The line-number gutter and folded stretches. */
    val gutter: Color = Color.Gray,
    /** Inline emphasis of the changed words inside an added / removed line. */
    val addedWordBg: Color = wordBackground(addedBg, addedText),
    val removedWordBg: Color = wordBackground(removedBg, removedText)
)

/**
 * True when [text] reads as a unified diff, as the agents' edit cards carry it: a hunk header ("@@ -1,2 +1,3 @@"),
 * or a new file whose every line is "+…". Plain file contents or a result message ("Edited x.kt") are not.
 */
internal fun looksLikeUnifiedDiff(text: String): Boolean {
    if (text.isBlank()) return false
    var added = 0
    var other = 0
    for (line in text.lineSequence()) {
        if (line.startsWith("@@ ") && line.indexOf("@@", 3) > 0) return true
        if (line.isEmpty()) continue
        if (line.startsWith("+")) added++ else other++
    }
    if (added > 0 && other == 0) return true
    // a diff without hunk headers (Antigravity's): every line marked "+", "-" or " ", some of them changes
    var changed = 0
    for (line in text.lineSequence()) {
        if (line.isEmpty()) continue
        when (line[0]) {
            '+', '-' -> changed++
            ' ' -> {}
            else -> return false
        }
    }
    return changed > 0
}

/** The kind of each line of a diff, by its first character (see [looksLikeUnifiedDiff]). */
internal enum class DiffLineKind { ADDED, REMOVED, HUNK, OTHER, FOLD }

internal fun diffLineKind(line: String): DiffLineKind = when {
    line.startsWith("@@") -> DiffLineKind.HUNK
    // (the cards' diffs carry no "---" / "+++" file headers: a removed "-- comment" line stays red)
    line.startsWith("+") -> DiffLineKind.ADDED
    line.startsWith("-") -> DiffLineKind.REMOVED
    else -> DiffLineKind.OTHER
}

/** A full diff's file header line ("diff --git", "index …", "--- a/x", "+++ b/x"): not an added / removed line. */
internal fun isDiffFileHeader(line: String): Boolean =
    line.startsWith("diff --git ") || line.startsWith("index ") || line.startsWith("+++ ") || line.startsWith("--- ") ||
        line.startsWith("new file mode") || line.startsWith("deleted file mode")

/** A hunk header's line ranges: `@@ -[oldStart],[oldCount] +[newStart],[newCount] @@`. */
internal data class HunkHeader(val oldStart: Int, val oldCount: Int, val newStart: Int, val newCount: Int)

private val HUNK_HEADER = Regex("^@@ -(\\d+)(?:,(\\d+))? \\+(\\d+)(?:,(\\d+))? @@")

/** The hunk header of [line], with an omitted line count read as 1, or null when it is not one. */
internal fun parseHunkHeader(line: String): HunkHeader? {
    val h = HUNK_HEADER.find(line) ?: return null
    return HunkHeader(
        oldStart = h.groupValues[1].toIntOrNull() ?: return null,
        oldCount = h.groupValues[2].toIntOrNull() ?: 1,
        newStart = h.groupValues[3].toIntOrNull() ?: return null,
        newCount = h.groupValues[4].toIntOrNull() ?: 1
    )
}

/**
 * The kind of each of a diff's lines. "--- " / "+++ " count as file headers only outside a hunk: inside one they are
 * ordinary removed / added lines. A hunk ends when its header's old and new line counts are used up (or at the next
 * "diff --git"), so a plain multi-file diff without "diff --git" still classifies the next file's headers right.
 */
internal fun diffLineKinds(lines: List<String>): List<DiffLineKind> {
    var inHunk = false
    var oldRemaining = 0
    var newRemaining = 0
    return lines.map { line ->
        // "\ No newline at end of file" belongs to the line before it and uses no count
        if (line.startsWith("\\")) return@map DiffLineKind.OTHER

        if (line.startsWith("diff --git ")) {
            inHunk = false
            oldRemaining = 0
            newRemaining = 0
        }
        val hunk = parseHunkHeader(line)
        if (hunk != null) {
            oldRemaining = hunk.oldCount
            newRemaining = hunk.newCount
            inHunk = oldRemaining > 0 || newRemaining > 0
            return@map DiffLineKind.HUNK
        }
        if (!inHunk && isDiffFileHeader(line)) return@map DiffLineKind.OTHER

        val kind = diffLineKind(line)
        if (inHunk) {
            when {
                kind == DiffLineKind.REMOVED -> oldRemaining--
                kind == DiffLineKind.ADDED -> newRemaining--
                line.isEmpty() || line.startsWith(" ") -> {
                    oldRemaining--
                    newRemaining--
                }
            }
            oldRemaining = oldRemaining.coerceAtLeast(0)
            newRemaining = newRemaining.coerceAtLeast(0)
            if (oldRemaining == 0 && newRemaining == 0) inHunk = false
        }
        kind
    }
}

// ---------------------------------------------------------------- inline word highlights

/** Lines longer than this (UTF-16 units) skip the word diff: the whole line stays highlighted. */
internal const val WORD_DIFF_MAX_LINE = 2000

/** Per diff view, at most this many paired lines (and this many UTF-16 units in total) get a word diff. */
internal const val MAX_WORD_DIFF_PAIRS = 200
internal const val MAX_WORD_DIFF_CHARS = 40_000

/** The changed UTF-16 ranges of a paired removed / added line. */
internal data class WordRanges(val old: List<IntRange>, val new: List<IntRange>)

/** A removed line paired with the added line that replaced it (indices into the diff's lines). */
internal data class DiffLinePair(val removed: Int, val added: Int)

/** A line's background tinted towards its text colour: the inline emphasis of changed words. */
internal fun wordBackground(background: Color, text: Color): Color =
    text.copy(alpha = 0.22f).compositeOver(background)

/** A diff line without its leading "+", "-" or " " marker. */
internal fun stripDiffMarker(line: String): String =
    if (line.startsWith("+") || line.startsWith("-") || line.startsWith(" ")) line.drop(1) else line

/**
 * Pairs the removed and added lines of each run of changed lines (a hunk's "-…" block with the "+…" block that
 * follows it), 1:1 up to min(removed, added). Any other line ends a run, so nothing is paired across context lines
 * or hunks.
 */
internal fun pairChangedLines(kinds: List<DiffLineKind>): List<DiffLinePair> {
    val pairs = ArrayList<DiffLinePair>()
    var i = 0
    while (i < kinds.size) {
        if (kinds[i] != DiffLineKind.REMOVED && kinds[i] != DiffLineKind.ADDED) {
            i++
            continue
        }
        val removed = ArrayList<Int>()
        val added = ArrayList<Int>()
        while (i < kinds.size && (kinds[i] == DiffLineKind.REMOVED || kinds[i] == DiffLineKind.ADDED)) {
            if (kinds[i] == DiffLineKind.REMOVED) removed.add(i) else added.add(i)
            i++
        }
        for (k in 0 until minOf(removed.size, added.size)) pairs.add(DiffLinePair(removed[k], added[k]))
    }
    return pairs
}

/**
 * The changed word ranges of two line contents, from [diffWords] (the native engine by default), or null when the
 * diff is unavailable, empty, all equal, or a line is longer than [WORD_DIFF_MAX_LINE]. Ranges the engine reports
 * outside a line are dropped.
 */
internal fun wordDiffRanges(
    oldLine: String,
    newLine: String,
    diffWords: (String, String) -> List<NativeDiff.WordOp>? = NativeDiff::diffWords
): WordRanges? {
    if (oldLine.length > WORD_DIFF_MAX_LINE || newLine.length > WORD_DIFF_MAX_LINE) return null
    val ops = runCatching { diffWords(oldLine, newLine) }.getOrNull() ?: return null
    if (ops.isEmpty()) return null
    val old = ArrayList<IntRange>()
    val new = ArrayList<IntRange>()
    for (op in ops) {
        when (op.tag) {
            NativeDiff.DELETE -> validRange(op.oldStart, op.oldEnd, oldLine.length)?.let(old::add)
            NativeDiff.INSERT -> validRange(op.newStart, op.newEnd, newLine.length)?.let(new::add)
            NativeDiff.REPLACE -> {
                validRange(op.oldStart, op.oldEnd, oldLine.length)?.let(old::add)
                validRange(op.newStart, op.newEnd, newLine.length)?.let(new::add)
            }
        }
    }
    if (old.isEmpty() && new.isEmpty()) return null
    return WordRanges(old, new)
}

/** [start] until [end] when it is a non-empty range inside a line of [length], else null. */
private fun validRange(start: Int, end: Int, length: Int): IntRange? =
    if (start in 0..end && end <= length && start < end) start until end else null

/**
 * The inline word ranges of a diff's lines by line index, from its paired removed / added lines. [content] strips a
 * line's gutter and marker before the word diff.
 */
internal fun wordHighlights(
    lines: List<String>,
    kinds: List<DiffLineKind>,
    diffWords: (String, String) -> List<NativeDiff.WordOp>? = NativeDiff::diffWords,
    content: (String) -> String = { stripDiffMarker(it) }
): Map<Int, List<IntRange>> {
    val highlights = HashMap<Int, List<IntRange>>()
    var pairs = 0
    var chars = 0
    for (pair in pairChangedLines(kinds)) {
        if (pairs >= MAX_WORD_DIFF_PAIRS) break
        val oldLine = lines.getOrNull(pair.removed) ?: continue
        val newLine = lines.getOrNull(pair.added) ?: continue
        val oldContent = content(oldLine)
        val newContent = content(newLine)
        // a large diff keeps the whole-line highlight after the budget, instead of blocking composition
        if (chars + oldContent.length + newContent.length > MAX_WORD_DIFF_CHARS) break
        pairs++
        chars += oldContent.length + newContent.length
        val ranges = wordDiffRanges(oldContent, newContent, diffWords) ?: continue
        if (ranges.old.isNotEmpty()) highlights[pair.removed] = ranges.old
        if (ranges.new.isNotEmpty()) highlights[pair.added] = ranges.new
    }
    return highlights
}

/**
 * Tints [ranges] (UTF-16 ranges in a line's content, which starts at [contentStart]) with [background], on the line
 * that starts at [lineStart] and is [lineLength] long. Out-of-bounds ranges are dropped, so a bad native offset can
 * never reach Compose's [AnnotatedString.Builder.addStyle].
 */
internal fun AnnotatedString.Builder.addWordBackground(
    lineStart: Int,
    lineLength: Int,
    contentStart: Int,
    ranges: List<IntRange>,
    background: Color
) {
    val contentLength = lineLength - contentStart
    if (ranges.isEmpty() || lineStart < 0 || contentLength <= 0) return
    val style = SpanStyle(background = background)
    for (range in ranges) {
        if (range.first < 0 || range.last < range.first || range.last >= contentLength) continue
        addStyle(style, lineStart + contentStart + range.first, lineStart + contentStart + range.last + 1)
    }
}

/** [text] with [ranges] tinted as their background; out-of-bounds ranges are dropped. */
internal fun wordHighlightedText(text: String, ranges: List<IntRange>, background: Color): AnnotatedString =
    buildAnnotatedString {
        append(text)
        addWordBackground(lineStart = 0, lineLength = text.length, contentStart = 0, ranges = ranges, background = background)
    }

/**
 * [text] (a diff) with each added / removed / hunk line coloured. [fileHeaders]: the text is a whole diff (a ```diff
 * block) whose file header lines stay plain (bold).
 */
internal fun highlightDiff(text: String, colors: DiffColors, fileHeaders: Boolean = false): AnnotatedString {
    val lines = text.split('\n')
    // "--- " / "+++ " before a hunk are headers, but inside one they are a removed / added pair
    val kinds = diffLineKinds(lines)
    val words = wordHighlights(lines, kinds)
    return buildAnnotatedString {
        lines.forEachIndexed { i, line ->
            if (i > 0) append('\n')
            val lineStart = length
            if (fileHeaders && kinds[i] == DiffLineKind.OTHER && isDiffFileHeader(line)) {
                withStyle(SpanStyle(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)) { append(line) }
                return@forEachIndexed
            }
            when (diffLineKind(line)) {
                DiffLineKind.ADDED -> {
                    withStyle(SpanStyle(color = colors.addedText, background = colors.addedBg)) { append(line) }
                    addWordBackground(lineStart, line.length, 1, words[i].orEmpty(), colors.addedWordBg)
                }
                DiffLineKind.REMOVED -> {
                    withStyle(SpanStyle(color = colors.removedText, background = colors.removedBg)) { append(line) }
                    addWordBackground(lineStart, line.length, 1, words[i].orEmpty(), colors.removedWordBg)
                }
                DiffLineKind.HUNK -> withStyle(SpanStyle(color = colors.hunk)) { append(line) }
                DiffLineKind.OTHER, DiffLineKind.FOLD -> append(line)
            }
        }
    }
}

// ---------------------------------------------------------------- the edit card's diff view (GitHub style)

/**
 * A diff as the edit card draws it: [text] has one line per row, each starting with a [gutterLength]-character gutter
 * (old and new line numbers); [kinds] tells each row's colour (a [DiffLineKind.FOLD] row stands for unchanged lines
 * left out).
 */
internal class DiffView(val text: String, val kinds: List<DiffLineKind>, val gutterLength: Int)

/**
 * [diff] with line numbers (from its "@@ -a,b +c,d @@" headers; a diff without them, like Antigravity's whole-file
 * diffs, counts from line 1) and its long unchanged stretches folded to one "[foldLabel]" row, keeping [context]
 * lines around each change.
 */
internal fun diffView(diff: String, context: Int = 3, foldLabel: (Int) -> String): DiffView {
    class Row(val kind: DiffLineKind, val old: Int?, val new: Int?, val text: String, val isContext: Boolean = false)
    val lines = diff.split('\n').let { if (it.size > 1 && it.last().isEmpty()) it.dropLast(1) else it }
    val rows = ArrayList<Row>(lines.size)
    var old = 1
    var new = 1
    for (line in lines) {
        val h = parseHunkHeader(line)
        when {
            h != null -> {
                old = h.oldStart
                new = h.newStart
                rows += Row(DiffLineKind.HUNK, null, null, line)
            }
            line.startsWith("+") -> rows += Row(DiffLineKind.ADDED, null, new++, line)
            line.startsWith("-") -> rows += Row(DiffLineKind.REMOVED, old++, null, line)
            line.isEmpty() || line.startsWith(" ") -> rows += Row(DiffLineKind.OTHER, old++, new++, line, isContext = true)
            // a file name line ("▸ app.py"), "\ No newline at end of file"
            else -> rows += Row(DiffLineKind.OTHER, null, null, line)
        }
    }
    // unchanged lines further than [context] rows from any change are folded
    val changes = rows.indices.filter { rows[it].kind == DiffLineKind.ADDED || rows[it].kind == DiffLineKind.REMOVED }
    val keep = BooleanArray(rows.size) { !rows[it].isContext || changes.isEmpty() }
    for (c in changes) for (i in maxOf(0, c - context)..minOf(rows.lastIndex, c + context)) keep[i] = true
    val shown = ArrayList<Row>(rows.size)
    var i = 0
    while (i < rows.size) {
        if (keep[i]) { shown += rows[i]; i++; continue }
        var j = i
        while (j < rows.size && !keep[j]) j++
        if (j - i == 1) shown += rows[i] // one line: just show it
        else shown += Row(DiffLineKind.FOLD, null, null, foldLabel(j - i))
        i = j
    }
    val width = maxOf(1, shown.maxOfOrNull { maxOf(it.old ?: 0, it.new ?: 0) }?.toString()?.length ?: 1)
    fun num(n: Int?) = (n?.toString() ?: "").padStart(width)
    val text = StringBuilder()
    shown.forEachIndexed { k, r ->
        if (k > 0) text.append('\n')
        text.append(num(r.old)).append(' ').append(num(r.new)).append(" │ ").append(r.text)
    }
    return DiffView(text.toString(), shown.map { it.kind }, width * 2 + 4)
}

/** The rows of [view] (or the start of them, [shownText]: the card's preview) with their gutter and colours. */
internal fun highlightDiffView(shownText: String, view: DiffView, colors: DiffColors): AnnotatedString {
    val lines = shownText.split('\n')
    val kinds = lines.indices.map { view.kinds.getOrNull(it) ?: DiffLineKind.OTHER }
    val words = wordHighlights(lines, kinds) { line ->
        stripDiffMarker(line.substring(minOf(view.gutterLength, line.length)))
    }
    return buildAnnotatedString {
        lines.forEachIndexed { i, line ->
            if (i > 0) append('\n')
            val lineStart = length
            val cut = minOf(view.gutterLength, line.length)
            withStyle(SpanStyle(color = colors.gutter)) { append(line, 0, cut) }
            val rest = line.substring(cut)
            when (kinds[i]) {
                DiffLineKind.ADDED -> {
                    withStyle(SpanStyle(color = colors.addedText, background = colors.addedBg)) { append(rest) }
                    addWordBackground(lineStart, line.length, cut + 1, words[i].orEmpty(), colors.addedWordBg)
                }
                DiffLineKind.REMOVED -> {
                    withStyle(SpanStyle(color = colors.removedText, background = colors.removedBg)) { append(rest) }
                    addWordBackground(lineStart, line.length, cut + 1, words[i].orEmpty(), colors.removedWordBg)
                }
                DiffLineKind.HUNK -> withStyle(SpanStyle(color = colors.hunk)) { append(rest) }
                DiffLineKind.FOLD -> withStyle(SpanStyle(color = colors.gutter, fontStyle = androidx.compose.ui.text.font.FontStyle.Italic)) { append(rest) }
                DiffLineKind.OTHER -> append(rest)
            }
        }
    }
}
