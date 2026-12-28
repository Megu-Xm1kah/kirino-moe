package ai.antigem.data.agent.providers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pure JSON parsing and draft validation of the unified registry client (no bridge). */
class UnifiedRegistryClientTest {

    @Test
    fun providersAnswer_parsesThePublicShape() {
        val providers = parseUnifiedProviders(
            """
            {"success":true,"providers":[
              {"id":"coralbricks","label":"Coral","base_url":"https://api.example.com/v1","models":["m1","m2"],"has_key":true},
              {"id":"local","base_url":"http://127.0.0.1:8000"}
            ]}
            """.trimIndent()
        )
        assertEquals(2, providers.size)
        assertEquals("Coral", providers[0].label)
        assertEquals("https://api.example.com/v1", providers[0].baseUrl)
        assertEquals(listOf("m1", "m2"), providers[0].models)
        assertTrue(providers[0].hasKey)
        assertEquals("", providers[1].label)
        assertFalse(providers[1].hasKey)
        // an unknown field (the registry never sends a key, but a future one must not break parsing)
        assertEquals(1, parseUnifiedProviders("""{"success":true,"providers":[{"id":"x","base_url":"https://a.b","has_key":false,"extra":1}]}""").size)
    }

    @Test
    fun providersAnswer_reportsTheBridgeError() {
        val failure = runCatching { parseUnifiedProviders("""{"success":false,"error":"providers.json: provider \"x\": base_url is required"}""") }
        assertEquals("providers.json: provider \"x\": base_url is required", failure.exceptionOrNull()?.message)

        // an unreadable body is a clean error, not a crash or the raw body
        val broken = runCatching { parseUnifiedProviders("<html>nope</html>") }
        assertTrue(broken.exceptionOrNull() is UnifiedRegistryException)
        assertFalse(broken.exceptionOrNull()?.message.orEmpty().contains("html"))
    }

    @Test
    fun providerAnswer_parsesTheCommittedEntry() {
        val provider = parseUnifiedProvider(
            """{"success":true,"provider":{"id":"p","label":"P","base_url":"https://api.example.com","models":[],"has_key":true}}"""
        )
        assertEquals("p", provider.id)
        assertTrue(provider.hasKey)
        val missing = runCatching { parseUnifiedProvider("""{"success":true}""") }
        assertTrue(missing.exceptionOrNull() is UnifiedRegistryException)
    }

    @Test
    fun harnessesAnswer_parsesInstalled() {
        val harnesses = parseUnifiedHarnesses(
            """{"success":true,"harnesses":[{"id":"codex","name":"codex","installed":true},{"id":"dsh","name":"DeepSeek Harness","installed":false}]}"""
        )
        assertEquals(listOf("codex", "dsh"), harnesses.map { it.id })
        assertTrue(harnesses[0].installed)
        assertFalse(harnesses[1].installed)
        val failure = runCatching { parseUnifiedHarnesses("""{"success":false,"error":"harnesses.json: duplicate harness id \"x\""}""") }
        assertEquals("harnesses.json: duplicate harness id \"x\"", failure.exceptionOrNull()?.message)
    }

    @Test
    fun actionAnswer_requiresSuccess() {
        parseUnifiedAction("""{"success":true}""")
        val failure = runCatching { parseUnifiedAction("""{"success":false,"error":"provider not found"}""") }
        assertEquals("provider not found", failure.exceptionOrNull()?.message)
        val broken = runCatching { parseUnifiedAction("") }
        assertTrue(broken.exceptionOrNull() is UnifiedRegistryException)
    }

    @Test
    fun bridgeError_readsOnlyTheErrorField() {
        assertEquals("bad id", unifiedBridgeError("""{"success":false,"error":"bad id"}"""))
        assertNull(unifiedBridgeError("""{"success":true}"""))
        assertNull(unifiedBridgeError("not json"))
        assertNull(unifiedBridgeError("""{"error":""}"""))
    }

    @Test
    fun sameEndpoint_matchesTheRegistry() {
        assertTrue(unifiedSameEndpoint("https://api.example.com/v1", " https://api.example.com/v1 "))
        // scheme, host (with port) and escaped path all count, as in registry.go
        assertFalse(unifiedSameEndpoint("https://api.example.com/v1", "http://api.example.com/v1"))
        assertFalse(unifiedSameEndpoint("https://api.example.com/v1", "https://api.example.com/v2"))
        assertFalse(unifiedSameEndpoint("https://api.example.com/v1", "https://api.example.com:8443/v1"))
        assertFalse(unifiedSameEndpoint("https://api.example.com/a%2Fb", "https://api.example.com/a/b"))
        // a trailing slash is a different escaped path to the registry, so it is one here too
        assertFalse(unifiedSameEndpoint("https://api.example.com", "https://api.example.com/"))
        // unparseable values fall back to the trimmed text
        assertTrue(unifiedSameEndpoint(" not a url ", "not a url"))
        assertFalse(unifiedSameEndpoint("not a url", "still not a url"))
    }

    @Test
    fun draft_acceptsHttpsAndLoopbackHttp() {
        assertNull(unifiedProviderError(UnifiedProviderDraft(id = "p1", baseUrl = "https://api.example.com/v1")))
        assertNull(unifiedProviderError(UnifiedProviderDraft(id = "P-1.a_b", baseUrl = "http://127.0.0.1:8000")))
        assertNull(unifiedProviderError(UnifiedProviderDraft(id = "p", baseUrl = "http://localhost:1234/v1")))
    }

    @Test
    fun draft_rejectsUnsafeIdOrUrl() {
        // id: the registry's own shape
        assertTrue(unifiedProviderError(UnifiedProviderDraft(id = "", baseUrl = "https://a.b")).orEmpty().contains("1-64"))
        assertTrue(unifiedProviderError(UnifiedProviderDraft(id = "-p", baseUrl = "https://a.b")).orEmpty().contains("1-64"))
        assertTrue(unifiedProviderError(UnifiedProviderDraft(id = "a/b", baseUrl = "https://a.b")).orEmpty().contains("1-64"))
        assertTrue(unifiedProviderError(UnifiedProviderDraft(id = "a".repeat(65), baseUrl = "https://a.b")).orEmpty().contains("1-64"))
        // url: required, valid, no credentials/query/fragment, https or loopback http
        assertEquals("Base URL is required.", unifiedProviderError(UnifiedProviderDraft(id = "p", baseUrl = " ")))
        assertTrue(unifiedProviderError(UnifiedProviderDraft(id = "p", baseUrl = "not a url")).orEmpty().contains("valid URL"))
        assertTrue(unifiedProviderError(UnifiedProviderDraft(id = "p", baseUrl = "http://api.example.com")).orEmpty().contains("https://"))
        assertTrue(unifiedProviderError(UnifiedProviderDraft(id = "p", baseUrl = "https://user:pass@api.example.com")).orEmpty().contains("credentials"))
        assertTrue(unifiedProviderError(UnifiedProviderDraft(id = "p", baseUrl = "https://api.example.com?x=1")).orEmpty().contains("query"))
        assertTrue(unifiedProviderError(UnifiedProviderDraft(id = "p", baseUrl = "https://api.example.com#f")).orEmpty().contains("query"))
        // a NUL model name is rejected like the registry does
        assertTrue(unifiedProviderError(UnifiedProviderDraft(id = "p", baseUrl = "https://a.b", models = listOf("ok", "bad\u0000"))).orEmpty().contains("model"))
    }
}
