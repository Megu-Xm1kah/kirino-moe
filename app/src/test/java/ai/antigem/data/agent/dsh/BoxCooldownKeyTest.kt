package ai.antigem.data.agent.dsh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * The canonical cooldown key: one box's machine cooldown must never back off another box's dials,
 * even when both boxes share the same bridge host.
 */
class BoxCooldownKeyTest {
    @Test
    fun sameMachineAndHost_sameKey() {
        val a = CloudCooldownTracker.boxKeyFor("kirino-lab", "https://bridge.example.com")
        val b = CloudCooldownTracker.boxKeyFor("kirino-lab", "https://bridge.example.com/")
        assertEquals(a, b)
    }

    @Test
    fun differentMachine_differentKey() {
        assertNotEquals(
            CloudCooldownTracker.boxKeyFor("kirino-lab", "https://bridge.example.com"),
            CloudCooldownTracker.boxKeyFor("kirino-2", "https://bridge.example.com")
        )
    }

    @Test
    fun differentHost_differentKey() {
        assertNotEquals(
            CloudCooldownTracker.boxKeyFor("kirino-lab", "https://bridge.example.com"),
            CloudCooldownTracker.boxKeyFor("kirino-lab", "https://other.example.com")
        )
    }

    @Test
    fun hostKey_normalizesSchemeHostAndPort() {
        assertEquals(
            "https://bridge.example.com:443",
            CloudCooldownTracker.hostKeyFor("https://bridge.example.com/path?x=1")
        )
        assertEquals(
            "https://bridge.example.com:443",
            CloudCooldownTracker.hostKeyFor("HTTPS://BRIDGE.EXAMPLE.COM:443")
        )
        assertEquals("http://127.0.0.1:4196", CloudCooldownTracker.hostKeyFor("http://127.0.0.1:4196"))
        assertEquals(
            "https://bridge.example.com:8443",
            CloudCooldownTracker.hostKeyFor("https://bridge.example.com:8443")
        )
    }

    @Test
    fun hostKey_isBlankForBlankOrUnparsableUrl() {
        assertEquals("", CloudCooldownTracker.hostKeyFor(""))
        assertEquals("", CloudCooldownTracker.hostKeyFor(null))
        assertEquals("", CloudCooldownTracker.hostKeyFor("not a url"))
    }

    @Test
    fun boxKey_combinesMachineAndHost() {
        assertEquals(
            "kirino-lab@https://bridge.example.com:443",
            CloudCooldownTracker.boxKeyFor(" kirino-lab ", "https://bridge.example.com")
        )
    }

    @Test
    fun boxKey_leavesOutABlankPart() {
        assertEquals(
            "https://bridge.example.com:443",
            CloudCooldownTracker.boxKeyFor("", "https://bridge.example.com")
        )
        assertEquals("kirino-lab", CloudCooldownTracker.boxKeyFor("kirino-lab", ""))
        assertEquals("", CloudCooldownTracker.boxKeyFor("", ""))
        // An unparsable URL has no host, so the machine alone identifies the box.
        assertEquals("kirino-lab", CloudCooldownTracker.boxKeyFor("kirino-lab", "not a url"))
    }
}
