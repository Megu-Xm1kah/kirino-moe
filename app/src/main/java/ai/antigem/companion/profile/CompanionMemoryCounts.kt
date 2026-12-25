package ai.antigem.companion.profile

/**
 * Entry counts of a companion's personal memory, for the companion sheet info sidebar.
 *
 * A markdown category counts its entries, not its characters: non-blank lines that are not markdown
 * headings (`#`, `##`, …). Episodes count the dated recaps that hold any content. Nothing here reads
 * or changes stored text; it is always derived from a [CompanionMemory] snapshot.
 */
data class CompanionMemoryCounts(
    val preferences: Int = 0,
    val relationships: Int = 0,
    val ongoing: Int = 0,
    val episodes: Int = 0
) {
    /** Every counted entry across all four categories. */
    val total: Int get() = preferences + relationships + ongoing + episodes

    /** True when the companion has at least one remembered entry. */
    val hasAny: Boolean get() = total > 0

    companion object {
        /** An empty memory snapshot: nothing remembered yet. */
        val EMPTY = CompanionMemoryCounts()

        /** Counts the entries of [memory]; negative input cannot exist here, every count is >= 0. */
        fun from(memory: CompanionMemory?): CompanionMemoryCounts {
            if (memory == null) return EMPTY
            return CompanionMemoryCounts(
                preferences = countEntries(memory.preferences),
                relationships = countEntries(memory.relationships),
                ongoing = countEntries(memory.ongoing),
                episodes = memory.episodes.count { it.content.isNotBlank() }
            )
        }

        /**
         * Counts the entries of one markdown memory file: non-blank lines that are not markdown
         * headings. A null or blank file counts zero.
         */
        fun countEntries(text: String?): Int {
            if (text.isNullOrBlank()) return 0
            return text.lineSequence().count { line ->
                line.isNotBlank() && !isMarkdownHeading(line)
            }
        }

        private fun isMarkdownHeading(line: String): Boolean = line.trimStart().startsWith("#")
    }
}
