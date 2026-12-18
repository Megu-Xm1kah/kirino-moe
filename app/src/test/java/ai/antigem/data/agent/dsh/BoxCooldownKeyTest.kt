package ai.antigem.data.agent.dsh

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The canonical cooldown key: one box's machine cooldown must never back off another box's dials,
 * even when both boxes share the same bridge host.
 */
class BoxCooldownKeyTest {
    @Before
    fun resetTracker() {
        // Each test uses its own host, and an empty scope starts the flows clean.
        CloudCooldownTracker.switchScope("")
    }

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

    // ---------------------------------------------------------------- deadline migration

    @Test
    fun resolvingABox_movesTheBareHostDeadlineAndKeepsTheLaterOne() {
        val url = "https://migrate.example.com"
        val host = "https://migrate.example.com:443"
        val box = "kirino-lab@$host"
        val earlier = future(5)
        val later = future(30)

        // The box already has a later deadline, and an earlier one sits under the bare host.
        CloudCooldownTracker.recordUntilIso(iso(later), box)
        CloudCooldownTracker.switchScope(host)
        CloudCooldownTracker.recordUntilIso(iso(earlier), host)
        assertEquals(earlier, CloudCooldownTracker.cooldownUntilMs.value)

        val key = CloudCooldownTracker.boxKeyFor("kirino-lab", url)

        assertEquals(box, key)
        // The move keeps the later deadline and carries the scope with it.
        assertEquals(box, CloudCooldownTracker.scopeKey.value)
        assertEquals(later, CloudCooldownTracker.cooldownUntilMs.value)
        assertEquals(0L, CloudCooldownTracker.remainingMs(host))
    }

    @Test
    fun canonicalKey_resolvesTheOnlyBoxAndMigratesItsHostDeadline() {
        val url = "https://canonical.example.com"
        val host = "https://canonical.example.com:443"
        val box = "kirino-lab@$host"
        CloudCooldownTracker.boxKeyFor("kirino-lab", url) // the box is known for the host
        CloudCooldownTracker.switchScope("https://elsewhere.example.com:443")
        CloudCooldownTracker.recordUntilIso(iso(future(15)), host)

        assertEquals(box, CloudCooldownTracker.canonicalKeyFor(url))
        assertEquals(0L, CloudCooldownTracker.remainingMs(host))
        assertTrue(CloudCooldownTracker.remainingMs(box) > 0L)
    }

    @Test
    fun ambiguousHost_isNotAssignedToOneBox() {
        val url = "https://ambiguous.example.com"
        val host = "https://ambiguous.example.com:443"
        val boxA = "machine-a@$host"
        val boxB = "machine-b@$host"

        // Both boxes are known on the host first: that is what makes it ambiguous.
        CloudCooldownTracker.boxKeyFor("machine-a", url)
        CloudCooldownTracker.boxKeyFor("machine-b", url)
        // A deadline recorded under the bare host, before either box is resolved again.
        CloudCooldownTracker.recordUntilIso(iso(future(10)), host)

        // Resolving each box while the host is ambiguous must not let either claim the deadline.
        assertEquals(boxA, CloudCooldownTracker.boxKeyFor("machine-a", url))
        assertEquals(boxB, CloudCooldownTracker.boxKeyFor("machine-b", url))

        // Both boxes still fall back to the bare host key, which keeps the deadline.
        assertEquals(host, CloudCooldownTracker.canonicalKeyFor(url))
        assertEquals(host, CloudCooldownTracker.scopeKey.value)
        assertTrue(CloudCooldownTracker.remainingMs(host) > 0L)
        assertTrue(CloudCooldownTracker.remainingMs(boxA) > 0L)
        assertTrue(CloudCooldownTracker.remainingMs(boxB) > 0L)

        // Neither box key owns the deadline: once the bare host one is cleared, both read zero.
        CloudCooldownTracker.clear(host)
        assertEquals(0L, CloudCooldownTracker.remainingMs(boxA))
        assertEquals(0L, CloudCooldownTracker.remainingMs(boxB))
    }

    @Test
    fun anotherBoxsMigration_neverLowersOrDropsADeadline() {
        val url = "https://two-boxes.example.com"
        val host = "https://two-boxes.example.com:443"
        val boxA = "machine-a@$host"
        val boxB = "machine-b@$host"

        CloudCooldownTracker.recordUntilIso(iso(future(30)), boxA)
        CloudCooldownTracker.switchScope(host)
        CloudCooldownTracker.recordUntilIso(iso(future(5)), host)

        CloudCooldownTracker.boxKeyFor("machine-b", url) // migrates the host deadline to B only

        assertEquals(0L, CloudCooldownTracker.remainingMs(host))
        assertTrue(CloudCooldownTracker.remainingMs(boxA) > 20 * 60_000L)
        assertTrue(CloudCooldownTracker.remainingMs(boxB) > 0L)
    }

    private fun future(minutes: Long): Long = System.currentTimeMillis() + minutes * 60_000L

    private fun iso(ms: Long): String = Instant.ofEpochMilli(ms).toString()
}
