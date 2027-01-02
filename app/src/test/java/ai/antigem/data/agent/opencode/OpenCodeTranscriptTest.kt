package ai.antigem.data.agent.opencode

import ai.antigem.data.agent.o
import ai.antigem.data.agent.obj
import ai.antigem.data.agent.str
import ai.antigem.domain.model.MessageRole
import ai.antigem.domain.model.ToolType
import ai.antigem.ui.components.MarkdownBlock
import ai.antigem.ui.components.parseMarkdownBlocks
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Replays a real OpenCode 2.2 session (recorded from `opencode serve`): the prompt asks for a shell command, the
 * command needs approval (approved once), then the model answers. The same chat is also loaded from the stored
 * history; both must render the same way.
 *
 * The recording lives in app/src/test/resources/opencode/ and is not committed: the two replay tests are reported
 * as skipped (not silently passed) when it is missing. Put sanitized recordings there to enable them.
 */
class OpenCodeTranscriptTest {

    @Test
    fun singleApplyPatchKeepsMetadataPathThroughHistoryAndDiffRendering() {
        val transcript = OpenCodeTranscript("s")
        val history = obj("""{"id":"a","type":"assistant","model":{"id":"m","providerID":"p"},
            "time":{"created":1},"content":[{"type":"tool","id":"patch1","name":"apply_patch",
            "state":{"status":"completed","input":{"patchText":"*** Begin Patch\n*** Update File: src/A.kt\n@@\n-old\n+new\n*** End Patch"},
            "content":[],"metadata":{"files":[{"file":"src/A.kt","type":"update",
            "patch":"Index: src/A.kt\n===\n--- src/A.kt\n+++ src/A.kt\n@@ -1 +1 @@\n-old\n+new\n"}]}}}]}""")
        transcript.loadHistory(listOf(history), active = false)
        val call = transcript.toChatMessages("s").flatMap { it.toolCalls }.single { it.name == "apply_patch" }
        assertEquals("src/A.kt", call.filePath)
        val file = ai.antigem.ui.chat.toolRowMetadata(call).files.single()
        assertEquals("src/A.kt", file.path)
        assertEquals("@@ -1 +1 @@\n-old\n+new", file.patch(call.output))
    }

    @Test
    fun reasoningResumesOnlyInItsSessionAndSurvivesLaggingHistory() {
        val t = OpenCodeTranscript("s")
        t.apply("session.execution.started", obj("{}"))
        t.waitingNotice = "waiting"
        assertFalse(t.apply("session.reasoning.delta", obj("""{"sessionID":"other","assistantMessageID":"a","delta":"foreign"}""")))
        assertEquals("waiting", t.waitingNotice)
        t.apply("session.reasoning.delta", obj("""{"sessionID":"s","assistantMessageID":"a","delta":"partial"}"""))
        assertNull(t.waitingNotice)
        assertTrue(t.isWaitingOnModel)
        t.loadHistory(emptyList(), active = true)
        t.apply("session.reasoning.ended", obj("""{"assistantMessageID":"a","text":""}"""))
        val snapshot = obj("""{"id":"a","type":"assistant","time":{"created":1},"content":[{"type":"reasoning","text":"par"}]}""")
        t.mergeHistory(listOf(snapshot), active = true)
        assertEquals("partial", t.toChatMessages("s").single().thoughtText)
        t.apply("session.execution.succeeded", obj("""{"error":{"message":"gateway failed"}}"""))
        t.loadHistory(listOf(snapshot), active = false)
        val reply = t.toChatMessages("s").single()
        assertFalse(reply.isStreaming)
        assertEquals("partial", reply.thoughtText)
        assertTrue(reply.content.contains("gateway failed"))
    }

    @Test
    fun missingFinalReplySurvivesLatestRefreshUntilStoredOrReverted() {
        val prompt = obj("""{"id":"u","type":"user","text":"hello","time":{"created":1}}""")
        val reply = obj("""{"id":"a","type":"assistant","time":{"created":2},"content":[]}""")
        for (merge in listOf(true, false)) {
            val t = OpenCodeTranscript("s")
            t.loadHistory(listOf(prompt), active = false)
            t.apply("session.execution.started", obj("{}"))
            t.apply("session.reasoning.delta", obj("""{"assistantMessageID":"a","delta":"partial"}"""))
            t.apply("session.step.ended", obj("""{"assistantMessageID":"a","finish":"error","message":"upstream unavailable"}"""))
            t.apply("session.idle", obj("{}"))
            if (merge) t.mergeHistory(listOf(prompt), active = false)
            else t.loadHistory(listOf(prompt), active = false, preserveMissing = true)
            val finalReply = t.toChatMessages("s").last()
            assertEquals("partial", finalReply.thoughtText)
            assertTrue(finalReply.content.contains("upstream unavailable"))
            assertFalse(finalReply.isStreaming)
            if (merge) {
                t.mergeHistory(listOf(prompt, reply), active = false)
                t.mergeHistory(listOf(prompt), active = false)
            } else {
                t.mergeHistory(listOf(prompt), active = false, preserveMissing = false)
            }
            assertEquals("hello", t.toChatMessages("s").single().content)
        }
    }

    @Test
    fun explicitErrorFinishAndFailureWithoutPayloadAreVisible() {
        val t = OpenCodeTranscript("s")
        t.apply("session.step.ended", obj("""{"assistantMessageID":"a","finish":"error","message":"upstream unavailable"}"""))
        t.apply("session.idle", obj("{}"))
        assertTrue(t.toChatMessages("s").single().content.contains("upstream unavailable"))
        t.reset("s")
        t.apply("session.execution.failed", obj("{}"))
        assertTrue(t.toChatMessages("s").single().content.contains("<!-- error -->"))
    }

    @Test
    fun encryptedReasoningIsHiddenAndItsLeakedContinuationFoldsIntoTheThought() {
        val blob = "rt1.1.qSRn0dKrqWSXItt7w3yOO/dHbFA/6e5ypyC6C9ARgdtxThjTMNxF+O8JQvZO5K1bQUZGhGKHtl"
        val leak = "` as text, and the rest of the reasoning continues here"
        val history = listOf(
            obj(
                """{"id":"a","type":"assistant","model":{"id":"m","providerID":"p"},"time":{"created":1},"content":[""" +
                    """{"type":"reasoning","text":"$blob"},""" +
                    """{"type":"text","text":"$leak"},""" +
                    """{"type":"tool","id":"t1","name":"read","state":{"status":"completed","input":{"path":"/a"},"content":[]}}]}"""
            )
        )
        val t = OpenCodeTranscript("s")
        t.loadHistory(history, active = false)
        val reply = t.toChatMessages("s").single()
        assertFalse(reply.content.contains(blob))
        assertFalse(reply.content.contains("rt1."))
        assertEquals(leak, reply.thoughtText)
        val thought = parseMarkdownBlocks(reply.content, reply.toolCalls)
            .filterIsInstance<MarkdownBlock.AgentThought>()
            .single()
        assertEquals(leak, thought.thought)
    }

    @Test
    fun encryptedReasoningIsHiddenButAnOrdinaryAnswerOrCodePreambleStaysText() {
        val blob = "rt1.1.qSRn0dKrqWSXItt7w3yOO/dHbFA/6e5ypyC6C9ARgdtxThjTMNxF+O8JQvZO5K1bQUZGhGKHtl"
        val history = listOf(
            obj(
                """{"id":"a","type":"assistant","model":{"id":"m","providerID":"p"},"time":{"created":1},"content":[""" +
                    """{"type":"reasoning","text":"$blob"},""" +
                    """{"type":"text","text":"[ANSWER] plain answer"},""" +
                    """{"type":"tool","id":"t1","name":"read","state":{"status":"completed","input":{"path":"/a"},"content":[]}},""" +
                    """{"type":"reasoning","text":"$blob"},""" +
                    """{"type":"text","text":"`build.yml` runs on push"},""" +
                    """{"type":"tool","id":"t2","name":"read","state":{"status":"completed","input":{"path":"/b"},"content":[]}}]}"""
            )
        )
        val t = OpenCodeTranscript("s")
        t.loadHistory(history, active = false)
        val reply = t.toChatMessages("s").single()
        assertNull(reply.thoughtText)
        assertTrue(reply.content.contains("[ANSWER] plain answer"))
        assertTrue(reply.content.contains("`build.yml` runs on push"))
        assertFalse(reply.content.contains(blob))
    }

    @Test
    fun plaintextReasoningSplitInsideACodeSpanFoldsTheContinuation() {
        val history = listOf(
            obj(
                """{"id":"a","type":"assistant","model":{"id":"m","providerID":"p"},"time":{"created":1},"content":[""" +
                    """{"type":"reasoning","text":"the model emits closing think tag `"},""" +
                    """{"type":"text","text":"` or `<!-- /thought -->` at end"},""" +
                    """{"type":"tool","id":"t1","name":"read","state":{"status":"completed","input":{"path":"/a"},"content":[]}}]}"""
            )
        )
        val t = OpenCodeTranscript("s")
        t.loadHistory(history, active = false)
        val reply = t.toChatMessages("s").single()
        assertEquals("the model emits closing think tag `\n\n` or `<!-- /thought -->` at end", reply.thoughtText)
        val blocks = parseMarkdownBlocks(reply.content, reply.toolCalls)
        val thoughts = blocks.filterIsInstance<MarkdownBlock.AgentThought>()
        assertEquals(2, thoughts.size)
        assertTrue(thoughts[1].thought.contains("or `<!-- /thought -->` at end"))
        assertTrue(blocks.none { it is MarkdownBlock.Paragraph && it.text.contains("at end") })
    }

    @Test
    fun finalAnswerAfterLeakedEncryptedReasoningIsSplitAtTheSectionTag() {
        val blob = "rt1.1.qSRn0dKrqWSXItt7w3yOO/dHbFA/6e5ypyC6C9ARgdtxThjTMNxF+O8JQvZO5K1bQUZGhGKHtl"
        val leak = "` (DeepSeek's format) Let me write final."
        val answer = "[ANSWER] Yes, the earlier screenshot was DeepSeek."
        val history = listOf(
            obj(
                """{"id":"a","type":"assistant","model":{"id":"m","providerID":"p"},"time":{"created":1},"content":[""" +
                    """{"type":"reasoning","text":"$blob"},""" +
                    """{"type":"text","text":"$leak$answer"}]}"""
            )
        )
        val t = OpenCodeTranscript("s")
        t.loadHistory(history, active = false)
        val reply = t.toChatMessages("s").single()
        assertEquals(leak, reply.thoughtText)
        val blocks = parseMarkdownBlocks(reply.content, reply.toolCalls)
        val thought = blocks.filterIsInstance<MarkdownBlock.AgentThought>().single()
        assertEquals(leak, thought.thought)
        assertTrue(blocks.any { it is MarkdownBlock.Paragraph && it.text.contains("[ANSWER] Yes, the earlier screenshot was DeepSeek.") })
    }

    private fun resource(name: String): JsonArray? =
        javaClass.classLoader?.getResource("opencode/$name")?.readText()?.let { OpenCodeJson.parseToJsonElement(it).jsonArray }

    private val recorded: Pair<JsonArray, JsonArray>? = resource("opencode_events.json")?.let { e -> resource("opencode_history.json")?.let { e to it } }
    private val events by lazy { recorded!!.first.map { it.jsonObject } }
    private val history by lazy { recorded!!.second.map { it.jsonObject } }
    private val sessionId by lazy { events.first { it.obj().o("data").str("sessionID") != null }.o("data").str("sessionID")!! }
    private val promptId by lazy { events.first { it.str("type") == "session.inbox.enqueued" }.o("data").str("inboxID")!! }

    private fun needsRecording() = org.junit.Assume.assumeTrue(
        "recorded OpenCode session (src/test/resources/opencode/opencode_events.json and opencode_history.json) not present",
        recorded != null,
    )

    // a small stored chat: one prompt and its answer
    private val miniHistory = listOf(
        """{"id":"msg_a1","type":"user","text":"first prompt","time":{"created":1000}}""",
        """{"id":"msg_a2","type":"assistant","model":{"id":"m","providerID":"p"},"content":[{"type":"text","text":"answer one"}],"tokens":{"input":5,"output":2},"time":{"created":1001,"completed":1002}}"""
    ).map { OpenCodeJson.parseToJsonElement(it).jsonObject }

    private fun JsonObject.type() = this["type"]!!.jsonPrimitive.content

    @Test
    fun liveEventsBuildTheTurn() {
        needsRecording()
        val t = OpenCodeTranscript(sessionId)
        t.addLocalPrompt(promptId, "Run `echo hello-from-shell` in the shell, then tell me exactly what it printed.", emptyList())
        var sawApproval = false
        for (e in events) {
            val data = e.o("data") ?: JsonObject(emptyMap())
            t.apply(e.type(), data)
            if (e.type() == "permission.asked") {
                sawApproval = true
                assertEquals(1, t.pendingPermissions.size)
                val perm = t.pendingPermissions.values.first()
                assertEquals("shell", perm.action)
                assertTrue(perm.resources.first().contains("echo hello-from-shell"))
                val tool = t.toChatMessages(sessionId).last().toolCalls.single()
                assertEquals("PENDING_APPROVAL", tool.status)
                assertTrue(t.isTurnActive)
            }
            if (e.type() == "permission.replied") assertTrue(t.pendingPermissions.isEmpty())
        }
        assertTrue("the recording has an approval", sawApproval)
        assertFalse(t.isTurnActive)
        // OpenCode names the chat by itself during the turn
        assertFalse(t.lastTitle.isNullOrBlank())

        val msgs = t.toChatMessages(sessionId)
        assertEquals(listOf(MessageRole.USER, MessageRole.ASSISTANT), msgs.map { it.role })
        assertEquals(promptId, msgs[0].id)
        val reply = msgs[1]
        assertFalse(reply.isStreaming)
        val tool = reply.toolCalls.single()
        assertEquals(ToolType.BASH, tool.toolType)
        assertEquals("SUCCESS", tool.status)
        assertTrue(tool.command.contains("echo hello-from-shell"))
        assertTrue("tool output: ${tool.output}", tool.output.contains("hello-from-shell"))
        // the tool card sits inline where the call happened, and the final text follows
        assertTrue(reply.content.contains("<!-- tool_call:${tool.id} -->"))
        assertTrue(reply.content.substringAfter("<!-- tool_call:${tool.id} -->").contains("hello-from-shell"))
        assertNotNull(reply.tokenUsage)
        assertTrue(reply.tokenUsage!!.promptTokens > 0)
        assertEquals("opencode/deepseek-v4.1-flash-free", reply.modelId)
    }

    @Test
    fun historyMatchesLiveRendering() {
        needsRecording()
        val live = OpenCodeTranscript(sessionId)
        live.addLocalPrompt(promptId, "Run `echo hello-from-shell` in the shell, then tell me exactly what it printed.", emptyList())
        for (e in events) live.apply(e.type(), e.o("data") ?: JsonObject(emptyMap()))

        val stored = OpenCodeTranscript(sessionId)
        stored.loadHistory(history, active = false)
        val a = live.toChatMessages(sessionId)
        val b = stored.toChatMessages(sessionId)
        assertEquals(a.map { it.role }, b.map { it.role })
        assertEquals(a.map { it.id }, b.map { it.id })
        assertEquals(a[1].toolCalls.map { it.id to it.status }, b[1].toolCalls.map { it.id to it.status })
        // the stored text is the reference; the live one is built from the same deltas
        assertEquals(a[1].content, b[1].content)
        assertEquals(a[1].tokenUsage?.promptTokens, b[1].tokenUsage?.promptTokens)
    }

    @Test
    fun streamingTurnIsMarkedAndToolIdsAreSafe() {
        val t = OpenCodeTranscript("ses_x")
        t.apply("session.execution.started", obj("""{"sessionID":"ses_x"}"""))
        t.apply("session.step.started", obj("""{"sessionID":"ses_x","assistantMessageID":"msg_a","model":{"id":"m","providerID":"p"}}"""))
        t.apply("session.reasoning.delta", obj("""{"sessionID":"ses_x","assistantMessageID":"msg_a","ordinal":0,"delta":"thinking"}"""))
        t.apply("session.tool.input.started", obj("""{"sessionID":"ses_x","assistantMessageID":"msg_a","id":"functions.read:0","name":"read"}"""))
        t.apply("session.tool.called", obj("""{"sessionID":"ses_x","assistantMessageID":"msg_a","id":"functions.read:0","input":{"path":"/a/b/c.txt"}}"""))
        val m = t.toChatMessages("ses_x").single()
        assertTrue(m.isStreaming)
        assertNull(m.tokenUsage)
        val tool = m.toolCalls.single()
        assertEquals("functions_read_0", tool.id)
        assertEquals("c.txt", tool.command)
        assertEquals(ToolType.VIEW_FILE, tool.toolType)
        assertTrue(m.content.contains("<!-- thought:streaming -->"))
        assertTrue(Regex("<!--\\s*tool_call:([a-zA-Z0-9_-]+)\\s*-->").containsMatchIn(m.content))

        t.apply("session.execution.failed", obj("""{"sessionID":"ses_x","error":{"type":"provider.rate-limit","message":"slow down"}}"""))
        val done = t.toChatMessages("ses_x").single()
        assertFalse(done.isStreaming)
        assertEquals("TERMINATED", done.toolCalls.single().status)
        assertTrue(done.content.contains("<!-- error -->"))
        assertTrue(done.content.contains("slow down"))
    }

    @Test
    fun formsBecomeQuestions() {
        val t = OpenCodeTranscript("ses_q")
        t.apply("session.step.started", obj("""{"sessionID":"ses_q","assistantMessageID":"msg_q"}"""))
        t.apply("form.created", obj("""{"form":{"id":"frm_1","sessionID":"ses_q","title":"Pick a stack","fields":[
            {"key":"lang","type":"multiselect","title":"Which language?","maxItems":1,"options":[{"value":"kt","label":"Kotlin"},{"value":"go","label":"Go"}]},
            {"key":"tests","type":"boolean","title":"Add tests?"}]}}"""))
        val call = t.toChatMessages("ses_q").single().toolCalls.single()
        assertEquals(ToolType.ASK_CHOICE, call.toolType)
        assertEquals("AWAITING_CHOICE", call.status)
        assertEquals(OpenCodeTranscript.formToolId("frm_1"), call.id)
        val q = call.questionnaire!!.questions
        assertEquals(listOf("Which language?", "Add tests?"), q.map { it.prompt })
        assertFalse(q[0].isMultiSelect)
        assertEquals(listOf("kt", "go"), q[0].options.map { it.id })
        assertEquals("lang", t.pendingForms["frm_1"]!!.keyByPrompt["Which language?"])
        t.apply("form.replied", obj("""{"formID":"frm_1"}"""))
        assertTrue(t.toChatMessages("ses_q").single().toolCalls.isEmpty())
    }

    /** The question tool's form as OpenCode 2.x sends it: one field per question, single choice = a string field with options. */
    private fun questionForm(toolId: String) = obj("""{"form":{"id":"frm_q","sessionID":"ses_t","title":"Questions",
        "metadata":{"kind":"question","tool":{"messageID":"msg_2","id":"$toolId"}},"fields":[
        {"key":"q0","type":"string","title":"Layout","description":"Which layout should the page use?","custom":true,
         "options":[{"value":"Grid","label":"Grid","description":"cards"},{"value":"List","label":"List"}]},
        {"key":"q1","type":"multiselect","title":"Layout","description":"Which extras?","custom":true,
         "options":[{"value":"Search","label":"Search"},{"value":"Filters","label":"Filters"}]}]}}""")

    @Test
    fun questionToolFormShowsOptionsInPlaceOfItsToolCall() {
        val t = OpenCodeTranscript("ses_t")
        t.apply("session.step.started", obj("""{"sessionID":"ses_t","assistantMessageID":"msg_1"}"""))
        t.apply("session.execution.succeeded", obj("""{"sessionID":"ses_t"}"""))
        t.addLocalPrompt("msg_p2", "second prompt", emptyList())
        t.apply("session.step.started", obj("""{"sessionID":"ses_t","assistantMessageID":"msg_2"}"""))
        t.apply("session.tool.called", obj("""{"sessionID":"ses_t","assistantMessageID":"msg_2","id":"call_q","name":"question",
            "input":{"questions":[{"question":"Which layout should the page use?","header":"Layout","options":[{"label":"Grid"},{"label":"List"}]},
            {"question":"Which extras?","header":"Layout","multiple":true,"options":[{"label":"Search"},{"label":"Filters"}]}]}}"""))
        t.apply("form.created", questionForm("call_q"))

        val replies = t.toChatMessages("ses_t").filter { it.role == ai.antigem.domain.model.MessageRole.ASSISTANT }
        // only the reply that asked shows the question, once
        assertTrue(replies.dropLast(1).all { it.toolCalls.isEmpty() })
        val call = replies.last().toolCalls.single()
        assertEquals(OpenCodeTranscript.formToolId("frm_q"), call.id)
        assertEquals("AWAITING_CHOICE", call.status)
        val q = call.questionnaire!!.questions
        // the question is the prompt, the header its description
        assertEquals(listOf("Which layout should the page use?", "Which extras?"), q.map { it.prompt })
        assertEquals("Layout", q[0].description)
        // single choice keeps its options
        assertFalse(q[0].isMultiSelect)
        assertEquals(listOf("Grid", "List"), q[0].options.map { it.label })
        assertTrue(q[1].isMultiSelect)
        // same header twice: keys still follow the question order
        assertEquals(listOf("q0", "q1"), t.pendingForms["frm_q"]!!.questionKeys)

        // answered: the tool call shows the questions with their answers
        t.apply("form.replied", obj("""{"id":"frm_q","sessionID":"ses_t"}"""))
        t.apply("session.tool.success", obj("""{"sessionID":"ses_t","assistantMessageID":"msg_2","id":"call_q","name":"question",
            "metadata":{"answers":[["Grid"],["Search","Filters"]]}}"""))
        val done = t.toChatMessages("ses_t").last().toolCalls.single()
        assertEquals("SUCCESS", done.status)
        // OpenCode's own answer text ("Q"="A", see 329e67bc): the card's parser reads this form first
        assertEquals("\"Which layout should the page use?\"=\"Grid\", \"Which extras?\"=\"Search, Filters\"", done.output)
        assertEquals(2, done.questionnaire!!.questions.size)
    }

    @Test
    fun permissionRulesPerMode() {
        val ask = OpenCodeChatBackend.rules(OpenCodePreferences.MODE_ASK, "build")!!
        assertTrue(ask.any { it.jsonObject.str("action") == "shell" && it.jsonObject.str("effect") == "ask" })
        assertTrue(ask.any { it.jsonObject.str("action") == "edit" })
        // the plan agent keeps its own "no edits" rule
        val askPlan = OpenCodeChatBackend.rules(OpenCodePreferences.MODE_ASK, "plan")!!
        assertFalse(askPlan.any { it.jsonObject.str("action") == "edit" && it.jsonObject.str("effect") != "deny" })
        val auto = OpenCodeChatBackend.rules(OpenCodePreferences.MODE_AUTO, "plan")!!
        assertEquals("deny", auto.last().jsonObject.str("effect"))
        val autoNoTools = OpenCodeChatBackend.rules(OpenCodePreferences.MODE_AUTO, "notools")!!
        assertEquals("*", autoNoTools.last().jsonObject.str("action"))
        assertEquals("deny", autoNoTools.last().jsonObject.str("effect"))
        assertNull(OpenCodeChatBackend.rules(OpenCodePreferences.MODE_DEFAULT, "build"))
    }

    @Test
    fun appIdsSortLikeOpenCodes() {
        val s1 = OpenCodeChatBackend.newId("ses", descending = true)
        Thread.sleep(3)
        val s2 = OpenCodeChatBackend.newId("ses", descending = true)
        assertTrue(Regex("^ses_[0-9a-f]{12}[0-9A-Za-z]{14}$").matches(s1))
        assertTrue("newer sessions sort first", s2 < s1)
        val m1 = OpenCodeChatBackend.newId("msg", descending = false)
        Thread.sleep(3)
        val m2 = OpenCodeChatBackend.newId("msg", descending = false)
        assertTrue("newer messages sort last", m1 < m2)
    }

    @Test
    fun promptSentWhileHistoryLoadsIsNotLost() {
        // the bug: turn 1 ended, its history reload was in flight, the user sent prompt 2 (already delivered), then the
        // stale snapshot replaced the chat: prompt 2 vanished and its reply was glued to the answer before it
        val sid = "ses_m"
        val t = OpenCodeTranscript(sid)
        t.loadHistory(miniHistory, active = false)
        val before = t.toChatMessages(sid).size
        t.addLocalPrompt("msg_zzzzzzzzzzzz_second", "second prompt", emptyList())
        t.apply("session.inbox.delivered", obj("""{"sessionID":"$sid","inboxID":"msg_zzzzzzzzzzzz_second"}"""))
        t.loadHistory(miniHistory, active = false) // the stale snapshot (it has no prompt 2)
        t.apply("session.step.started", obj("""{"sessionID":"$sid","assistantMessageID":"msg_zzzzzzzzzzzz_reply2"}"""))
        t.apply("session.text.ended", obj("""{"sessionID":"$sid","assistantMessageID":"msg_zzzzzzzzzzzz_reply2","ordinal":0,"text":"answer two"}"""))
        val msgs = t.toChatMessages(sid)
        assertEquals(before + 2, msgs.size)
        assertEquals(MessageRole.USER, msgs[msgs.size - 2].role)
        assertEquals("second prompt", msgs[msgs.size - 2].content)
        assertEquals("answer two", msgs.last().content)
        // once the stored history has it, the local copy gives way to the stored one
        val stored = miniHistory + obj("""{"id":"msg_zzzzzzzzzzzz_second","type":"user","text":"second prompt","time":{"created":9999999999999}}""")
        t.loadHistory(stored, active = false)
        assertEquals(1, t.toChatMessages(sid).count { it.content == "second prompt" })
    }

    @Test
    fun previousReplyKeepsItsCardWhileTheNextPromptWaits() {
        // the bug: right after a new prompt (no reply step yet) the previous reply was marked streaming, so its usage
        // card and copy / retry actions disappeared until the new reply started
        val t = OpenCodeTranscript("ses_m")
        t.loadHistory(miniHistory, active = false)
        assertNotNull(t.toChatMessages("ses_m")[1].tokenUsage)
        t.addLocalPrompt("msg_zzzzzzzzzzzz_second", "hello again", emptyList())
        t.apply("session.execution.started", obj("""{"sessionID":"ses_m"}"""))
        val waiting = t.toChatMessages("ses_m")
        assertFalse(waiting[1].isStreaming)
        assertNotNull(waiting[1].tokenUsage)
        assertEquals(MessageRole.USER, waiting.last().role)
        // the new reply streams; the old one stays finished
        t.apply("session.step.started", obj("""{"sessionID":"ses_m","assistantMessageID":"msg_zzzzzzzzzzzz_reply2"}"""))
        t.apply("session.text.delta", obj("""{"sessionID":"ses_m","assistantMessageID":"msg_zzzzzzzzzzzz_reply2","ordinal":0,"delta":"hi"}"""))
        val streaming = t.toChatMessages("ses_m")
        assertFalse(streaming[1].isStreaming)
        assertNotNull(streaming[1].tokenUsage)
        assertTrue(streaming.last().isStreaming)
    }

    @Test
    fun retriesAreCountedAndAppErrorsSurviveReload() {
        val t = OpenCodeTranscript("ses_r")
        t.addLocalPrompt("msg_p", "hi", emptyList())
        t.apply("session.execution.started", obj("""{"sessionID":"ses_r"}"""))
        for (attempt in 2..5) t.apply("session.retry.scheduled", obj("""{"sessionID":"ses_r","attempt":$attempt,"error":{"type":"provider.rate-limit","message":"overloaded"}}"""))
        assertEquals(4, t.retries)
        assertTrue(t.retries > OpenCodeTranscript.MAX_RETRIES)
        assertTrue(t.retryNotice!!.contains("retry 4 of 3"))
        assertTrue(t.isWaitingOnModel)
        t.addError("Gave up after 3 retries", "The provider kept failing: overloaded")
        t.apply("session.execution.interrupted", obj("""{"sessionID":"ses_r","reason":"user"}"""))
        t.loadHistory(listOf(obj("""{"id":"msg_p","type":"user","text":"hi","time":{"created":1}}""")), active = false)
        val last = t.toChatMessages("ses_r").last()
        assertTrue(last.content.contains("Gave up after 3 retries"))
        // a new turn starts counting again
        t.apply("session.execution.started", obj("""{"sessionID":"ses_r"}"""))
        assertEquals(0, t.retries)
    }

    @Test
    fun runningCommandIsNotWaitingOnTheModel() {
        val t = OpenCodeTranscript("ses_w")
        t.apply("session.execution.started", obj("""{"sessionID":"ses_w"}"""))
        assertTrue(t.isWaitingOnModel)
        t.apply("session.tool.called", obj("""{"sessionID":"ses_w","assistantMessageID":"msg_a","id":"t1","name":"shell","input":{"command":"sleep 300"}}"""))
        assertFalse(t.isWaitingOnModel)
        t.apply("session.tool.success", obj("""{"sessionID":"ses_w","assistantMessageID":"msg_a","id":"t1","content":[{"type":"text","text":"ok"}]}"""))
        assertTrue(t.isWaitingOnModel)
    }

    @Test
    fun promptBeforeFindsTheQuestionOfAReply() {
        val t = OpenCodeTranscript("ses_m")
        t.loadHistory(miniHistory, active = false)
        val msgs = t.toChatMessages("ses_m")
        assertEquals("msg_a1", t.promptBefore(msgs[1].id)?.id)
    }

    @Test
    fun adjacentAgentModelAndVariantChangesShareOneNotice() {
        val t = OpenCodeTranscript("ses_profile")
        t.apply("session.agent.selected", obj("""{"previous":"build","agent":"notools"}"""))
        t.apply("session.model.selected", obj("""{"previous":{"id":"old"},"model":{"id":"next","variant":"low"}}"""))
        t.apply("session.model.selected", obj("""{"previous":{"id":"next","variant":"low"},"model":{"id":"next","variant":"high"}}"""))
        val notice = t.toChatMessages("ses_profile").flatMap { it.toolCalls }.single()
        assertTrue(notice.command.contains("next (high)"))
        assertTrue(notice.command.contains("notools"))
        assertTrue(notice.output.contains("old"))
        assertFalse(notice.output.contains("(low)"))
    }

    @Test
    fun switchingBackBeforeSendingLeavesNoEmptyAssistantRow() {
        val t = OpenCodeTranscript("ses_profile")
        t.apply("session.agent.selected", obj("""{"previous":"build","agent":"notools"}"""))
        t.apply("session.agent.selected", obj("""{"previous":"notools","agent":"build"}"""))
        assertTrue(t.toChatMessages("ses_profile").isEmpty())
    }

    @Test
    fun localSendFailureEndsTurnAndClearsWaitingState() {
        val t = OpenCodeTranscript("ses_fail")
        t.addLocalPrompt("msg_p1", "yo", emptyList())
        assertTrue(t.isTurnActive)
        assertTrue(t.isWaitingOnModel)
        t.failLocalTurn("msg_p1", "Unavailable OpenCode agent: notools", "Agent not configured")
        assertFalse(t.isTurnActive)
        assertFalse(t.isWaitingOnModel)
        val msgs = t.toChatMessages("ses_fail")
        assertEquals(1, msgs.size)
        assertFalse(msgs.single().isStreaming)
        assertTrue(msgs.single().content.contains("Unavailable OpenCode agent: notools"))
    }

    @Test
    fun mixedPatchedAndPatchlessMetadataFilesKeepSinglePatchPathInSyncWithDiff() {
        val mixed = obj("""{"files":[
            {"file":"assets/icon.png","type":"update","patch":""},
            {"file":"src/A.kt","type":"update","patch":"Index: src/A.kt\n===\n--- src/A.kt\n+++ src/A.kt\n@@ -1 +1 @@\n-old\n+new\n"},
            {"file":"assets/banner.bin","type":"add"}
        ]}""")
        val meta = OpenCodeTranscript.toolMetaOf(mixed)
        assertNotNull(meta)
        assertEquals("src/A.kt", meta!!.patchPath)
        assertEquals("@@ -1 +1 @@\n-old\n+new", meta.diff)

        val multiPatched = obj("""{"files":[
            {"file":"assets/icon.png","type":"update","patch":"   "},
            {"file":"src/A.kt","type":"update","patch":"@@ -1 +1 @@\n-old\n+new\n"},
            {"file":"src/B.kt","type":"update","patch":"@@ -2 +2 @@\n-x\n+y\n"}
        ]}""")
        val multiMeta = OpenCodeTranscript.toolMetaOf(multiPatched)
        assertNotNull(multiMeta)
        assertNull(multiMeta!!.patchPath)
        assertEquals("▸ src/A.kt\n@@ -1 +1 @@\n-old\n+new\n▸ src/B.kt\n@@ -2 +2 @@\n-x\n+y", multiMeta.diff)
    }

    @Test
    fun paginatedActiveReloadDoesNotResurrectEarlierRepliesAtTail() {
        val t = OpenCodeTranscript("ses_page")
        // Turn 1 ran live (never reloaded from history, or paginated out later)
        t.apply("session.execution.started", obj("""{"sessionID":"ses_page"}"""))
        t.apply("session.step.started", obj("""{"sessionID":"ses_page","assistantMessageID":"msg_a1","started":100}"""))
        t.apply("session.text.delta", obj("""{"sessionID":"ses_page","assistantMessageID":"msg_a1","ordinal":0,"delta":"Hey, what do you need?"}"""))
        t.apply("session.step.ended", obj("""{"sessionID":"ses_page","assistantMessageID":"msg_a1","finish":"stop"}"""))
        t.apply("session.execution.succeeded", obj("""{"sessionID":"ses_page"}"""))

        // Turn 2 ran live and was seen in history
        t.apply("session.execution.started", obj("""{"sessionID":"ses_page"}"""))
        t.apply("session.step.started", obj("""{"sessionID":"ses_page","assistantMessageID":"msg_a2","started":200}"""))
        t.apply("session.text.delta", obj("""{"sessionID":"ses_page","assistantMessageID":"msg_a2","ordinal":0,"delta":"Old reply 2"}"""))
        t.apply("session.execution.succeeded", obj("""{"sessionID":"ses_page"}"""))
        t.loadHistory(listOf(
            obj("""{"id":"msg_u2","type":"user","text":"Prompt 2","time":{"created":150}}"""),
            obj("""{"id":"msg_a2","type":"assistant","time":{"created":200,"completed":210},"content":[{"type":"text","text":"Old reply 2"}]}""")
        ), active = false)

        // Turn 3 is running now
        t.apply("session.execution.started", obj("""{"sessionID":"ses_page"}"""))
        t.apply("session.step.started", obj("""{"sessionID":"ses_page","assistantMessageID":"msg_a3","started":350}"""))
        t.apply("session.tool.input.started", obj("""{"sessionID":"ses_page","assistantMessageID":"msg_a3","id":"call_live","name":"shell"}"""))

        // User re-opens chat: paginated reload returns only Turn 3's prompt and first stored step
        t.loadHistory(listOf(
            obj("""{"id":"msg_u3","type":"user","text":"Prompt 3","time":{"created":300}}"""),
            obj("""{"id":"msg_a3_stored","type":"assistant","time":{"created":310,"completed":320},"content":[{"type":"text","text":"Step 1 of turn 3"}]}""")
        ), active = true)

        val msgs = t.toChatMessages("ses_page")
        assertEquals(2, msgs.size)
        assertEquals("Prompt 3", msgs[0].content)
        val reply = msgs[1]
        assertTrue(reply.isStreaming)
        assertTrue(reply.content.contains("Step 1 of turn 3"))
        assertFalse(reply.content.contains("Hey, what do you need?"))
        assertFalse(reply.content.contains("Old reply 2"))
        assertEquals(listOf("call_live"), reply.toolCalls.map { it.id })
        assertEquals("RUNNING", reply.toolCalls.single().status)
    }

    @Test
    fun activeReloadSettlesRunningToolsOnEarlierTurnsOnly() {
        val t = OpenCodeTranscript("ses_settle")
        t.loadHistory(listOf(
            obj("""{"id":"msg_u1","type":"user","text":"First","time":{"created":10}}"""),
            obj("""{"id":"msg_a1","type":"assistant","time":{"created":20},"content":[{"type":"tool","id":"old_call","name":"shell","state":{"status":"running","input":{"command":"ls"}}}]}"""),
            obj("""{"id":"msg_u2","type":"user","text":"Second","time":{"created":30}}"""),
            obj("""{"id":"msg_a2","type":"assistant","time":{"created":40},"content":[{"type":"tool","id":"new_call","name":"shell","state":{"status":"running","input":{"command":"node jest.js"}}}]}""")
        ), active = true)

        val msgs = t.toChatMessages("ses_settle")
        assertEquals(4, msgs.size)
        assertEquals("TERMINATED", msgs[1].toolCalls.single().status)
        assertFalse(msgs[1].isStreaming)
        assertEquals("RUNNING", msgs[3].toolCalls.single().status)
        assertTrue(msgs[3].isStreaming)
    }

    private fun obj(json: String) = OpenCodeJson.parseToJsonElement(json).jsonObject
}
