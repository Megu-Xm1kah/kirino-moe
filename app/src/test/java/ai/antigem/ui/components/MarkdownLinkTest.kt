package ai.antigem.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

/** The inline Markdown link alternative must never let a bracket tag swallow a later link. */
class MarkdownLinkTest {

    /** Every link (group 1) the inline pattern finds, in order. */
    private fun links(text: String): List<String> {
        val matcher = INLINE_MARKDOWN_PATTERN.matcher(text)
        val out = mutableListOf<String>()
        var from = 0
        while (matcher.find(from)) {
            matcher.group(1)?.let { out += it }
            from = matcher.end()
        }
        return out
    }

    @Test
    fun aBracketTagBeforeALinkStaysText() {
        val text = "[DONE] Renamed **momo** and updated [AGENTS.core.md](file:///example/AGENTS.core.md)"
        assertEquals(listOf("[AGENTS.core.md](file:///example/AGENTS.core.md)"), links(text))
    }

    @Test
    fun severalLinksAndPlainTags() {
        assertEquals(
            listOf("[a](https://a.com)", "[b](https://b.com)"),
            links("[NOTE] see [a](https://a.com) and [b](https://b.com)")
        )
    }

    @Test
    fun normalLinksStillMatch() {
        assertEquals(listOf("[t](https://e.com)"), links("[t](https://e.com)"))
        assertEquals(listOf("[Foo.kt](src/Foo.kt#L42)"), links("[Foo.kt](src/Foo.kt#L42)"))
    }
}
