package ai.antigem.companion.profile

/** Number of most recent dated episodes included in rendered context by default. */
const val DEFAULT_MAX_CONTEXT_EPISODES = 10

/** Hard cap on caller-supplied episode counts for rendered context. */
const val MAX_CONTEXT_EPISODES = 20

/** UTF-8 byte cap of rendered context by default, including section headings. */
const val DEFAULT_MAX_CONTEXT_BYTES = 6400

/** Hard cap on caller-supplied rendered context size. */
const val MAX_CONTEXT_BYTES = 64 * 1024

private const val CONTEXT_SECTION_SEPARATOR = "\n\n"
private const val PERSONA_HEADING = "## Persona"
private const val EPISODES_HEADING = "## Episodes"
private const val PERSONA_WEIGHT = 3
private const val NOTE_WEIGHT = 2
private const val EPISODES_WEIGHT = 3

/** One dated recap, read from `memory/episodes/<date>.md`. [date] is ISO `YYYY-MM-DD`. */
data class CompanionEpisode(
    val date: String,
    val content: String
)

/**
 * A read-only snapshot of a companion's personal memory. It is strictly separate from project
 * engineering memory and never captures anything automatically.
 */
data class CompanionMemory(
    val preferences: String = "",
    val relationships: String = "",
    val ongoing: String = "",
    val episodes: List<CompanionEpisode> = emptyList()
) {
    /** Content of a single-file category; episodes are exposed through [episodes]. */
    fun content(category: CompanionMemoryCategory): String = when (category) {
        CompanionMemoryCategory.PREFERENCES -> preferences
        CompanionMemoryCategory.RELATIONSHIPS -> relationships
        CompanionMemoryCategory.ONGOING -> ongoing
        CompanionMemoryCategory.EPISODES ->
            throw IllegalArgumentException("Episodes are stored individually; read CompanionMemory.episodes")
    }

    fun isBlank(): Boolean =
        preferences.isBlank() && relationships.isBlank() && ongoing.isBlank() && episodes.all { it.content.isBlank() }
}

/**
 * Renders the bounded companion context that a harness may inject. Disabled memory categories are
 * omitted completely (including their headings), at most [maxEpisodes] (hard-capped at
 * [MAX_CONTEXT_EPISODES]) newest episodes are used, and output is at most [maxBytes] (hard-capped
 * at [MAX_CONTEXT_BYTES]) UTF-8 bytes including headings. Does no I/O and never modifies stored text.
 */
fun renderCompanionContext(
    persona: String,
    memory: CompanionMemory,
    disabledCategories: Set<CompanionMemoryCategory> = emptySet(),
    maxEpisodes: Int = DEFAULT_MAX_CONTEXT_EPISODES,
    maxBytes: Int = DEFAULT_MAX_CONTEXT_BYTES
): String {
    require(maxEpisodes >= 0) { "maxEpisodes must not be negative" }
    require(maxBytes >= 0) { "maxBytes must not be negative" }
    val byteBudget = maxBytes.coerceAtMost(MAX_CONTEXT_BYTES)
    if (byteBudget == 0) return ""
    val episodeLimit = maxEpisodes.coerceAtMost(MAX_CONTEXT_EPISODES)

    val sections = mutableListOf<ContextSection>()
    if (persona.isNotBlank()) {
        val content = persona.trimEnd()
        val heading = "$PERSONA_HEADING\n"
        sections += ContextSection(
            weight = PERSONA_WEIGHT,
            heading = heading,
            content = content,
            episodes = null,
            fullText = heading + content
        )
    }
    for (category in CompanionMemoryCategory.markdownFiles) {
        if (category in disabledCategories) continue
        val content = memory.content(category).trimEnd()
        if (content.isNotBlank()) {
            val heading = "## ${category.sectionTitle}\n"
            sections += ContextSection(
                weight = NOTE_WEIGHT,
                heading = heading,
                content = content,
                episodes = null,
                fullText = heading + content
            )
        }
    }
    if (CompanionMemoryCategory.EPISODES !in disabledCategories && episodeLimit > 0) {
        val episodes = memory.episodes
            .filter { it.content.isNotBlank() }
            .sortedBy { it.date }
            .takeLast(episodeLimit)
        if (episodes.isNotEmpty()) {
            val heading = "$EPISODES_HEADING\n"
            val blocks = episodes.map { episode ->
                "### ${episode.date}\n${episode.content.trimEnd()}"
            }
            sections += ContextSection(
                weight = EPISODES_WEIGHT,
                heading = heading,
                content = "",
                episodes = episodes,
                fullText = heading + blocks.joinToString(CONTEXT_SECTION_SEPARATOR)
            )
        }
    }
    if (sections.isEmpty()) return ""

    val full = sections.joinToString(CONTEXT_SECTION_SEPARATOR) { it.fullText }
    if (utf8Length(full) <= byteBudget) return full
    return renderBoundedSections(sections, byteBudget)
}

/** Renders this profile's persona plus its active memory, honoring its disabled categories. */
fun CompanionProfile.renderContext(
    memory: CompanionMemory,
    maxEpisodes: Int = DEFAULT_MAX_CONTEXT_EPISODES,
    maxBytes: Int = DEFAULT_MAX_CONTEXT_BYTES
): String = renderCompanionContext(
    persona = persona,
    memory = memory,
    disabledCategories = config.disabledMemoryCategories,
    maxEpisodes = maxEpisodes,
    maxBytes = maxBytes
)

private data class ContextSection(
    val weight: Int,
    val heading: String,
    val content: String,
    val episodes: List<CompanionEpisode>?,
    val fullText: String
)

private fun renderBoundedSections(sections: List<ContextSection>, maxBytes: Int): String {
    val separatorBytes = utf8Length(CONTEXT_SECTION_SEPARATOR)
    val available = maxBytes - separatorBytes * (sections.size - 1)
    if (available <= 0) return ""

    val fullBytes = sections.map { utf8Length(it.fullText) }
    val budgets = IntArray(sections.size)
    val settled = BooleanArray(sections.size)
    var pool = available
    while (true) {
        val weightSum = sections.indices.filter { !settled[it] }.sumOf { sections[it].weight }
        if (weightSum == 0) break
        val satisfied = mutableListOf<Int>()
        for (i in sections.indices) {
            if (settled[i]) continue
            val share = (pool.toLong() * sections[i].weight / weightSum).toInt()
            if (fullBytes[i] <= share) satisfied += i
        }
        if (satisfied.isEmpty()) {
            for (i in sections.indices) {
                if (settled[i]) continue
                budgets[i] = (pool.toLong() * sections[i].weight / weightSum).toInt()
            }
            break
        }
        for (i in satisfied) {
            budgets[i] = fullBytes[i]
            pool -= fullBytes[i]
            settled[i] = true
        }
    }

    val rendered = mutableListOf<String>()
    for (i in sections.indices) {
        if (settled[i]) {
            rendered += sections[i].fullText
        } else {
            val text = renderSectionWithin(sections[i], budgets[i])
            if (text != null) rendered += text
        }
    }
    return rendered.joinToString(CONTEXT_SECTION_SEPARATOR)
}

private fun renderSectionWithin(section: ContextSection, budgetBytes: Int): String? {
    if (budgetBytes <= 0) return null
    val episodes = section.episodes
    if (episodes != null) return renderEpisodesWithin(section.heading, episodes, budgetBytes)
    val headingBytes = utf8Length(section.heading)
    if (budgetBytes <= headingBytes) return null
    val content = truncateUtf8Bytes(section.content, budgetBytes - headingBytes).trimEnd()
    if (content.isEmpty()) return null
    return section.heading + content
}

/**
 * Fits as many newest episodes as possible, preferring the newest one (truncating it first if it
 * alone is too large) and never emitting a date heading without content.
 */
private fun renderEpisodesWithin(
    heading: String,
    episodes: List<CompanionEpisode>,
    budgetBytes: Int
): String? {
    val headingBytes = utf8Length(heading)
    if (budgetBytes <= headingBytes) return null
    val separatorBytes = utf8Length(CONTEXT_SECTION_SEPARATOR)
    var remaining = budgetBytes - headingBytes
    val newestFirst = mutableListOf<String>()
    for (episode in episodes.asReversed()) {
        val blockHeading = "### ${episode.date}\n"
        val blockHeadingBytes = utf8Length(blockHeading)
        val separator = if (newestFirst.isEmpty()) 0 else separatorBytes
        val contentBudget = remaining - separator - blockHeadingBytes
        if (contentBudget <= 0) break
        val content = episode.content.trimEnd()
        val prefix = truncateUtf8Bytes(content, contentBudget).trimEnd()
        if (prefix.isEmpty()) break
        newestFirst += blockHeading + prefix
        remaining -= separator + blockHeadingBytes + utf8Length(prefix)
        if (prefix.length < content.length) break
    }
    if (newestFirst.isEmpty()) return null
    return heading + newestFirst.asReversed().joinToString(CONTEXT_SECTION_SEPARATOR)
}

/** UTF-8 encoded byte length of [text] without allocating a byte array. */
internal fun utf8Length(text: String): Int {
    var bytes = 0
    var i = 0
    while (i < text.length) {
        val c = text[i]
        if (Character.isHighSurrogate(c) && i + 1 < text.length && Character.isLowSurrogate(text[i + 1])) {
            bytes += 4
            i += 2
        } else {
            bytes += when {
                c.code <= 0x7F -> 1
                c.code <= 0x7FF -> 2
                else -> 3
            }
            i += 1
        }
    }
    return bytes
}

/** Longest prefix of [text] whose UTF-8 encoding is at most [maxBytes], never splitting a code point. */
internal fun truncateUtf8Bytes(text: String, maxBytes: Int): String {
    if (maxBytes <= 0 || text.isEmpty()) return ""
    var bytes = 0
    var i = 0
    while (i < text.length) {
        val c = text[i]
        val codePointBytes: Int
        val charCount: Int
        if (Character.isHighSurrogate(c) && i + 1 < text.length && Character.isLowSurrogate(text[i + 1])) {
            codePointBytes = 4
            charCount = 2
        } else {
            codePointBytes = when {
                c.code <= 0x7F -> 1
                c.code <= 0x7FF -> 2
                else -> 3
            }
            charCount = 1
        }
        if (bytes + codePointBytes > maxBytes) break
        bytes += codePointBytes
        i += charCount
    }
    return text.substring(0, i)
}
