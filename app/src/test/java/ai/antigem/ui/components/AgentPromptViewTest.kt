package ai.antigem.ui.components

import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.MessageRole
import ai.antigem.domain.model.QueuedMessage
import ai.antigem.domain.model.TokenUsage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentPromptViewTest {
    private val id = "f99e85dc-265b-40d7-ad6b-1c915365b747"

    private fun envelope(reply: String) =
        "[from codex chat $id] [callback] settled: Build\nchat: $id\nstatus: idle\n" +
            "latest reply: $reply\nDetails: chat_status with id $id; continue: chat_prompt with id $id."

    private val head = "a".repeat(120)
    private val tail = "z".repeat(516)
    private val original = head + "b".repeat(456) + tail
    private val preview = head + "\n[… 456 chars omitted; call chat_messages for the full reply …]\n" + tail

    private fun partial() = parseAgentPrompt(
        envelope("$preview\nerror_kind: quota")
            .replace("; continue:", "; chat_messages with id $id for the full reply; continue:"),
        strictCallback = true
    )!!

    @Test fun callbackUsesOnlyTheTurnEndingAtItsUniqueReply() {
        val view = parseAgentPrompt(envelope("first"), strictCallback = true)!!
        val prompt = ChatMessage(id = "origin", conversationId = id, role = MessageRole.USER, content = "go")
        val history = listOf(prompt, assistant("progress").copy(thoughtText = "reason"),
            assistant("first").copy(tokenUsage = TokenUsage(durationMs = 1234L)),
            prompt.copy(id = "later"), assistant("second"))
        val turn = requireNotNull(matchCallback(view, history.asSequence())?.turn)
        assertEquals("origin", turn.id)
        assertEquals(1, turn.thoughts)
        assertEquals(1234L, turn.durationMs)
        assertNull(matchCallback(view, (history + assistant("first")).asSequence()))
    }

    private fun assistant(text: String, usage: String? = null, model: String? = null) = ChatMessage(
        conversationId = id, role = MessageRole.ASSISTANT, content = text,
        tokenUsage = TokenUsage(model = usage), modelId = model
    )

    private fun withWorker(json: String, reply: String = "ok") =
        envelope(reply).replaceFirst("status: idle", "status: idle\nworker: $json")

    @Test fun callbackPreviewLocalizesFailureAndPreservesParsedKind() {
        val view = partial()
        assertEquals("quota", view.errorKind)
        assertEquals(ai.antigem.i18n.L.common.failed, view.callbackErrorLabel)
        assertTrue(view.callbackErrorLabel!! in agentPromptDisplay(view).split("\n\n"))
        assertNull(view.copy(errorKind = null).callbackErrorLabel)
    }

    @Test fun dispatchSnapshotAndReplyIdSurviveRepeatedReplies() {
        val json = """{"model":"served","reply_id":"turn1","dispatch":{"version":1,"event":"dispatch1","action":"chat_prompt","model":"configured","effort":"low","target":"cloud"}}"""
        val view = parseAgentPrompt(withWorker(json), true)!!
        assertEquals("served", view.workerModel)
        assertEquals("configured", view.dispatch?.config?.model)
        assertEquals("low", view.dispatch?.config?.effort)
        assertEquals("cloud", view.dispatch?.config?.target)
        val first = assistant("ok", model = "served").copy(id = "turn1")
        val second = assistant("ok", model = "later").copy(id = "turn2")
        assertEquals("served", matchCallback(view, sequenceOf(first, second))?.model)
        assertNull(matchCallback(view, sequenceOf(second)))
        assertNull(parseAgentPrompt(withWorker("""{"configured_effort":"later"}"""), true)!!.dispatch)
    }

    @Test fun workerHeaderCoexistsWithWaitingTimeoutAndError() {
        val json = """{"model":"worker-v2","configured_effort":"high"}"""
        val prompt = withWorker(json, "answer\nerror_kind: auth")
            .replace("settled:", "still busy after 5m:")
            .replace("latest reply:", "waiting: approval\nlatest reply:")
        val view = parseAgentPrompt(prompt, true)!!
        assertEquals("worker-v2", view.workerModel)
        assertEquals("high", view.configuredEffort)
        assertEquals("approval", view.waiting)
        assertEquals("answer", view.latestReply)
        assertEquals("auth", view.errorKind)
        assertTrue(view.timedOut)
        assertNull(parseAgentPrompt(prompt.replace("chat: $id", "chat: different"), true))
    }

    @Test fun malformedOptionalWorkerDoesNotHideReply() {
        for (json in listOf("{broken", "[]", """{"model":false,"configured_effort":3}""")) {
            val view = parseAgentPrompt(withWorker(json), true)!!
            assertNull(view.workerModel)
            assertNull(view.configuredEffort)
            assertEquals("ok", view.latestReply)
        }
    }

    @Test fun legacyAndModernRepliesKeepWorkerMarkersAsText() {
        val reply = "first\nworker: {\"model\":\"quoted\"}\nwaiting: text\nlast"
        val legacy = parseAgentPrompt(envelope(reply), true)!!
        assertNull(legacy.workerModel)
        assertNull(legacy.configuredEffort)
        assertEquals(reply, legacy.latestReply)
        val modern = parseAgentPrompt(withWorker("""{"model":"snapshot"}""", reply), true)!!
        assertEquals("snapshot", modern.workerModel)
        assertEquals(reply, modern.latestReply)
    }

    @Test fun olderCallbackFindsItsCleanedReplyAfterANewerTurn() {
        val view = partial()
        assertEquals("quota", view.errorKind)
        assertEquals(preview, view.latestReply)
        assertEquals(CallbackMatch(original, "used"), matchCallback(view, sequenceOf(
            assistant("<thinking>private</thinking>$original", "used", "other"),
            assistant("newer reply", "newer")
        )))
    }

    @Test fun missingAndMismatchedHistoryStayPartial() {
        val view = partial()
        assertNull(matchCallback(view, emptySequence()))
        assertNull(matchCallback(view, sequenceOf(
            assistant("x" + original.drop(1)), assistant(original.dropLast(1) + "x"),
            assistant(head + "b".repeat(457) + tail)
        )))
    }

    @Test fun ambiguousOmittedMiddleCannotBeRecovered() {
        assertNull(matchCallback(partial(), sequenceOf(assistant(original), assistant(head + "c".repeat(456) + tail))))
    }

    @Test fun completeReplyUsesOnlyExactTurnMetadataAndKeepsSnapshotWithoutHistory() {
        val view = parseAgentPrompt(withWorker("""{"model":"snapshot"}"""), true)!!
        val match = matchCallback(view, sequenceOf(assistant("ok", " ", "turn"), assistant("ok!", "wrong")))
        assertEquals(CallbackMatch("ok", "turn"), match)
        assertNull(matchCallback(view, emptySequence()))
        assertEquals("snapshot", view.workerModel)
        assertEquals("ok", view.latestReply)
    }

    @Test fun onlyVerifiedCallbacksWithoutAttachmentsCanCollapse() {
        val msg = QueuedMessage("local", envelope("Finished"))
        assertEquals(id, queuedCallback(msg)?.callbackChatId)
        assertNull(queuedCallback(msg.copy(attachmentCount = 1)))
        assertNull(queuedCallback(msg.copy(text = "Draft\n" + msg.text)))
        assertNull(queuedCallback(msg.copy(text = "[from codex chat $id] Please check")))
        assertNull(queuedCallback(msg.copy(text = msg.text.replace("chat: $id", "chat: deadbeef"))))
        assertNull(queuedCallback(msg.copy(text = msg.text.substringBefore("Details:"))))
    }

    @Test fun previewPrefersCompletionWithoutChangingDeliveredReply() {
        val reply = "[PLAN] Inspect\n[… 100 chars omitted; call chat_messages for the full reply …]\n" +
            "[DONE] Fixed the picker\n[VERIFY] Passed\n> [DONE] quoted\n~~~\nFailed example\n~~~"
        val view = queuedCallback(QueuedMessage("local", envelope(reply)))!!
        assertEquals("[DONE] Fixed the picker", callbackReplyPreview(view.latestReply))
        assertEquals(reply, view.latestReply)
        assertEquals(id, view.callbackChatId)
    }

    @Test fun previewFallsBackToLastUsefulLine() {
        assertEquals("All green", callbackReplyPreview("I will check.\n\nAll green\n"))
        assertEquals("", callbackReplyPreview(""))
    }

    @Test fun timelineRequiresConsistentCallbackEnvelope() {
        val prompt = "[from codex chat $id] [callback] still busy after 5m: Build\n" +
            "chat: $id\nstatus: running (busy)\nlatest reply: start\n\n\nend\n" +
            "Details: chat_status with id $id; chat_messages with id $id for the full reply; " +
            "continue: chat_prompt with id $id."
        val view = parseAgentPrompt(prompt, strictCallback = true)!!
        assertEquals(id, view.callbackChatId)
        assertTrue(view.replyTruncated)
        assertNull(parseAgentPrompt(prompt.replace("status: running (busy)", "status: "), true))
        assertNull(parseAgentPrompt(prompt.replace("latest reply:", "status: idle\nlatest reply:"), true))
        val full = prompt.replace("; chat_messages with id $id for the full reply", "")
        assertEquals(false, parseAgentPrompt(full, true)!!.replyTruncated)
        val legacyTruncated = "[from agy chat $id] [callback] settled: Review\n" +
            "chat: $id\nstatus: completed\nlatest reply: $preview\n" +
            "Details: chat_status with id $id; continue: chat_prompt with id $id."
        val legacyView = parseAgentPrompt(legacyTruncated, strictCallback = true)!!
        assertTrue(legacyView.replyTruncated)
        assertEquals(original, matchCallback(legacyView, sequenceOf(assistant(original)))?.reply)
        assertTrue(view.timedOut)
        assertEquals("start\n\n\nend", view.latestReply)
        assertNull(parseAgentPrompt(prompt.replace("chat: $id", "chat: other123"), true))
        assertNull(parseAgentPrompt(prompt.replace("chat_prompt with id $id", "chat_prompt with id other123"), true))
        assertNull(parseAgentPrompt(prompt.substringBefore("Details:"), true))
        assertNull(parseAgentPrompt("[from codex chat $id] Check this", true)!!.callbackChatId)
    }

    @Test fun ordinaryBracketsStayText() {
        assertNull(parseAgentPrompt("[from Alice chat example] Hello"))
        assertNull(parseAgentPrompt("[from agy chat short] Hello"))
        assertNull(parseAgentPrompt("[from local chat $id] Hello"))
        assertNull(parseAgentPrompt("hello [from codex chat $id]"))
        assertNull(parseAgentPrompt("[from codex chat has space] Hello"))
    }

    @Test fun knownHarnessAndChatIdParse() {
        val uuid = parseAgentPrompt("[from codex chat $id]\nPlease check the build.")
        assertEquals(AgentKind.CODEX, uuid?.agent)
        assertEquals("Please check the build.", uuid?.body)
        assertEquals(AgentKind.AGY, parseAgentPrompt("[from AGY chat ses_abc123]\nHi")?.agent)
        assertEquals(AgentKind.CLAUDE, parseAgentPrompt("[from claude chat $id] Hi")?.agent)
        assertEquals(AgentKind.DSH, parseAgentPrompt("[from dsh chat dsh_12345678] Hello")?.agent)
    }

    @Test fun callbackFields() {
        val view = parseAgentPrompt(
            "[from opencode chat $id] [callback] settled: Fix the picker\n" +
                "chat: $id\nstatus: idle\nlatest reply: Done.\n" +
                "Details: chat_status with id $id; continue: chat_prompt with id $id."
        )!!
        assertTrue(view.isCallback)
        assertEquals(AgentKind.OPENCODE, view.agent)
        assertEquals("Fix the picker", view.title)
        assertEquals("idle", view.status)
        assertEquals("Done.", view.latestReply)
    }

    @Test fun replyKeepsItsOwnWaitingAndLatestReplyLines() {
        val view = parseAgentPrompt(
            "[from codex chat $id] [callback] settled: T\nchat: $id\nstatus: running\n" +
                "latest reply: first\nwaiting: part of the reply\nlatest reply: still the reply\n" +
                "Details: chat_status with id $id; continue: chat_prompt with id $id."
        )!!
        assertEquals("first\nwaiting: part of the reply\nlatest reply: still the reply", view.latestReply)
        assertEquals("", view.waiting)
    }

    @Test fun waitingBeforeTheReplyIsAHeader() {
        val view = parseAgentPrompt(
            "[from codex chat $id] [callback] settled: T\nchat: $id\nstatus: waiting\nwaiting: approval \"bash\"\n" +
                "latest reply: ok\nDetails: chat_status with id $id; continue: chat_prompt with id $id."
        )!!
        assertEquals("approval \"bash\"", view.waiting)
        assertEquals("ok", view.latestReply)
    }

    @Test fun onlyTheTrailingDetailsLineIsPeeled() {
        val view = parseAgentPrompt(
            "[from codex chat $id] [callback] settled: T\nchat: $id\nstatus: idle\n" +
                "latest reply: keep Details: in the middle\nand this\n" +
                "Details: chat_status with id $id; continue: chat_prompt with id $id."
        )!!
        assertEquals("keep Details: in the middle\nand this", view.latestReply)
    }

    @Test fun uuidTitleIsHidden() {
        val view = parseAgentPrompt(
            "[from codex chat $id] [callback] settled: $id\nchat: $id\nstatus: idle\n" +
                "Details: chat_status with id $id; continue: chat_prompt with id $id."
        )!!
        assertEquals("", view.title)
    }

    @Test fun stillBusyKeepsTitleAndMarksTimeout() {
        val view = parseAgentPrompt(
            "[from codex chat $id] [callback] still busy after 5 min: Big task\nchat: $id\nstatus: running (busy)\n" +
                "Details: chat_status with id $id; continue: chat_prompt with id $id."
        )!!
        assertTrue(view.timedOut)
        assertEquals("Big task", view.title)
        assertEquals("running (busy)", view.status)
    }
}
