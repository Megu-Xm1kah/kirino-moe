package ai.antigem.data.agent.agy

import org.junit.Assert.*
import org.junit.Test

class AgyHubFeaturesTest {
    @Test fun webActionsRefuseBeforeBridgeAccess() = kotlinx.coroutines.runBlocking {
        val reason = AgyHubFeatures.reason("AGY web access")
        assertEquals(reason, AgyWebAccess.link("session").exceptionOrNull()?.message)
        assertEquals(reason, AgyWebAccess.setEnabled(true).exceptionOrNull()?.message)
    }
}
