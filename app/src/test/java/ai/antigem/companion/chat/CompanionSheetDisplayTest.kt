package ai.antigem.companion.chat

import ai.antigem.companion.mascot.CompanionCardStyle
import org.junit.Assert.assertEquals
import org.junit.Test

/** Pure display tests for the companion sheet message formatting. */
class CompanionSheetDisplayTest {

    @Test
    fun stripsFullCompanionContextPrefix() {
        val message = "<companion_context>\nYou are Gemini Chan.\n</companion_context>\n\nhi"
        assertEquals("hi", stripCompanionContextPrefix(message))
    }

    @Test
    fun leavesNormalMessagesUntouched() {
        val message = "  hello\n\nworld  "
        assertEquals(message, stripCompanionContextPrefix(message))
    }

    @Test
    fun closingTagIsCaseInsensitive() {
        val message = "<companion_context>\npersona notes\n</COMPANION_CONTEXT>\n\nhello"
        assertEquals("hello", stripCompanionContextPrefix(message))
    }

    @Test
    fun literalClosingTagInNormalMessageIsPreserved() {
        val message = "why does </companion_context> show up in my logs?"
        assertEquals(message, stripCompanionContextPrefix(message))
    }

    @Test
    fun stripsInjectedPreambleWithoutOpeningTag() {
        val message = "You are Gemini Chan.\n</companion_context>\n\nhi"
        assertEquals("hi", stripCompanionContextPrefix(message))
    }

    @Test
    fun cardStyleRoundTripsAndFallsBack() {
        CompanionCardStyle.entries.forEach { assertEquals(it, CompanionCardStyle.fromId(it.id)) }
        assertEquals(CompanionCardStyle.GLASS, CompanionCardStyle.fromId(null))
        assertEquals(CompanionCardStyle.GLASS, CompanionCardStyle.fromId("bogus"))
    }

    @Test
    fun preservesMultilineUserText() {
        val message = "<companion_context>\npersona\n</companion_context>\n\nfirst line\nsecond line\n\nlast line"
        assertEquals("first line\nsecond line\n\nlast line", stripCompanionContextPrefix(message))
    }

    @Test
    fun stripsLeadingRuntimeStateBlock() {
        val message = "<runtime_state>\nScreen: Chat\nHub: online\n</runtime_state>\n\nhi"
        assertEquals("hi", stripCompanionContextPrefix(message))
    }

    @Test
    fun stripsCompanionContextFollowedByRuntimeStateBlock() {
        val message = "<companion_context>\npersona\n</companion_context>\n\n<runtime_state>\nScreen: IDE\n</runtime_state>\n\nhi"
        assertEquals("hi", stripCompanionContextPrefix(message))
    }

    @Test
    fun literalRuntimeStateClosingTagMidMessageIsPreserved() {
        val plain = "why does </runtime_state> show up in my logs?"
        assertEquals(plain, stripCompanionContextPrefix(plain))

        val afterContext = "<companion_context>\npersona\n</companion_context>\n\nwhy does </runtime_state> show up?"
        assertEquals("why does </runtime_state> show up?", stripCompanionContextPrefix(afterContext))
    }
}
