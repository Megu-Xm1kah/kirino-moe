package ai.antigem.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class InlineMarkdownGateTest {
    @Test fun matchesLegacyGateAtEveryStreamingBoundary() {
        for (suffix in listOf("*", "_", "`", "[", "<br>", "$", "\\", "~", "://", ":/", "🙂", "你好")) {
            val paragraph = "A plain sentence: test " + suffix
            for (end in 0..paragraph.length) {
                val prefix = paragraph.take(end)
                val legacy = listOf("*", "_", "`", "[", "<", "$", "\\", "~", "://").any { prefix.contains(it) }
                assertEquals(prefix, legacy, hasInlineMarkdown(prefix))
            }
        }
    }
}
