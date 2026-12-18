package ai.antigem.ui.fx

import ai.antigem.data.agent.fx.FxPendingPermission
import ai.antigem.data.agent.fx.FxPermissionOption
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FxApprovalTest {
    private fun pending(vararg options: FxPermissionOption) = FxPendingPermission(
        cardId = "card-1",
        requestId = JsonPrimitive(1),
        sessionId = "session-1",
        title = "Run the command",
        toolName = "bash",
        options = options.toList()
    )

    @Test fun oneTimeAllowIsPreferred() {
        val p = pending(
            FxPermissionOption("always", "Always allow", "allow_always"),
            FxPermissionOption("once", "Allow once", "allow_once")
        )
        assertEquals("once", fxOneTimeAllow(p)?.optionId)
        assertEquals("always", fxAlwaysAllow(p)?.optionId)
        assertFalse(fxIsPermanentAllow(p))
        assertTrue(fxHasOneTimeAllow(p))
        assertTrue(fxBulkApprovable(p, "session-1"))
        assertFalse(fxBulkApprovable(p, "another-session"))
    }

    @Test fun onlyAPermanentAllowIsMarkedPermanent() {
        val p = pending(FxPermissionOption("always", "Always allow", "allow_always"))
        assertNull(fxOneTimeAllow(p))
        assertEquals("always", fxAlwaysAllow(p)?.optionId)
        assertTrue(fxIsPermanentAllow(p))
        assertFalse(fxHasOneTimeAllow(p))
        // bulk approval never grants a permanent permission
        assertFalse(fxBulkApprovable(p, "session-1"))
    }

    @Test fun onlyTheOpenSessionIsOnScreen() {
        val p = pending(FxPermissionOption("once", "Allow once", "allow_once"))
        assertTrue(fxIsOnScreen(p, "session-1"))
        assertFalse(fxIsOnScreen(p, "session-2"))
        assertFalse(fxIsOnScreen(p, null))
        assertFalse(fxIsOnScreen(p, " "))
    }

    @Test fun aRejectOnlyRequestHasNoAllow() {
        val p = pending(
            FxPermissionOption("no", "Deny", "reject_once"),
            FxPermissionOption("never", "Never allow", "reject_always")
        )
        assertNull(fxOneTimeAllow(p))
        assertNull(fxAlwaysAllow(p))
        assertEquals("no", fxRejectOption(p)?.optionId)
        assertFalse(fxIsPermanentAllow(p))
        assertFalse(fxHasOneTimeAllow(p))
    }

    @Test fun aPermanentGrantSendsExactlyItsOptionId() {
        val p = pending(
            FxPermissionOption("always", "Always allow", "allow_always"),
            FxPermissionOption("other", "Allow for the project", "allow_project")
        )
        val call = ai.antigem.domain.model.ToolCall(id = p.cardId, name = p.toolName, command = p.title)
        val response = fxAlwaysResponse(call, fxAlwaysAllow(p)!!)
        assertEquals(listOf("always"), response.selectedOptionIds)
        assertEquals(false, response.isMultiSelect)
        assertNull(response.writeInResponse)
    }

    @Test fun unknownAllowVariantsAreNeverMatched() {
        // the backend answers allow_once through approveTool and allow_always by explicit option id:
        // any other allow spelling must not become either button
        val p = pending(
            FxPermissionOption("session", "Allow for the session", "allow_session"),
            FxPermissionOption("project", "Allow for the project", "allow_project")
        )
        assertNull(fxOneTimeAllow(p))
        assertNull(fxAlwaysAllow(p))
        assertFalse(fxIsPermanentAllow(p))
        assertFalse(fxHasOneTimeAllow(p))
    }
}
