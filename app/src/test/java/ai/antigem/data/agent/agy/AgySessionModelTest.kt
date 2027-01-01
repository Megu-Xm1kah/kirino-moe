package ai.antigem.data.agent.agy

import ai.antigem.domain.model.AiModel
import ai.antigem.domain.model.QuotaPillWindow
import org.junit.Assert.*
import org.junit.Test

class AgySessionModelTest {
    private val base = "gemini-4-neon"
    private val catalog = listOf("low", "medium").map {
        AiModel("$base-$it", "Neon ($it)", baseName = base, groupKey = base, levelKey = it)
    }

    @Test fun liveEffortResolvesOnlyAnAdvertisedVariant() {
        assertEquals("$base-medium", agyModelId(base, "medium", catalog))
        assertEquals("$base-medium", agyModelId("$base-medium", "medium", catalog))
        assertEquals("$base-low", agyModelId("$base-medium", "low", catalog))
        assertEquals(base, agyModelId(base, "medium", emptyList()))
        assertEquals(base, agyModelId(base, "", catalog))
        assertEquals(base, agyModelId(base, "unknown", catalog))
        assertEquals("", agyModelId("", "low", catalog))
        assertEquals("other", agyModelId("other", "medium", catalog))
    }

    @Test fun statusKeepsSessionEvidenceAcrossEffortChanges() {
        val active = AgyRemoteSessionStatus(id = "s", state = "running", model = base, effort = "medium")
        val first = workerStatus("s", active, emptyList())
        assertEquals("$base-medium", agyModelId(first.model, first.effort, catalog))
        val next = workerStatus("s", active.copy(effort = "low"), emptyList())
        assertEquals("$base-low", agyModelId(next.model, next.effort, catalog))
        assertTrue(runCatching { workerStatus("other", active, emptyList()) }.isFailure)
    }

    @Test fun quotaUsesTheResolvedModelAndDisappearsWithoutUsage() {
        val usage = AgyRemoteUsage("one", listOf(AgyRemoteUsageGroup("Gemini", AgyRemoteUsageWindow(92.0))))
        val selected = agyModelId(base, "medium", catalog)
        val quotas = agyModelQuotas(catalog, usage.quotaSummary(), mapOf(base to "gemini"), QuotaPillWindow.FIVE_HOUR)
        assertEquals(0.92f, quotas.single { it.modelId == selected }.pillFraction!!, 0.0001f)
        assertTrue(agyModelQuotas(catalog, AgyRemoteUsage().quotaSummary(), emptyMap(), QuotaPillWindow.FIVE_HOUR).isEmpty())
    }

    @Test fun usageRequiresTheSameKnownAccount() {
        assertTrue(agyUsageMatches("A@example.org", "a@example.org"))
        assertFalse(agyUsageMatches("a", "b"))
        assertFalse(agyUsageMatches("a", ""))
        assertFalse(agyUsageMatches("", ""))
    }
}
