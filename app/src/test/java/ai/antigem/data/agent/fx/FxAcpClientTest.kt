package ai.antigem.data.agent.fx

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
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
    fun acpUrl_keepsAValidCustomProvider() {
        val base = "http://127.0.0.1:4196".toHttpUrlOrNull()!!
        // exact case, like the bridge: a configured "NANO" is not the legacy "nano"
        assertEquals("NANO", fxAcpUrl(base, "NANO").queryParameter("provider"))
        assertEquals("sail", fxAcpUrl(base, " sail ").queryParameter("provider"))
        // a configured custom provider is never coerced back to nano
        assertEquals("coralbricks", fxAcpUrl(base, " coralbricks ").queryParameter("provider"))
        assertEquals("nanogpt-2-custom", fxAcpUrl(base, "nanogpt-2-custom").queryParameter("provider"))
        // an unsafe id never travels as an argv word
        assertEquals("nano", fxAcpUrl(base, "--flag").queryParameter("provider"))
        assertEquals("nano", fxAcpUrl(base, "a/b").queryParameter("provider"))
    }

    @Test
    fun acpUrl_carriesModelAndAnyConfiguredEffortLevel() {
        val base = "http://127.0.0.1:4196".toHttpUrlOrNull()!!
        // the saved model and a level only the model's own config offers (none, a custom name)
        val url = fxAcpUrl(base, "voight", effort = "none", model = "qwen/qwen3.8-27b")
        assertEquals("qwen/qwen3.8-27b", url.queryParameter("model"))
        assertEquals("none", url.queryParameter("effort"))
        assertEquals("deep", fxAcpUrl(base, "voight", effort = "deep").queryParameter("effort"))
        // canonical ladder names fold to lowercase, auto and blank send no flag
        assertEquals("xhigh", fxAcpUrl(base, "voight", effort = "XHIGH").queryParameter("effort"))
        assertNull(fxAcpUrl(base, "voight", effort = "auto").queryParameter("effort"))
        assertNull(fxAcpUrl(base, "voight", effort = "").queryParameter("effort"))
        // unsafe values never travel: the bridge would reject them anyway
        assertNull(fxAcpUrl(base, "voight", effort = "a/b").queryParameter("effort"))
        assertNull(fxAcpUrl(base, "voight", effort = "--flag").queryParameter("effort"))
        assertNull(fxAcpUrl(base, "voight", model = "bad model").queryParameter("model"))
        assertNull(fxAcpUrl(base, "voight", model = "--flag").queryParameter("model"))
        assertEquals("", FxPreferences.launchEffort(null))
        assertEquals("", FxPreferences.launchEffort("AUTO"))
    }

    @Test
    fun providerInfo_carriesPerModelLevels() {
        val raw = """{"id":"voight","label":"Voight","models":["qwen/qwen3.8-27b","qwen/plain"],""" +
            """"model_efforts":{"qwen/qwen3.8-27b":["low","medium","xhigh"],"qwen/plain":[]}}"""
        val info = fxProviderInfoOf(FxJson.parseToJsonElement(raw) as JsonObject)!!
        assertEquals("voight", info.id)
        assertEquals(listOf("low", "medium", "xhigh"), info.modelEfforts["qwen/qwen3.8-27b"])
        // a known model with no levels stays known-empty, distinct from not answered yet
        assertEquals(emptyList<String>(), info.modelEfforts["qwen/plain"])
        assertNull(fxProviderInfoOf(JsonObject(emptyMap())))
        // an old bridge without model_efforts parses fine and knows nothing
        val legacy = fxProviderInfoOf(
            FxJson.parseToJsonElement("""{"id":"sail","models":["m1"]}""") as JsonObject
        )!!
        assertEquals("m1", legacy.models.single())
        assertTrue(legacy.modelEfforts.isEmpty())
    }

    @Test
    fun providerNames_keepTheLegacyDefaultsButAcceptCustomIds() {
        assertEquals(listOf("nano", "sail"), FxPreferences.PROVIDERS)
        assertEquals("nano", FxPreferences.normalizeProvider(null))
        assertEquals("nano", FxPreferences.normalizeProvider(""))
        // every valid id keeps its exact case, like the bridge's check
        assertEquals("Sail", FxPreferences.normalizeProvider("Sail"))
        assertEquals("coralbricks", FxPreferences.normalizeProvider(" coralbricks "))
        assertEquals("nanogpt-2-custom", FxPreferences.normalizeProvider("nanogpt-2-custom"))
        // only a blank or unsafe value falls back
        assertEquals("nano", FxPreferences.normalizeProvider("has space"))
        assertEquals("nano", FxPreferences.normalizeProvider("../etc"))
        assertEquals("nano", FxPreferences.normalizeProvider("--flag"))
        assertEquals("nano", FxPreferences.normalizeProvider("a/" + "b".repeat(64)))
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
    fun responseFrame_isAnOrderedEvent() {
        // responses travel through the same stream as notifications, so the collector settles them in order
        val ok = parseFxFrame("""{"jsonrpc":"2.0","id":3,"result":{"sessionId":"s1"}}""") as FxIncoming.Response
        assertEquals(3L, ok.id)
        assertNull(ok.error)
        assertNotNull(ok.result)
        val failed = parseFxFrame("""{"jsonrpc":"2.0","id":4,"error":{"code":-32600,"message":"no"}}""") as FxIncoming.Response
        assertEquals(4L, failed.id)
        assertEquals(-32600, failed.error?.code)
        assertEquals("no", failed.error?.message)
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

    @Test
    fun modeAction_failsClosed() {
        assertEquals(FxModeAction.NONE, fxModeAction("ask", "ask", emptyList()))
        // the process was launched --ask and the session's mode is not known yet
        assertEquals(FxModeAction.ASSUME_ASK, fxModeAction("ask", "", emptyList()))
        // a known wider mode can never be left active because the list is missing
        assertEquals(FxModeAction.REFUSE, fxModeAction("ask", "full-access", emptyList()))
        assertEquals(FxModeAction.REFUSE, fxModeAction("auto", "", emptyList()))
        assertEquals(FxModeAction.REFUSE, fxModeAction("full-access", "ask", listOf("ask", "auto")))
        assertEquals(FxModeAction.SET, fxModeAction("auto", "ask", listOf("ask", "auto", "full-access")))
    }

    @Test
    fun approve_neverPicksAPermanentGrant() {
        val once = FxPermissionOption("o1", "Allow once", "allow_once")
        val always = FxPermissionOption("o2", "Always allow", "allow_always")
        assertEquals("o1", FxChatBackend.approveOptionOf(listOf(once, always)))
        // only a permanent allow: a generic Allow answers nothing (the card asks explicitly)
        assertNull(FxChatBackend.approveOptionOf(listOf(always)))
        assertNull(FxChatBackend.approveOptionOf(emptyList()))
    }

    @Test
    fun phoneOnlyPaths_areNotRemoteWorkspaces() {
        assertTrue(FxChatBackend.isPhoneOnlyPath("/"))
        assertTrue(FxChatBackend.isPhoneOnlyPath("/data/user/0/kirino.moe/files/home/projects"))
        assertTrue(FxChatBackend.isPhoneOnlyPath("/data/data/kirino.moe/files"))
        assertTrue(FxChatBackend.isPhoneOnlyPath("/storage/emulated/0/DCIM"))
        // the Box's own workspace and ordinary remote folders are fine
        assertTrue(!FxChatBackend.isPhoneOnlyPath("/data/workspace"))
        assertTrue(!FxChatBackend.isPhoneOnlyPath("/root/projects/kirino"))
        assertTrue(!FxChatBackend.isPhoneOnlyPath("/home/user"))
    }

    @Test
    fun configOnlyFullAccessRestoreIsNotAsk() {
        // a restored session that only reports its mode through configOptions, without modes metadata
        val restored = listOf(FxConfigOption(id = "mode", name = "Session Mode", category = "mode", currentValue = "full-access"))
        val current = fxModeOf(restored)
        assertEquals("full-access", current)
        // Ask must be switched (or the prompt refused) before anything runs
        assertEquals(FxModeAction.SET, fxModeAction("ask", current.orEmpty(), listOf("ask", "auto", "full-access")))
        assertEquals(FxModeAction.REFUSE, fxModeAction("ask", current.orEmpty(), emptyList()))
        assertNull(fxModeOf(emptyList()))
    }

    @Test
    fun permissionMatching_explicitAndCrossChat() {
        // no expected id: only the chat on screen
        assertTrue(FxChatBackend.permissionMatches("s1", null, "s1"))
        assertTrue(!FxChatBackend.permissionMatches("s2", null, "s1"))
        assertTrue(!FxChatBackend.permissionMatches("s1", null, null))
        // explicit id: that session, attached or not (a background Jarvis approval)
        assertTrue(FxChatBackend.permissionMatches("s2", "s2", "s1"))
        assertTrue(FxChatBackend.permissionMatches("s2", "s2", null))
        assertTrue(!FxChatBackend.permissionMatches("s1", "s2", "s1"))
        // a blank id never matches
        assertTrue(!FxChatBackend.permissionMatches("s1", "", "s1"))
    }

    @Test
    fun aReceivedAnswerSurvivesADisconnectAndSettlesInOrder() {
        val inbox = FxResponseInbox<String>()
        inbox.add(1L, "reply")
        inbox.received(1L)
        // the socket ended: an answer already received is not a failure
        assertTrue(inbox.failPending { true }.isEmpty())
        assertEquals("reply", inbox.settle(1L))
        assertNull(inbox.settle(1L))
    }

    @Test
    fun aReplacedCollectorDropsQueuedAnswers() {
        val inbox = FxResponseInbox<String>()
        inbox.add(1L, "reply")
        inbox.received(1L)
        // the collector was replaced before it settled the queued answer: it must not wait forever
        assertEquals(listOf("reply"), inbox.dropSettling())
        assertNull(inbox.settle(1L))
    }

    @Test
    fun unansweredRequestsFailOnDisconnect() {
        val inbox = FxResponseInbox<String>()
        inbox.add(2L, "waiting")
        assertEquals(listOf("waiting"), inbox.failPending { true })
        assertNull(inbox.settle(2L))
        // an intentional close forgets both kinds
        inbox.add(3L, "again")
        inbox.received(3L)
        inbox.forget(3L)
        assertTrue(inbox.failPending { true }.isEmpty())
        assertTrue(inbox.dropSettling().isEmpty())
    }

    @Test
    fun pickerOptions_useTheSavedChoicesOnlyWhenListed() {
        val cached = listOf(
            FxConfigOption(id = "model", name = "Model", category = "model", currentValue = "default",
                options = listOf(FxConfigChoice("m1", "M1"), FxConfigChoice("m2", "M2"))),
            FxConfigOption(id = "mode", name = "Mode", category = "mode", currentValue = "ask",
                options = listOf(FxConfigChoice("ask", "Ask"), FxConfigChoice("full-access", "Full access"))),
            FxConfigOption(id = "effort", name = "Effort", category = "thought_level", currentValue = "low",
                options = listOf(FxConfigChoice("low", "Low"), FxConfigChoice("high", "High")))
        )
        val picked = fxOptionsForPicker(cached, model = "m2", effort = "high", mode = "ask")
        assertEquals("m2", picked.first { it.id == "model" }.currentValue)
        assertEquals("high", picked.first { it.id == "effort" }.currentValue)
        assertEquals("ask", picked.first { it.id == "mode" }.currentValue)
        // a model this provider does not list stays as it was
        assertEquals("default", fxOptionsForPicker(cached, model = "other", effort = "", mode = "ask")
            .first { it.id == "model" }.currentValue)
    }

    @Test
    fun noEffortOptionIsInvented() {
        // fx 0.0.20 advertises provider, model and mode only
        assertNull(fxEffortOption(listOf(
            FxConfigOption(id = "provider", name = "Provider", category = "model_config"),
            FxConfigOption(id = "model", name = "Model", category = "model")
        )))
        val withEffort = listOf(FxConfigOption(id = "thinking", name = "Thinking", category = "thought_level",
            currentValue = "low", options = listOf(FxConfigChoice("low", "Low"))))
        assertEquals("thinking", fxEffortOption(withEffort)?.id)
    }

    @Test
    fun modes_comeFromTheModeOptionWhenTheModesObjectIsMissing() {
        val options = listOf(FxConfigOption(id = "mode", name = "Mode", category = "mode", currentValue = "ask",
            options = listOf(FxConfigChoice("ask", "Ask"), FxConfigChoice("full-access", "Full access"))))
        assertEquals(listOf("ask", "full-access"), modesFromOptions(options).map { it.id })
        assertTrue(modesFromOptions(emptyList()).isEmpty())
    }

    @Test
    fun onlyTheVisibleChatIsReattached() {
        // the same chat, before or after it got its ACP id
        assertTrue(fxIsVisibleSession("s1", "s1", "fxl_1"))
        assertTrue(fxIsVisibleSession("fxl_1", "s1", "fxl_1"))
        // another chat, or none, is never taken over
        assertTrue(!fxIsVisibleSession("s2", "s1", "fxl_1"))
        assertTrue(!fxIsVisibleSession(null, "s1", "fxl_1"))
    }

    @Test
    fun providerAliases_shareOnePreferenceKeyAndKeepCase() {
        // the exact legacy names are the only aliases; any other id keeps its case
        assertEquals("nano", FxPreferences.normalizeProvider("nano"))
        assertEquals("sail", FxPreferences.normalizeProvider("sail"))
        assertEquals("NANO", FxPreferences.normalizeProvider("NANO"))
        assertEquals("Sail", FxPreferences.normalizeProvider("Sail"))
        assertEquals("Others", FxPreferences.normalizeProvider(" Others "))
        // nano and nanogpt-custom are one provider for the saved model, effort and options
        assertEquals("nanogpt-custom", FxPreferences.canonicalProvider("nano"))
        assertEquals("nanogpt-custom", FxPreferences.canonicalProvider("nanogpt-custom"))
        assertEquals("sail", FxPreferences.canonicalProvider("sail"))
        assertEquals("Others", FxPreferences.canonicalProvider("Others"))
    }

    @Test
    fun pinnedDefaultModelFollowsTheProvider() {
        assertEquals("deepseek/deepseek-v4.1-flash-1214:thinking", fxPinnedDefaultModel("nano"))
        assertEquals("deepseek-ai/DeepSeek-V4.1-Flash-1214", fxPinnedDefaultModel("sail"))
        // a custom provider is its own id when nothing was listed, its first listed model otherwise
        assertEquals("coralbricks", fxPinnedDefaultModel("coralbricks"))
        val providers = listOf(FxProviderInfo("coralbricks", "coralbricks", listOf("coral/model-a", "coral/model-b")))
        assertEquals("coral/model-a", fxPinnedDefaultModel("coralbricks", providers))
    }

    @Test
    fun phoneBridgeOnlyAcceptsThisPhoneLoopback() {
        // this phone's bridge: its address, custom port included
        assertEquals("http://127.0.0.1:1236", fxPhoneBridgeUrl("http://127.0.0.1:1236", false))
        assertEquals("http://127.0.0.1:4321", fxPhoneBridgeUrl("http://127.0.0.1:4321", false))
        assertEquals("http://localhost:1236", fxPhoneBridgeUrl(" http://localhost:1236 ", false))
        assertEquals("http://[::1]:1236", fxPhoneBridgeUrl("http://[::1]:1236", false))
        // remote mode (a PC, an SSH tunnel or a server): the configured URL is never used, the Go
        // bridge's loopback default is
        assertEquals("http://127.0.0.1:1236", fxPhoneBridgeUrl("http://127.0.0.1:9999", true, defaultLocalUrl = "http://127.0.0.1:1236"))
        // a remote host is refused in favor of the local bridge
        assertEquals("http://127.0.0.1:1236", fxPhoneBridgeUrl("http://192.168.1.5:1236", false, defaultLocalUrl = "http://127.0.0.1:1236"))
        assertEquals("http://127.0.0.1:1236", fxPhoneBridgeUrl("https://bridge.example.com", false, defaultLocalUrl = "http://127.0.0.1:1236"))
        // nothing local: fail closed (never the remote URL)
        assertEquals("", fxPhoneBridgeUrl("https://bridge.example.com", false))
        assertEquals("", fxPhoneBridgeUrl("", false))
        // loopback hosts only
        assertTrue(fxIsPhoneHost("127.0.0.1"))
        assertTrue(fxIsPhoneHost("::1"))
        assertTrue(fxIsPhoneHost("[::1]"))
        assertTrue(!fxIsPhoneHost("192.168.1.5"))
        assertTrue(!fxIsPhoneHost("bridge.example.com"))
    }

    @Test
    fun configOptions_roundTripForThePickerCache() {
        val options = listOf(FxConfigOption(id = "model", name = "Model", category = "model", currentValue = "m1",
            options = listOf(FxConfigChoice("m1", "M1", "one"))))
        val raw = FxJson.encodeToString(ListSerializer(FxConfigOption.serializer()), options)
        assertEquals(options, FxJson.decodeFromString(ListSerializer(FxConfigOption.serializer()), raw))
    }
}
