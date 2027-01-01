package ai.antigem.data.agent.agy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgyRefreshTest {
    private val phone = AgyRefreshTarget("phone", local = true)
    private val other = AgyRefreshTarget("other", local = false)

    @Test fun onlyHealthySameTargetRefreshIsQuiet() {
        assertFalse(phone.needsReconnect(phone, true))
        assertTrue(phone.needsReconnect(null, null))
        assertTrue(phone.needsReconnect(phone, false))
        assertTrue(phone.needsReconnect(phone.copy(host = "other"), true))
        assertTrue(phone.needsReconnect(phone.copy(local = false), true))
    }

    @Test fun recoveryKeepsConnectingContentThroughoutExitAndNextPoll() {
        val exiting = AgyBanner(visible = true, connecting = true).finish(true)
        assertFalse(exiting.visible)
        assertTrue(exiting.connecting)
        assertEquals(exiting, exiting.finish(true))
    }

    @Test fun outageAppearsAfterQuietCheckOrFailedRetry() {
        val disconnected = AgyBanner(visible = true)
        assertEquals(disconnected, AgyBanner().finish(false))
        assertEquals(disconnected, AgyBanner(true, true).finish(false))
        assertEquals(AgyBanner(), disconnected.finish(true))
    }

    @Test fun emptyCatalogCanOnlyReuseSameTargetAndAccount() {
        val owner = AgyCatalogOwner(phone, "first")
        assertTrue(owner.retainCatalog(owner, empty = true))
        assertFalse(owner.retainCatalog(owner, empty = false))
        assertFalse(owner.retainCatalog(null, empty = true))
        assertFalse(owner.retainCatalog(owner.copy(target = other), empty = true))
        assertFalse(owner.retainCatalog(owner.copy(email = "second"), empty = true))
    }
}
