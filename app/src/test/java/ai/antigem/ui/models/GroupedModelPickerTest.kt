package ai.antigem.ui.models

import ai.antigem.domain.model.AiModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupedModelPickerTest {

    private val sampleModels = listOf(
        AiModel(id = "sail/model-a", displayName = "Sail A", baseName = "Sail", description = "fast"),
        AiModel(id = "sail/model-b", displayName = "Sail B", baseName = "Sail", description = "smart"),
        AiModel(id = "gemini-web/gemini-helium", displayName = "gemini-helium", baseName = "Gemini Web", description = "web"),
        AiModel(id = "gemini-web/gemini-neon", displayName = "gemini-neon", baseName = "Gemini Web", description = "pro"),
        AiModel(id = "apinex/alpha", displayName = "Alpha", baseName = "Apinex", description = "other")
    )

    private val providerOf: (AiModel) -> String = { it.id.substringBefore('/') }

    @Test
    fun allTabFloatsPinnedModelsToTopWithinProvider() {
        val sections = buildGroupedModelSections(
            models = sampleModels,
            providerIdOf = providerOf,
            tab = ModelPickerTab.ALL,
            query = "",
            pinnedIds = setOf("sail/model-b", "gemini-web/gemini-neon"),
            customProviderIds = setOf("gemini-web")
        )
        assertEquals(3, sections.size)
        val sail = sections.first { it.providerId == "sail" }
        assertEquals(listOf("sail/model-b", "sail/model-a"), sail.models.map { it.id })
        assertEquals(1, sail.pinnedCount)

        val gemini = sections.first { it.providerId == "gemini-web" }
        assertEquals(listOf("gemini-web/gemini-neon", "gemini-web/gemini-helium"), gemini.models.map { it.id })
        assertEquals(1, gemini.pinnedCount)
    }

    @Test
    fun pinnedTabReturnsOnlyPinnedModels() {
        val sections = buildGroupedModelSections(
            models = sampleModels,
            providerIdOf = providerOf,
            tab = ModelPickerTab.PINNED,
            query = "",
            pinnedIds = setOf("sail/model-b", "apinex/alpha"),
            customProviderIds = setOf("gemini-web")
        )
        assertEquals(1, sections.size)
        assertEquals(listOf("sail/model-b", "apinex/alpha"), sections.first().models.map { it.id })
    }

    @Test
    fun customTabKeepsOnlyCustomProviders() {
        val sections = buildGroupedModelSections(
            models = sampleModels,
            providerIdOf = providerOf,
            tab = ModelPickerTab.CUSTOM,
            query = "",
            pinnedIds = emptySet(),
            customProviderIds = setOf("gemini-web")
        )
        assertEquals(1, sections.size)
        assertEquals("gemini-web", sections.first().providerId)
        assertEquals(2, sections.first().models.size)
    }

    @Test
    fun searchFiltersAcrossProviderAndModelNames() {
        val sections = buildGroupedModelSections(
            models = sampleModels,
            providerIdOf = providerOf,
            tab = ModelPickerTab.ALL,
            query = "neon",
            pinnedIds = emptySet(),
            customProviderIds = setOf("gemini-web")
        )
        assertEquals(1, sections.size)
        assertEquals(listOf("gemini-web/gemini-neon"), sections.first().models.map { it.id })
    }

    @Test
    fun pinnedTabEmptyWhenNoPins() {
        val sections = buildGroupedModelSections(
            models = sampleModels,
            providerIdOf = providerOf,
            tab = ModelPickerTab.PINNED,
            query = "",
            pinnedIds = emptySet(),
            customProviderIds = emptySet()
        )
        assertTrue(sections.isEmpty())
    }
}
