package ai.antigem.data.agent.fx

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pure ACP framing and URL pieces (no socket). */
class FxAcpClientTest {

    @Test
    fun acpUrl_keepsTheBasePathAndOtherQueryParameters() {
        val base = "https://bridge.example.com/base?_token=secret&x=1".toHttpUrlOrNull()!!
        val url = fxAcpUrl(base, "sail")
        assertEquals("/base/api/fx/acp", url.encodedPath)
        assertEquals("1", url.queryParameter("x"))
        assertEquals("sail", url.queryParameter("provider"))
        // the InstaBox gate token is sent as a header, never in the request URL
        assertNull(url.queryParameter("_token"))
    }

    @Test
    fun acpUrl_normalizesTheProvider() {
        val base = "http://127.0.0.1:4196".toHttpUrlOrNull()!!
        assertEquals("nano", fxAcpUrl(base, "NANO").queryParameter("provider"))
        assertEquals("nano", fxAcpUrl(base, "something-else").queryParameter("provider"))
        assertEquals("sail", fxAcpUrl(base, " sail ").queryParameter("provider"))
    }

    @Test
    fun providerNames_areOnlyNanoAndSail() {
        assertEquals(listOf("nano", "sail"), FxPreferences.PROVIDERS)
        assertEquals("nano", FxPreferences.normalizeProvider(null))
        assertEquals("nano", FxPreferences.normalizeProvider(""))
        assertEquals("sail", FxPreferences.normalizeProvider("Sail"))
    }

    @Test
    fun permissionMode_defaultsToAsk() {
        assertEquals("ask", FxPreferences.normalizeMode(null))
        assertEquals("ask", FxPreferences.normalizeMode("nonsense"))
        assertEquals("auto", FxPreferences.normalizeMode("Auto"))
        assertEquals("full-access", FxPreferences.normalizeMode("full-access"))
    }

    @Test
    fun notificationFrame_isAnEvent() {
        val event = parseFxFrame("""{"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"s1","update":{"sessionUpdate":"agent_message_chunk"}}}""")
        assertTrue(event is FxIncoming.Notification)
        event as FxIncoming.Notification
        assertEquals("session/update", event.method)
        assertEquals("s1", (event.params["sessionId"] as JsonPrimitive).content)
    }

    @Test
    fun requestFrame_keepsItsOwnId() {
        val event = parseFxFrame("""{"jsonrpc":"2.0","id":"perm-1","method":"session/request_permission","params":{"sessionId":"s1"}}""")
        assertTrue(event is FxIncoming.Request)
        event as FxIncoming.Request
        assertEquals("perm-1", (event.id as JsonPrimitive).content)
        assertEquals("session/request_permission", event.method)
    }

    @Test
    fun responseFrame_isNotAnEvent() {
        assertNull(parseFxFrame("""{"jsonrpc":"2.0","id":3,"result":{"sessionId":"s1"}}"""))
        assertNull(parseFxFrame("""{"jsonrpc":"2.0","id":4,"error":{"code":-32600,"message":"no"}}"""))
    }

    @Test
    fun junkFrame_isIgnored() {
        assertNull(parseFxFrame("not json"))
        assertNull(parseFxFrame("""["a"]"""))
        assertNull(parseFxFrame(""))
    }

    @Test
    fun incomingOf_requestWithoutParams_getsAnEmptyObject() {
        val event = fxIncomingOf(buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", 9)
            put("method", "fs/read_text_file")
        })
        assertNotNull(event)
        event as FxIncoming.Request
        assertTrue(event.params.isEmpty())
    }

    @Test
    fun bridgeFor_neverFallsBackToTheOtherMachine() {
        assertEquals("https://box" to "box-token", FxPreferences.bridgeFor(true, " https://box ", " box-token ", "http://phone"))
        assertEquals("http://phone" to "", FxPreferences.bridgeFor(false, "https://box", "box-token", " http://phone "))
        // a remote instance without a Box has no bridge at all (never the phone), and no bare token
        assertEquals("" to "", FxPreferences.bridgeFor(true, "", "box-token", "http://phone"))
        assertEquals("" to "", FxPreferences.bridgeFor(true, "   ", "box-token", "http://phone"))
        // a phone instance never borrows the Box
        assertEquals("http://phone" to "", FxPreferences.bridgeFor(false, "https://box", "box-token", "http://phone"))
    }

    @Test
    fun sessionParams_carryTheMcpServersAndTheOptionalSystemPrompt() {
        val servers = JsonArray(listOf(buildJsonObject {
            put("type", "http")
            put("name", "antigem_team")
            put("url", "http://127.0.0.1:4196/team/s/t")
            put("headers", JsonArray(listOf(buildJsonObject {
                put("name", "X-Device-Id")
                put("value", "device-1")
            })))
        }))
        val plain = fxSessionParams("/work", servers, persona = null, supportsSystemPrompt = true)
        assertEquals("/work", (plain["cwd"] as JsonPrimitive).content)
        assertEquals(servers, plain["mcpServers"])
        assertNull(plain["systemPrompt"])
        assertNull(plain["sessionId"])

        val team = fxSessionParams("/work", servers, persona = "You are Ada.", supportsSystemPrompt = true, sessionId = "s1")
        assertEquals("s1", (team["sessionId"] as JsonPrimitive).content)
        // fx 0.0.20 (session/new and session/load alike) takes a plain array of content blocks
        val prompt = team["systemPrompt"] as JsonArray
        val block = prompt.single() as JsonObject
        assertEquals("text", (block["type"] as JsonPrimitive).content)
        assertEquals("You are Ada.", (block["text"] as JsonPrimitive).content)
    }

    @Test
    fun sessionParams_dropTheSystemPromptWhenUnsupportedOrBlank() {
        assertNull(fxSessionParams("/w", JsonArray(emptyList()), "persona", supportsSystemPrompt = false)["systemPrompt"])
        assertNull(fxSessionParams("/w", JsonArray(emptyList()), "   ", supportsSystemPrompt = true)["systemPrompt"])
    }
}
