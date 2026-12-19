package ai.antigem.data.teams

import ai.antigem.data.teams.safety.Policy
import ai.antigem.data.teams.safety.Policy.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TeamsPhase4Test {
    @Test fun editRunsEverydayWorkAndAsksForRiskyAndOutward() {
        assertEquals(Decision.ALLOW, Policy.decide(Access.EDIT, "approval", "bash", "npm test"))
        assertEquals(Decision.ALLOW, Policy.decide(Access.EDIT, "approval", "edit", "src/app.ts"))
        assertEquals(Decision.ASK, Policy.decide(Access.EDIT, "approval", "bash", "rm -rf build"))
        assertEquals(Decision.ASK, Policy.decide(Access.EDIT, "approval", "bash", "sudo apt install x"))
        assertEquals(Decision.ASK, Policy.decide(Access.EDIT, "approval", "bash", "git push origin main"))
        assertEquals(Decision.ASK, Policy.decide(Access.FULL, "approval", "bash", "git push"))
        assertEquals(Decision.ALLOW, Policy.decide(Access.FULL, "approval", "bash", "rm -rf build"))
        assertEquals(Decision.ASK, Policy.decide(Access.FULL, "approval", "bash", "curl -X POST https://api.example.com/x"))
        assertEquals(Decision.ALLOW, Policy.decide(Access.EDIT, "approval", "bash", "curl https://example.com"))
    }

    @Test fun talkAndReadLevels() {
        assertEquals(Decision.DENY, Policy.decide(Access.TALK, "approval", "bash", "ls"))
        assertEquals(Decision.ALLOW, Policy.decide(Access.READ, "approval", "read", "README.md"))
        assertEquals(Decision.DENY, Policy.decide(Access.READ, "approval", "edit", "README.md"))
    }

    @Test fun teamToolsQuestionsAndAlwaysRules() {
        assertEquals(Decision.ALLOW, Policy.decide(Access.TALK, "approval", "mcp", "antigem_team_team_info"))
        assertEquals(Decision.ALLOW, Policy.decide(Access.TALK, "approval", "mcp__team__team_message", "to=bob hi"))
        assertEquals(Decision.ALLOW, Policy.decide(Access.TALK, "approval", "team_note", "hello"))
        // command text or a non-team tool mentioning a team must never grant itself access
        assertEquals(Decision.DENY, Policy.decide(Access.TALK, "approval", "bash", "git push # mcp__team__"))
        assertEquals(Decision.ASK, Policy.decide(Access.EDIT, "approval", "bash", "git push origin main # antigem_team"))
        assertEquals(Decision.DENY, Policy.decide(Access.TALK, "approval", "bash", "antigem_team_team_info"))
        assertEquals(Decision.ASK, Policy.decide(Access.EDIT, "approval", "bash", "rm -rf build # team"))
        assertEquals(Decision.ASK, Policy.decide(Access.FULL, "question", "ask", "Which API?"))
        val key = Policy.keyOf("bash", "git push origin main")
        assertEquals("Bash(git push)", key)
        assertEquals(Decision.ALLOW, Policy.decide(Access.EDIT, "approval", "bash", "git push origin main", setOf(key)))
        assertTrue(Policy.isOutward("mcp", "slack_send_message"))
        assertFalse(Policy.isOutward("bash", "git status"))
    }

    /** A command of several lines is judged whole; "Always" on a chained command remembers exactly that command. */
    @Test fun wholeCommandsAndExactAlwaysKeys() {
        val commit = "git add a.ts && git commit -m \"$(cat <<'EOF'\nfix: a\nEOF\n)\" && git push origin main"
        assertEquals(Decision.ASK, Policy.decide(Access.EDIT, "approval", "bash", commit))
        assertEquals(Decision.ASK, Policy.decide(Access.AUTO, "approval", "bash", commit))
        assertEquals("Bash(git push)", Policy.keyOf("bash", "cd /work/app && git push origin main"))
        assertEquals("Bash(git status && git push)", Policy.keyOf("bash", "git status && git push"))
        assertEquals("Bash(npm test && git push)", Policy.keyOf("bash", "cd /work/app && npm test && git push"))
        assertEquals("Bash($commit)", Policy.keyOf("bash", commit))
        // the old first-words keys no longer let anything else through
        val old = setOf("Bash(cd /work/app)", "Bash(git status)", "Bash(cd)")
        assertEquals(Decision.ASK, Policy.decide(Access.EDIT, "approval", "bash", "cd /work/app && rm -rf ~", old))
        assertEquals(Decision.ASK, Policy.decide(Access.EDIT, "approval", "bash", "git status; git push", old))
        assertEquals(Decision.ALLOW, Policy.decide(Access.EDIT, "approval", "bash", "cd /work/app && git push", setOf("Bash(git push)")))
        assertEquals(Decision.ASK, Policy.decide(Access.EDIT, "approval", "bash", "git push && curl -X POST https://x.example/a", setOf("Bash(git push)")))
    }

    /** The attention feed clips the shown text; the request's whole command is what the policy judges. */
    @Test fun attentionItemsKeepTheWholeCommand() {
        val item = ai.antigem.data.attention.AttentionHub.Item("r1", "approval", "Bash", "git add . && git commit -m \"$(cat <<'EOF' …", "", emptyList(), 0L,
            full = "git add . && git commit -m \"$(cat <<'EOF'\nx\nEOF\n)\" && git push")
        assertTrue(item.whole.endsWith("git push"))
        assertEquals("npm test", ai.antigem.data.attention.AttentionHub.Item("r2", "approval", "Bash", "npm test", "", emptyList(), 0L).whole)
    }
}
