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
        assertEquals("once", fxAllowOption(p)?.optionId)
        assertFalse(fxIsPermanentAllow(p))
        assertTrue(fxHasOneTimeAllow(p))
    }

    @Test fun onlyAPermanentAllowIsMarkedPermanent() {
        val p = pending(FxPermissionOption("always", "Always allow", "allow_always"))
        assertEquals("always", fxAllowOption(p)?.optionId)
        assertTrue(fxIsPermanentAllow(p))
        assertFalse(fxHasOneTimeAllow(p))
    }

    @Test fun aRejectOnlyRequestHasNoAllow() {
        val p = pending(FxPermissionOption("no", "Deny", "reject_once"))
        assertNull(fxAllowOption(p))
        assertFalse(fxIsPermanentAllow(p))
        assertFalse(fxHasOneTimeAllow(p))
    }
}
