package ai.antigem.ui.fx

import ai.antigem.domain.model.AiModel
import ai.antigem.domain.model.ModelFamily
import org.junit.Assert.assertEquals
import org.junit.Test

class FxModelPickerTest {
    private fun model(id: String, name: String, description: String = "") =
        AiModel(id = id, displayName = name, description = description, family = ModelFamily.OTHER)

    private val models = listOf(
        model("deepseek/v4-flash", "V4 Flash", "fast"),
        model("sail/large", "Sail Large", "the long one"),
        model("plain-id", "Plain")
    )

    @Test fun blankQueryKeepsEveryModel() {
        assertEquals(models, fxFilterModels(models, "  "))
    }

    @Test fun queryMatchesNameIdOrDescription() {
        assertEquals(listOf("deepseek/v4-flash"), fxFilterModels(models, "flash").map { it.id })
        assertEquals(listOf("sail/large"), fxFilterModels(models, "SAIL").map { it.id })
        assertEquals(listOf("sail/large"), fxFilterModels(models, "long").map { it.id })
        assertEquals(emptyList<AiModel>(), fxFilterModels(models, "nothing"))
    }

    @Test fun composerNamePrefersTheListedName() {
        assertEquals("V4 Flash", fxComposerModelName(models, "deepseek/v4-flash"))
    }

    @Test fun composerNameFallsBackToTheIdsLastPart() {
        assertEquals("unlisted", fxComposerModelName(models, "provider/unlisted"))
        assertEquals("plain", fxComposerModelName(emptyList(), "plain"))
    }

    @Test fun composerNameIsBlankWithoutAModel() {
        assertEquals("", fxComposerModelName(emptyList(), ""))
    }
}
