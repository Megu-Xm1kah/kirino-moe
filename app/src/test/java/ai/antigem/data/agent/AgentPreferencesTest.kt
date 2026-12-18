package ai.antigem.data.agent

import ai.antigem.domain.model.AgentKind
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentPreferencesTest {
    @Test fun fxStartsImplicitlyOnlyWithTheGlobalToggleAndItsOwnSelection() {
        assertTrue(AgentPreferences.fxAutoStartSelected(true, setOf(AgentKind.FX, AgentKind.AGY)))
        assertFalse(AgentPreferences.fxAutoStartSelected(false, setOf(AgentKind.FX)))
        assertFalse(AgentPreferences.fxAutoStartSelected(true, setOf(AgentKind.AGY)))
    }
}
