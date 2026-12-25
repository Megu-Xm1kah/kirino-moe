package ai.antigem.ui.agents

import ai.antigem.data.local.LocalServerStatus
import ai.antigem.data.remote.SystemStatus
import ai.antigem.domain.model.AgentKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentStatusAgyRefreshTest {

    private fun offlineAgyEntry() = AgentStatusEntry(
        agent = AgentKind.AGY,
        label = "Offline",
        color = SystemStatus.OFFLINE.dotColor,
        detail = "The local server is not running.",
        action = AgentStatusAction("Start") {},
        pending = false,
        isReady = false,
        running = false,
        stoppedByUser = false
    )

    @Test
    fun staysOfflineWhenServerStoppedHubOfflineAndNoRunningChats() {
        val result = reconcileLocalAgyEntry(
            entry = offlineAgyEntry(),
            serverStatus = LocalServerStatus.Stopped(exitCode = 0),
            hubOnline = false,
            runningChats = 0,
            readyLabel = "Ready"
        )
        assertEquals("Offline", result.label)
        assertFalse(result.isReady)
        assertFalse(result.running)
        assertEquals("The local server is not running.", result.detail)
    }

    @Test
    fun promotesToReadyWhenHubIsOnlineEvenIfServerStatusStopped() {
        val result = reconcileLocalAgyEntry(
            entry = offlineAgyEntry(),
            serverStatus = LocalServerStatus.Stopped(exitCode = 0),
            hubOnline = true,
            runningChats = 0,
            readyLabel = "Ready"
        )
        assertEquals("Ready", result.label)
        assertEquals(SystemStatus.READY.dotColor, result.color)
        assertTrue(result.isReady)
        assertTrue(result.running)
        assertNull(result.detail)
        assertNull(result.action)
    }

    @Test
    fun promotesToReadyWhenLocalServerIsRunning() {
        val result = reconcileLocalAgyEntry(
            entry = offlineAgyEntry(),
            serverStatus = LocalServerStatus.Running(),
            hubOnline = false,
            runningChats = 0,
            readyLabel = "Ready"
        )
        assertEquals("Ready", result.label)
        assertTrue(result.isReady)
        assertTrue(result.running)
        assertNull(result.action)
    }

    @Test
    fun promotesToReadyWhenAgyHasRunningChats() {
        val result = reconcileLocalAgyEntry(
            entry = offlineAgyEntry(),
            serverStatus = LocalServerStatus.Idle,
            hubOnline = false,
            runningChats = 2,
            readyLabel = "Ready"
        )
        assertEquals("Ready", result.label)
        assertTrue(result.isReady)
        assertTrue(result.running)
    }

    @Test
    fun preservesStoppedByUserLatch() {
        val stopped = offlineAgyEntry().copy(
            label = "Stopped",
            stoppedByUser = true
        )
        val result = reconcileLocalAgyEntry(
            entry = stopped,
            serverStatus = LocalServerStatus.Running(),
            hubOnline = true,
            runningChats = 0,
            readyLabel = "Ready"
        )
        assertEquals("Stopped", result.label)
        assertTrue(result.stoppedByUser)
        assertFalse(result.isReady)
    }

    @Test
    fun preservesErrorEntryWithoutMaskingItAsReady() {
        val error = offlineAgyEntry().copy(
            label = "Error",
            color = SystemStatus.ERROR.dotColor,
            detail = "agy is not installed"
        )
        val result = reconcileLocalAgyEntry(
            entry = error,
            serverStatus = LocalServerStatus.Running(),
            hubOnline = false,
            runningChats = 0,
            readyLabel = "Ready"
        )
        assertEquals("Error", result.label)
        assertFalse(result.isReady)
        assertFalse(result.running)
    }
}
