package ai.antigem.ui.components

import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.AiModel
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

    @Test fun resolvesAgyModelPlaceholderToDisplayName() {
        val models = listOf(
            AiModel(id = "MODEL_PLACEHOLDER_M533", displayName = "Gemini Neon (Medium)"),
            AiModel(id = "custom-id", displayName = "Gemini Pro (High)", key = "MODEL_PLACEHOLDER_M999"),
        )
        val resolved = resolveCallbackModelName("MODEL_PLACEHOLDER_M533", models)
        assertEquals("Gemini Neon (Medium)", resolved)
        assertEquals(CallbackModel("Gemini Neon", "medium"), formatCallbackModel(resolved))
        assertEquals("Gemini Pro (High)", resolveCallbackModelName("MODEL_PLACEHOLDER_M999", models))
        assertEquals("MODEL_PLACEHOLDER_UNKNOWN", resolveCallbackModelName("MODEL_PLACEHOLDER_UNKNOWN", models))
        assertEquals("gpt-5.4", resolveCallbackModelName("gpt-5.4", models))
        assertEquals(null, resolveCallbackModelName(null, models))
    }

    @Test fun distinguishesOutcomesWithoutInferringSuccess() {
        assertEquals(CallbackOutcome.FINISHED, callbackOutcome("idle", false, false, false))
        assertEquals(CallbackOutcome.ERROR, callbackOutcome("idle", false, true, false))
        assertEquals(CallbackOutcome.WAITING, callbackOutcome("waiting (busy)", false, false, false))
        assertEquals(CallbackOutcome.BUSY, callbackOutcome("running", false, false, false))
        assertEquals(CallbackOutcome.BUSY, callbackOutcome("idle", false, false, true))
        assertEquals(CallbackOutcome.UNKNOWN, callbackOutcome("unknown", false, false, false))
    }

    @Test fun resolvesHarnessAgentFromExplicitOrLabel() {
        assertEquals(AgentKind.CODEX, resolveCallbackAgent(AgentKind.CODEX, "unknown"))
        assertEquals(AgentKind.AGY, resolveCallbackAgent(null, "Antigravity"))
        assertEquals(AgentKind.AGY, resolveCallbackAgent(null, "agy"))
        assertEquals(AgentKind.OPENCODE, resolveCallbackAgent(null, "OpenCode"))
        assertEquals(AgentKind.CODEX, resolveCallbackAgent(null, "Codex"))
        assertEquals(AgentKind.CLAUDE, resolveCallbackAgent(null, "Claude"))
        assertEquals(AgentKind.DSH, resolveCallbackAgent(null, "DeepSeek Harness"))
        assertEquals(AgentKind.DSH, resolveCallbackAgent(null, "dsh"))
        assertEquals(null, resolveCallbackAgent(null, "CustomAgent"))
    }
}
