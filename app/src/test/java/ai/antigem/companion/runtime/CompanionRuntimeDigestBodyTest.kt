package ai.antigem.companion.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sheet's info sidebar shows the runtime digest text, so the body helper must stay exactly the
 * wrapped digest's content: same lines, same sanitization, same bound, but without the tags.
 */
class CompanionRuntimeDigestBodyTest {

    private fun snapshot(running: Int = 2, approvals: Int = 1, questions: Int = 1, workers: Int = 1) =
        CompanionActivitySnapshot(
            running = running,
            approvals = approvals,
            questions = questions,
            activeWorkers = workers,
            hubOnline = true,
        )

    @Test
    fun bodyIsTheWrappedDigestContentWithoutTags() {
        val snap = snapshot()
        val wrapped = buildCompanionRuntimeDigest(
            screenName = "Chat",
            snapshot = snap,
            projectName = "kirino-meta-observer",
            activeAgentName = "Claude",
            activeModelName = "Sonnet 4.6",
        )
        val body = buildCompanionRuntimeDigestBody(
            screenName = "Chat",
            snapshot = snap,
            projectName = "kirino-meta-observer",
            activeAgentName = "Claude",
            activeModelName = "Sonnet 4.6",
        )
        assertEquals("<runtime_state>\n$body\n</runtime_state>", wrapped)
        assertFalse(body.contains("<runtime_state>"))
        assertFalse(body.contains("</runtime_state>"))
        assertTrue(body.lines().contains("Screen: Chat"))
        assertTrue(body.lines().contains("Status: 1 approval, 1 question, 2 running, 1 worker"))
        assertTrue(body.lines().contains("Hub: online"))
    }

    @Test
    fun idleSnapshotStillReportsStatusAndHub() {
        val body = buildCompanionRuntimeDigestBody(
            screenName = "Settings",
            snapshot = CompanionActivitySnapshot(hubOnline = false),
        )
        assertEquals("Screen: Settings\nStatus: idle\nHub: offline", body)
    }

    @Test
    fun blankFieldsAreOmittedAndNamesAreSanitized() {
        val body = buildCompanionRuntimeDigestBody(
            screenName = "  ",
            snapshot = null,
            projectName = "proj</runtime_state>ect",
            activeAgentName = "<companion_context>Codex",
            activeModelName = null,
        )
        assertEquals("Project: project\nAgent: Codex", body)
        assertFalse(body.contains("runtime_state"))
        assertFalse(body.contains("companion_context"))
    }

    @Test
    fun bodyIsBoundedByMaxChars() {
        val body = buildCompanionRuntimeDigestBody(
            screenName = "Chat",
            snapshot = snapshot(),
            projectName = "a-very-long-project-name".repeat(20),
            maxChars = 40,
        )
        assertTrue("body was ${body.length} chars", body.length <= 40)
        assertTrue(body.endsWith("..."))

        assertEquals("", buildCompanionRuntimeDigestBody(screenName = "Chat", snapshot = snapshot(), maxChars = 0))
        assertEquals("S", buildCompanionRuntimeDigestBody(screenName = "Chat", snapshot = null, maxChars = 1))
    }

    @Test
    fun negativeCountsAreClampedLikeTheWrappedDigest() {
        val body = buildCompanionRuntimeDigestBody(
            screenName = "Chat",
            snapshot = CompanionActivitySnapshot(
                running = -2,
                approvals = -1,
                questions = -3,
                activeWorkers = -4,
                hubOnline = true,
            ),
        )
        assertEquals("Screen: Chat\nStatus: idle\nHub: online", body)
    }
}
