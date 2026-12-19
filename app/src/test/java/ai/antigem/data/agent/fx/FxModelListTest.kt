package ai.antigem.data.agent.fx

import ai.antigem.domain.model.AiModel
import ai.antigem.domain.model.ModelFamily
import org.junit.Assert.assertEquals
import org.junit.Test

/** The picker's model list: ACP's live options merged with the provider's bridge models. */
class FxModelListTest {

    private fun model(id: String, name: String = id, description: String = "") =
        AiModel(id = id, displayName = name, description = description, family = ModelFamily.OTHER, key = id)

    @Test
    fun oneSyntheticModelIsFilledInFromTheBridgeInOrder() {
        // the reported bug: ACP (or the pre-session default) advertises one model, the bridge knows 3
        val merged = fxMergedModels(
            acpModels = listOf(model("modelA")),
            providerModels = listOf("modelA", "modelB", "modelC")
        )
        assertEquals(listOf("modelA", "modelB", "modelC"), merged.map { it.id })
        assertEquals(3, merged.size)
        assertEquals(merged.map { it.id }.distinct(), merged.map { it.id })
    }

    @Test
    fun anOverlappingIdKeepsTheRicherAcpEntry() {
        val merged = fxMergedModels(
            acpModels = listOf(model("modelA", name = "Model A", description = "the good one")),
            providerModels = listOf("modelA", "modelB")
        )
        assertEquals("Model A", merged.first { it.id == "modelA" }.displayName)
        assertEquals("the good one", merged.first { it.id == "modelA" }.description)
        // the bridge-only model gets a plain entry
        assertEquals("modelB", merged.first { it.id == "modelB" }.displayName)
    }

    @Test
    fun duplicateBridgeIdsCollapseAndTheSavedModelStaysListed() {
        val merged = fxMergedModels(
            acpModels = listOf(model("modelA")),
            providerModels = listOf("modelA", "modelB", "modelA"),
            saved = "modelZ"
        )
        assertEquals(listOf("modelA", "modelB", "modelZ"), merged.map { it.id })
    }

    @Test
    fun aShorterBridgeListKeepsTheAcpOnlyModelsAfterTheBridgeOrder() {
        // bridge order first, then every ACP entry the bridge does not name: nothing is skipped by length
        val merged = fxMergedModels(
            acpModels = listOf(model("one"), model("two")),
            providerModels = listOf("other")
        )
        assertEquals(listOf("other", "one", "two"), merged.map { it.id })
    }

    @Test
    fun aLongerAcpListNeverDropsABridgeModel() {
        // the reported HIGH bug: ACP advertises more models than the bridge, its bridge-only models vanished
        val merged = fxMergedModels(
            acpModels = listOf(model("one"), model("two"), model("three")),
            providerModels = listOf("bridgeOnly", "one")
        )
        assertEquals(listOf("bridgeOnly", "one", "two", "three"), merged.map { it.id })
        assertEquals("one", merged.first { it.id == "one" }.displayName)
    }

    @Test
    fun savedAndActiveModelsAreKeptIndependently() {
        val merged = fxMergedModels(
            acpModels = listOf(model("active")),
            providerModels = listOf("active"),
            saved = "savedModel",
            active = "activeModel"
        )
        assertEquals(listOf("active", "savedModel", "activeModel"), merged.map { it.id })
    }

    @Test
    fun anEmptyBridgeStillKeepsTheAcpListAndTheSavedModel() {
        val merged = fxMergedModels(
            acpModels = listOf(model("modelA")),
            providerModels = emptyList(),
            saved = "modelB"
        )
        assertEquals(listOf("modelA", "modelB"), merged.map { it.id })
    }
}
