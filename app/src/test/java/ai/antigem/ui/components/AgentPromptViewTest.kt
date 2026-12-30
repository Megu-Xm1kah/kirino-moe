package ai.antigem.ui.components

import ai.antigem.domain.model.AgentKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentPromptViewTest {
    private val id = "f99e85dc-265b-40d7-ad6b-1c915365b747"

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
