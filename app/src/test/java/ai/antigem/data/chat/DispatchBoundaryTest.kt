package ai.antigem.data.chat

import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.MessageRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DispatchBoundaryTest {
    private fun user(id: String, text: String = "repeat") =
        ChatMessage(id = id, conversationId = "worker", role = MessageRole.USER, content = text)

    private fun assistant(id: String, text: String) = ChatMessage(
        id = id, conversationId = "worker", role = MessageRole.ASSISTANT, content = text, modelId = "model-$id"
    )

    @Test fun confirmedEmptyListedSessionAcceptsFirstReplyOnlyAfterVerifiedRead() {
        fun boundary(before: List<ChatMessage>?) =
            DispatchBoundary.fromTranscript("first", before, draft = false) { it.conversationId == "worker" }
        val turn = listOf(user("u1", "first"), assistant("a1", "reply"))
        assertEquals(turn, boundary(emptyList()).execution(turn))
        assertTrue(boundary(null).execution(turn).isEmpty())
        assertTrue(boundary(listOf(user("other").copy(conversationId = "elsewhere"))).execution(turn).isEmpty())
    }

    private val first = listOf(user("u1"), assistant("a1", "older answer"))

    @Test fun textlessSecondExecutionNeverInheritsFirstReplyOrMetadata() {
        val watch = DispatchBoundary.capture("repeat", first)
        assertTrue(watch.execution(first).isEmpty())
        val second = first + user("u2")
        assertEquals(listOf("u2"), watch.execution(second).map { it.id })
        val waiting = second + assistant("a2", "")
        val execution = watch.execution(waiting)
        assertEquals(listOf("u2", "a2"), execution.map { it.id })
        assertTrue(execution.none { it.modelId == "model-a1" || it.content == "older answer" })
        assertTrue(execution.none { it.role == MessageRole.ASSISTANT && it.content.isNotBlank() })
    }

    @Test fun retriesStayOnOneTurnAcrossRemapAndRepeatedPrompts() {
        val watch = DispatchBoundary.capture("repeat", first)
        val second = listOf(user("u2"), assistant("a2", "second"))
        val third = listOf(user("u3"), assistant("a3", "third"))
        assertEquals(second, watch.execution(first + second + third))
        val remapped = (second + third).map { it.copy(conversationId = "canonical") }
        assertEquals(listOf("u2", "a2"), watch.execution(remapped).map { it.id })
        assertTrue(watch.execution(third).isEmpty())
    }

    @Test fun missingAmbiguousOrInterveningBoundariesFailClosed() {
        val watch = DispatchBoundary.capture("repeat", first)
        assertTrue(DispatchBoundary.capture("repeat", emptyList()).execution(first).isEmpty())
        assertTrue(watch.execution(listOf(user("u2"), assistant("a2", "unanchored"))).isEmpty())
        assertTrue(watch.execution(first + first + user("u2")).isEmpty())
        assertTrue(watch.execution(first + user("other", "unrelated") + user("u2")).isEmpty())
    }

    @Test fun newChatRecognizesHiddenIdentityAndStopsAtNextUser() {
        val watch = DispatchBoundary.capture("first", emptyList(), newChat = true)
        val history = listOf(user("u1", "first\n\n<antigem-expansion command=\"\">\nid\n</antigem-expansion>"),
            assistant("a1", "first answer"), user("u2"), assistant("a2", "second answer"))
        assertEquals(history.take(2), watch.execution(history))
    }

    @Test fun foreignLiveMessagesFallBackToDispatchHistoryInsteadOfFailingClosed() {
        val foreign = listOf(user("other").copy(conversationId = "elsewhere"))
        var fallbackCalls = 0
        val transcript = dispatchTranscript(foreign, { it.conversationId == "worker" }) {
            fallbackCalls++
            first
        }
        assertEquals(1, fallbackCalls)
        assertEquals(first, transcript)
        val boundary = DispatchBoundary.fromTranscript("repeat", transcript, draft = false) { it.conversationId == "worker" }
        val second = listOf(user("u2"), assistant("a2", "second"))
        assertEquals(second, boundary.execution(first + second))

        val live = foreign + first
        val kept = dispatchTranscript(live, { it.conversationId == "worker" }) {
            fallbackCalls++
            emptyList()
        }
        assertEquals(1, fallbackCalls)
        assertEquals(live, kept)
    }
}
