package ai.antigem.data.agent.agy

import ai.antigem.data.remote.BridgeInfo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

class AgyAuthenticationTest {
    @Test fun requiresVerifiedInstallationAndReadsOfficialJobFields() {
        fun snapshot(json: String) = Json.parseToJsonElement(json).jsonObject
        assertFalse(BridgeInfo.parseCli(snapshot("""{"verified":false,"installSupported":false}""")).installSupported)
        assertTrue(BridgeInfo.parseCli(snapshot("""{"verified":true,"installSupported":true}""")).installSupported)
        assertTrue(BridgeInfo.parseCli(snapshot("""{"verified":true}""")).installSupported)
        assertFalse(BridgeInfo.parseCli(snapshot("""{"installed":true}""")).installed)
        assertFalse(BridgeInfo.parseCli(snapshot("""{"installed":true,"verified":false}""")).installed)
        val cli = snapshot("""{"installed":true,"verified":true,"version":"1.2.3",
            "job":{"kind":"update","running":false,"exitCode":0,"id":"a","message":"up_to_date"}}""")
        assertTrue(BridgeInfo.parseCli(cli).installed)
        assertEquals(BridgeInfo.Job("update", false, 0, "a", "up_to_date"), BridgeInfo.parseJob(cli))
        assertNull(BridgeInfo.parseJob(snapshot("""{"job":{"kind":"login","running":true}}""")))
    }

    @Test fun onlyOffersGoogleAuthorizationLinks() {
        val url = "https://accounts.google.com/o/oauth2/v2/auth?client_id=test"
        assertEquals(url, googleLoginUrl(url))
        assertNull(googleLoginUrl(url.replace("https:", "http:")))
        assertNull(googleLoginUrl(url.replace(".com/", ".com.example.org/")))
        assertNull(googleLoginUrl(url.replace(".com/", ".com@example.org/")))
        assertNull(googleLoginUrl("https://accounts.google.com/other"))
        assertNull(googleLoginUrl("$url\nmore output"))
    }
}
