package ai.antigem.ui.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewImageUriTest {
    private val prefix = "data:image/jpeg;base64,"
    private val eval = "mcp__browser_mcp__browser_eval_js"

    @Test fun rejectsEvalFragmentsEvenAtQuartetBoundary() {
        val uri = prefix + "/9j/" + "A".repeat(60000)
        assertFalse(isPreviewImageUri(uri.take(7000), eval))
        assertFalse(isPreviewImageUri(uri.take(prefix.length + 7000), "browser_eval_js"))
    }

    @Test fun acceptsEndMarkerWithPaddingWhitespaceAndTrailers() {
        for (suffix in listOf("/9j/2Q==", "/9j/2Q", "/9j/2WE=", "/9j/2WFi", "/9j/2WFiYw==")) {
            assertTrue(isPreviewImageUri(prefix + suffix, eval))
            assertTrue(isPreviewImageUri(prefix + "AAAA\n".repeat(400) + suffix, eval))
        }
    }

    @Test fun otherToolsAndFormatsKeepExistingBehavior() {
        assertTrue(isPreviewImageUri(prefix + "/9j/", "browser_computer"))
        assertTrue(isPreviewImageUri("data:image/png;base64,AAAA", eval))
        assertFalse(isPreviewImageUri("plain text", eval))
    }
}
