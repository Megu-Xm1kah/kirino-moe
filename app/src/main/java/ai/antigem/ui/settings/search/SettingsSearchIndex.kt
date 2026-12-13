package ai.antigem.ui.settings.search

import ai.antigem.ui.settings.SettingsSection
import java.text.Normalizer

/**
 * Settings search: what can be found and how a query finds it. Everything is in memory: the rows come from the index
 * the build writes (GeneratedSettingsIndex), the pages from [SettingsSection] and the agents' page enums, a few lists
 * (themes, languages, pets, MCP servers) from the app. The search texts are folded once per language; a keystroke
 * then scans about a thousand short strings, well under a millisecond.
 */
internal class SettingsIndexEntry(
    /** The same in every language (recently opened results are kept by it). */
    val id: String,
    val section: SettingsSection,
    /** A sub-page of [section]: a ClaudeSettingsPage / OpenCodeSettingsPage / CodexSettingsPage name. */
    val page: String?,
    val title: String,
    val hint: String?,
    val keywords: String,
    /** The Jarvis setting key whose value the result shows. */
    val jarvis: String?,
    val kind: Kind,
    /** Where it is, e.g. "Agents › Chat alerts"; the page itself is not in it for [Kind.PAGE]. */
    val path: String,
) {
    enum class Kind { PAGE, SETTING, ITEM }
}

/** One search result: [ranges] are the matched parts of the title (for highlighting). */
internal class SettingsHit(val entry: SettingsIndexEntry, val score: Int, val ranges: List<IntRange>)

internal class SettingsSearchIndex(entries: List<SettingsIndexEntry>) {
    private class Item(val e: SettingsIndexEntry) {
        val title = fold(e.title)
        val titleStarts = wordStarts(title)
        val keywords = fold(e.keywords)
        val keywordStarts = wordStarts(keywords)
        val path = fold(e.path)
        val pathStarts = wordStarts(path)
        val hint = e.hint?.let { fold(it) } ?: ""
        val hintStarts = wordStarts(hint)
        // the words a typo may be in: the title's and the keywords'
        val words: List<String> = (splitWords(title) + splitWords(keywords)).filter { it.length >= 3 }
    }

    private val items = entries.map { Item(it) }
    val size: Int get() = items.size

    fun byId(id: String): SettingsIndexEntry? = items.firstOrNull { it.e.id == id }?.e

    /** The best [limit] results for [query]: every word of it must match somewhere. */
    fun search(query: String, limit: Int = 80): List<SettingsHit> {
        val tokens = splitWords(fold(query))
        if (tokens.isEmpty()) return emptyList()
        val hits = ArrayList<SettingsHit>()
        for (it in items) {
            var total = 0
            var ranges: MutableList<IntRange>? = null
            var ok = true
            for (t in tokens) {
                val s = score(it, t)
                if (s == 0) { ok = false; break }
                total += s
                titleRange(it, t)?.let { r -> (ranges ?: ArrayList<IntRange>().also { l -> ranges = l }).add(r) }
            }
            if (!ok) continue
            // the page itself before the rows in it; shorter titles first among equals ("Theme" before "Theme mode")
            if (it.e.kind == SettingsIndexEntry.Kind.PAGE) total += 6
            total -= (it.title.length / 12).coerceAtMost(5)
            hits += SettingsHit(it.e, total, ranges.orEmpty())
        }
        hits.sortWith(compareByDescending<SettingsHit> { it.score }.thenBy { it.entry.title.length })
        return if (hits.size > limit) hits.subList(0, limit) else hits
    }

    private fun score(it: Item, t: String): Int = when {
        it.title.startsWith(t) -> 120
        startsAWord(it.title, it.titleStarts, t) -> 100
        it.title.contains(t) -> 60
        startsAWord(it.keywords, it.keywordStarts, t) -> 55
        startsAWord(it.path, it.pathStarts, t) -> 35
        startsAWord(it.hint, it.hintStarts, t) -> 25
        it.keywords.contains(t) || it.path.contains(t) -> 20
        t.length >= 3 && it.hint.contains(t) -> 12
        t.length >= 4 && it.words.any { w -> oneTypo(t, w) } -> 8
        else -> 0
    }

    /** Where [t] shows in the title: at a word's start if it can, else anywhere. */
    private fun titleRange(it: Item, t: String): IntRange? {
        for (s in it.titleStarts) if (it.title.startsWith(t, s)) return s until s + t.length
        val i = it.title.indexOf(t)
        return if (i >= 0) i until i + t.length else null
    }

    companion object {
        /**
         * Lowercase without accents, one char for one char (so a match's place is the same in the shown title).
         * ASCII directly; other letters through Unicode decomposition.
         */
        fun fold(s: String): String {
            val out = CharArray(s.length)
            for (i in s.indices) {
                val c = s[i]
                out[i] = if (c.code < 128) c.lowercaseChar() else foldCache.getOrPut(c) {
                    Normalizer.normalize(c.toString(), Normalizer.Form.NFD).firstOrNull()?.lowercaseChar() ?: c
                }
            }
            return String(out)
        }

        /** Non-ASCII letters folded so far (a translated index has thousands of them, from a few dozen letters). */
        private val foldCache = java.util.concurrent.ConcurrentHashMap<Char, Char>()

        private fun isWordChar(c: Char) = c.isLetterOrDigit()

        fun splitWords(s: String): List<String> {
            val out = ArrayList<String>()
            var start = -1
            for (i in s.indices) {
                if (isWordChar(s[i])) { if (start < 0) start = i }
                else if (start >= 0) { out += s.substring(start, i); start = -1 }
            }
            if (start >= 0) out += s.substring(start)
            return out
        }

        fun wordStarts(s: String): IntArray {
            val out = ArrayList<Int>()
            for (i in s.indices) if (isWordChar(s[i]) && (i == 0 || !isWordChar(s[i - 1]))) out += i
            return out.toIntArray()
        }

        private fun startsAWord(s: String, starts: IntArray, t: String): Boolean {
            for (i in starts) if (s.startsWith(t, i)) return true
            return false
        }

        /** [t] is [w]'s start (or all of [w]) with one letter wrong, missing, extra or two swapped. */
        fun oneTypo(t: String, w: String): Boolean {
            for (len in intArrayOf(t.length, t.length - 1, t.length + 1)) {
                if (len < 3 || len > w.length) continue
                if (within1(t, w, len)) return true
            }
            return false
        }

        private fun within1(a: String, w: String, bLen: Int): Boolean {
            var i = 0
            var j = 0
            var edits = 0
            while (i < a.length && j < bLen) {
                if (a[i] == w[j]) { i++; j++; continue }
                if (++edits > 1) return false
                when {
                    // two letters swapped
                    i + 1 < a.length && j + 1 < bLen && a[i] == w[j + 1] && a[i + 1] == w[j] -> { i += 2; j += 2 }
                    a.length > bLen -> i++
                    a.length < bLen -> j++
                    else -> { i++; j++ }
                }
            }
            return edits + (a.length - i) + (bLen - j) <= 1
        }
    }
}
