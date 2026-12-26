package ai.antigem.data.remote

import ai.antigem.data.remote.core.AgyCsrfManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AgyBridgeReconcileTest {

    private lateinit var service: AgyBridgeService

    @Before
    fun setUp() {
        AgyCsrfManager.instance.clearToken()
        service = AgyBridgeService()
    }

    @After
    fun tearDown() {
        AgyCsrfManager.instance.clearToken()
    }

    @Test
    fun staleSocketCloseDoesNotClobberNewerConnectedState() {
        val gen1 = service.nextHubMonitorGeneration()
        assertTrue(service.onHubMonitorOpened(gen1))

        val gen2 = service.nextHubMonitorGeneration()
        assertTrue(service.onHubMonitorOpened(gen2))
        service.updateHubStatus(AgyHubStatus(status = "online", csrfToken = "csrf-live-1"))

        assertTrue(service.systemConnectionState.value.isReady)

        // Late close/failure from gen1 must be ignored
        assertFalse(service.onHubMonitorClosedOrFailed(gen1))
        assertTrue(service.systemConnectionState.value.isBridgeOnline)
        assertTrue(service.systemConnectionState.value.isReady)
        assertEquals(SystemStatus.READY, service.systemConnectionState.value.status)
    }

    @Test
    fun currentSocketCloseTransitionsStateToOffline() {
        val gen1 = service.nextHubMonitorGeneration()
        assertTrue(service.onHubMonitorOpened(gen1))
        service.updateHubStatus(AgyHubStatus(status = "online", csrfToken = "csrf-live-2"))
        assertTrue(service.systemConnectionState.value.isReady)

        assertTrue(service.onHubMonitorClosedOrFailed(gen1))
        assertEquals(SystemConnectionState.Offline, service.systemConnectionState.value)
        assertFalse(service.systemConnectionState.value.isBridgeOnline)
    }

    @Test
    fun resetStateInvalidatesPreviousGenerationAndTransitionsToOffline() {
        val gen1 = service.nextHubMonitorGeneration()
        assertTrue(service.onHubMonitorOpened(gen1))
        service.updateHubStatus(AgyHubStatus(status = "online", csrfToken = "csrf-live-3"))
        assertTrue(service.systemConnectionState.value.isReady)

        service.resetState()
        assertEquals(SystemConnectionState.Offline, service.systemConnectionState.value)
        assertFalse(service.isCurrentHubMonitorGeneration(gen1))
        assertFalse(service.onHubMonitorOpened(gen1))
    }

    @Test
    fun applyReconciledServerStatusTransitionsOfflineToReady() {
        assertEquals(SystemConnectionState.Offline, service.systemConnectionState.value)

        service.applyReconciledServerStatus(
            AgyHubStatus(status = "online", csrfToken = "csrf-reconciled")
        )

        val state = service.systemConnectionState.value
        assertTrue(state is SystemConnectionState.Connected)
        assertTrue(state.isBridgeOnline)
        assertTrue(state.isHubOnline)
        assertTrue(state.isReady)
        assertEquals(SystemStatus.READY, state.status)
        assertEquals(BridgeConnectionState.CONNECTED_READY, service.connectionState.value)
    }
}
