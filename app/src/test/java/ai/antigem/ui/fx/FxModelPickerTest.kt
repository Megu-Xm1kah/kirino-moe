package ai.antigem.ui.fx

import ai.antigem.data.agent.fx.FxPreferences
import ai.antigem.data.agent.fx.FxState
import ai.antigem.domain.model.AiModel
import ai.antigem.domain.model.ModelFamily
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    @Test fun composerNameFallsBackToTheIdsLastPartOnlyWithoutACatalog() {
        // a catalog that does not offer the model (another provider's) is never shown as this chat's model
        assertEquals("", fxComposerModelName(models, "provider/unlisted"))
        assertEquals("unlisted", fxComposerModelName(emptyList(), "provider/unlisted"))
        assertEquals("plain", fxComposerModelName(emptyList(), "plain"))
    }

    @Test fun nextSendUsesTheSavedPermissionNotTheLiveMode() {
        // the pill and the dialog show what applyChatConfig will use: the saved preference
        assertEquals(FxPreferences.MODE_ASK, fxNextPermission(FxPreferences.MODE_ASK, FxPreferences.MODE_FULL_ACCESS))
        assertEquals(FxPreferences.MODE_FULL_ACCESS, fxNextPermission(FxPreferences.MODE_FULL_ACCESS, FxPreferences.MODE_ASK))
        assertEquals(FxPreferences.MODE_ASK, fxNextPermission("bogus", FxPreferences.MODE_FULL_ACCESS))
    }

    @Test fun effortChoicesComeFromTheModelNotAStaticList() {
        // the live ACP session wins, then the bridge's configured levels for this model
        assertEquals(listOf("low"), fxEffortChoices(listOf("low"), listOf("low", "medium", "xhigh")))
        assertEquals(listOf("low", "medium", "xhigh"), fxEffortChoices(emptyList(), listOf("low", "medium", "xhigh")))
        // a model the bridge knows offers no levels: only Auto remains, never the generic ladder
        assertEquals(emptyList<String>(), fxEffortChoices(emptyList(), emptyList()))
        // not answered yet: the generic ladder is the offline fallback
        assertEquals(FxPreferences.EFFORT_FALLBACK, fxEffortChoices(emptyList(), null))
    }

    @Test fun aStaleEffortIsNotShown() {
        assertEquals("high", fxComposerEffort(listOf("low", "high"), "high"))
        assertEquals("", fxComposerEffort(listOf("low", "high"), "max"))
        assertEquals("", fxComposerEffort(emptyList(), "high"))
        assertEquals("", fxComposerEffort(listOf("high"), " "))
    }

    @Test fun composerNameIsBlankWithoutAModel() {
        assertEquals("", fxComposerModelName(emptyList(), ""))
    }

    @Test fun anOfflineOrErrorStateStillLetsTheUserSend() {
        // sending retries the connection and reports the real error; only a bridge that says fx is
        // disabled or outdated blocks the composer
        assertTrue(fxCanSend(FxState.IDLE))
        assertTrue(fxCanSend(FxState.CHECKING))
        assertTrue(fxCanSend(FxState.READY))
        assertTrue(fxCanSend(FxState.OFFLINE))
        assertTrue(fxCanSend(FxState.ERROR))
        assertFalse(fxCanSend(FxState.DISABLED))
        assertFalse(fxCanSend(FxState.OUTDATED))
    }
}
