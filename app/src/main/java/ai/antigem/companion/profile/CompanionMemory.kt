package ai.antigem.companion.profile

/** Number of most recent dated episodes included in rendered context by default. */
const val DEFAULT_MAX_CONTEXT_EPISODES = 10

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
 * omitted completely (including their headings), and at most [maxEpisodes] newest episodes are used.
 * Does no I/O.
 */
fun renderCompanionContext(
    persona: String,
    memory: CompanionMemory,
    disabledCategories: Set<CompanionMemoryCategory> = emptySet(),
    maxEpisodes: Int = DEFAULT_MAX_CONTEXT_EPISODES
): String {
    require(maxEpisodes >= 0) { "maxEpisodes must not be negative" }
    val sections = mutableListOf<String>()
    if (persona.isNotBlank()) {
        sections += "## Persona\n${persona.trimEnd()}"
    }
    for (category in CompanionMemoryCategory.markdownFiles) {
        if (category in disabledCategories) continue
        val content = memory.content(category)
        if (content.isNotBlank()) {
            sections += "## ${category.sectionTitle}\n${content.trimEnd()}"
        }
    }
    if (CompanionMemoryCategory.EPISODES !in disabledCategories && maxEpisodes > 0) {
        val episodes = memory.episodes.sortedBy { it.date }.takeLast(maxEpisodes)
        if (episodes.isNotEmpty()) {
            sections += "## Episodes\n" + episodes.joinToString("\n\n") { episode ->
                "### ${episode.date}\n${episode.content.trimEnd()}"
            }
        }
    }
    return sections.joinToString("\n\n")
}

/** Renders this profile's persona plus its active memory, honoring its disabled categories. */
fun CompanionProfile.renderContext(
    memory: CompanionMemory,
    maxEpisodes: Int = DEFAULT_MAX_CONTEXT_EPISODES
): String = renderCompanionContext(
    persona = persona,
    memory = memory,
    disabledCategories = config.disabledMemoryCategories,
    maxEpisodes = maxEpisodes
)
