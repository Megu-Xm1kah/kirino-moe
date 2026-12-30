package ai.antigem.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class CallbackMetadataTest {
    @Test fun splitsOnlyOneFinalLevel() {
        for (level in listOf("none", "minimal", "low", "medium", "high", "xhigh", "max", "ultra")) {
            assertEquals(CallbackModel("org/a.b-v2:7b", level), formatCallbackModel("org/a.b-v2:7b:$level"))
        }
        assertEquals(CallbackModel("a:high", "high"), formatCallbackModel("a:high (High)"))
        assertEquals(CallbackModel("a", "high"), formatCallbackModel("a (High)", "high"))
        assertEquals(CallbackModel("a", "low"), formatCallbackModel("a:xhigh", "low"))
    }

    @Test fun preservesUnknownTagsAndPunctuation() {
        for (model in listOf("a:free", "a:7b", "a:custom", "a (Preview)", "a:high-beta", ":high")) {
            assertEquals(CallbackModel(model, null), formatCallbackModel(model, " "))
        }
        assertEquals(CallbackModel("", null), formatCallbackModel(null))
    }

    @Test fun distinguishesOutcomesWithoutInferringSuccess() {
        assertEquals(CallbackOutcome.FINISHED, callbackOutcome("idle", false, false, false))
        assertEquals(CallbackOutcome.ERROR, callbackOutcome("idle", false, true, false))
        assertEquals(CallbackOutcome.WAITING, callbackOutcome("waiting (busy)", false, false, false))
        assertEquals(CallbackOutcome.BUSY, callbackOutcome("running", false, false, false))
        assertEquals(CallbackOutcome.BUSY, callbackOutcome("idle", false, false, true))
        assertEquals(CallbackOutcome.UNKNOWN, callbackOutcome("unknown", false, false, false))
    }
}
