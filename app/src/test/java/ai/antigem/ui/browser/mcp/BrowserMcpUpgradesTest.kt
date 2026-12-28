package ai.antigem.ui.browser.mcp

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class BrowserMcpUpgradesTest {
    private fun source(path: String): String {
        val relative = "src/main/java/ai/antigem/$path.kt"
        return listOf(File(relative), File("app", relative)).first { it.isFile }.readText()
    }

    @Test fun networkRecordsAndPendingLifetime() {
        val log = NetworkLog()
        fun request(id: String) = NetworkLog.Entry(id, mapOf("Accept" to "text/plain"),
            "https://example.org", "GET", "Fetch", 1000L, 1.0).also(log::record)
        val first = request("12.3")
        request("12.4")
        assertEquals(2, log.inFlightCount(31_000))
        assertEquals(2, log.inFlightCount(31_001))
        assertNull(log.find("missing"))
        first.responseHeaders = mapOf("Content-Type" to "text/plain")
        val found = requireNotNull(log.find("12.3"))
        assertEquals("12.3", found.requestId)
        assertEquals("text/plain", found.requestHeaders["Accept"])
        assertEquals("text/plain", found.responseHeaders["Content-Type"])
        val start = log.lastActivityAtMs
        log.activity("Network.loadingFailed", "12.4", now = start + 1)
        assertEquals(start + 1, log.lastActivityAtMs)
        log.activity("Network.responseReceived", "12.3", 200, start + 2)
        assertEquals(start + 2, log.lastActivityAtMs)
        assertEquals(200, first.status)
        assertEquals(1, log.inFlightCount())
        log.activity("Network.loadingFinished", "12.3", now = start + 3)
        assertEquals(start + 3, log.lastActivityAtMs)
        assertTrue(first.finished)
        assertEquals(0, log.inFlightCount())
        for (type in listOf("WebSocket", "EventSource")) {
            log.record(NetworkLog.Entry(type, emptyMap(), "https://example.org", "GET", type, 0, 0.0))
        }
        assertEquals(0, log.inFlightCount())
        request("failed")
        log.activity("Network.responseReceived", "failed", 503)
        log.activity("Network.loadingFailed", "failed")
        log.clear()
        assertEquals(2L, log.failedRequestSeq.get())
        assertNull(log.find("12.3"))
    }

    @Test fun cdpEventsPopulateNetworkRecords() {
        // Android's JSONObject is a stub on the local JVM. Check the adapter separately.
        val src = source("ui/browser/mcp/WebViewCdp")
        fun event(name: String) = src.substringAfter("val entry = active[requestId]").substringAfterLast("when (method) {").substringAfter("\"Network.$name\" ->", "").substringBefore("\"Network.")
        assertTrue(event("requestWillBeSent").contains("record(Entry(id, req.headers()"))
        assertTrue(event("responseReceived").contains("e.responseHeaders = r.headers()"))
        assertTrue(src.contains("\"Network.loadingFinished\", \"Network.loadingFailed\" -> activity(method, requestId)"))
        assertTrue(event("loadingFailed").contains("e.error ="))
    }

    @Test fun sensitiveHeadersAreMaskedWithoutChangingOtherValues() {
        val names = listOf("Authorization", "PROXY-Authorization", "X-Authorization", "X-Forwarded-Authorization",
            "Cookie", "Set-Cookie", "X-Cookie",
            "Api-Key", "X-Goog-Api-Key", "X-Amz-Security-Token",
            "X-API-Key", "x-auth-token", "X-CSRF-Token", "X-XSRF-Token")
        val result = redactHeaders(names.associateWith { "secret" } + mapOf("Content-Type" to "text/plain", "Cache-Control" to "private"))
        assertEquals("private", result["Cache-Control"])
        names.forEach { assertEquals("[redacted]", result[it]) }
        assertEquals("text/plain", result["Content-Type"])
    }

    @Test fun waitRequiresConditionsAndBoundedTimeout() {
        fun rejected(args: Map<String, Any?>) {
            assertTrue(runCatching { waitConditions(args) }.exceptionOrNull() is IllegalArgumentException)
        }
        rejected(emptyMap())
        rejected(mapOf("text" to " ", "network_idle" to false))
        val args = mapOf("selector" to "button", "network_idle" to true)
        assertEquals(listOf("selector", "network_idle") to 10_000L, waitConditions(args))
        for (seconds in listOf(1.0, 2.5, 30.0)) {
            assertEquals((seconds * 1000).toLong(), waitConditions(args + ("timeout_seconds" to seconds)).second)
        }
        for (bad in listOf(0, 31, "abc")) rejected(args + ("timeout_seconds" to bad))
    }

    @Test fun browserToolContracts() {
        val registry = source("data/remote/McpToolRegistry")
        val readOnly = registry.substringAfter("readOnlyTools = setOf(").substringBefore(")")
        assertTrue(readOnly.contains("\"browser_wait\""))
        assertFalse(readOnly.contains("\"browser_storage\""))
        val tools = source("ui/browser/mcp/BrowserMcp")
        for (tool in listOf("browser_wait", "browser_storage")) assertTrue(tools.contains("put(tool(\"$tool\""))
    }
}
