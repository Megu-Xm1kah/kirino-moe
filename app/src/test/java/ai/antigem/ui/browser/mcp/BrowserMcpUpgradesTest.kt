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
        val second = request("12.4")
        assertEquals(2, log.inFlightCount(31_000))
        assertEquals(0, log.inFlightCount(31_001))
        assertNull(log.find("missing"))
        first.responseHeaders = mapOf("Content-Type" to "text/plain")
        val found = requireNotNull(log.find("12.3"))
        assertEquals("12.3", found.requestId)
        assertEquals("text/plain", found.requestHeaders["Accept"])
        assertEquals("text/plain", found.responseHeaders["Content-Type"])
        first.status = 200
        assertEquals(1, log.inFlightCount(2000))
        first.status = 0
        first.finished = true
        assertEquals(1, log.inFlightCount(2000))
        second.error = "canceled"
        assertEquals(0, log.inFlightCount(2000))
        log.clear()
        assertNull(log.find("12.3"))
    }

    @Test fun cdpEventsPopulateNetworkRecords() {
        // Android's JSONObject is a stub on the local JVM. Check the adapter separately.
        val src = source("ui/browser/mcp/WebViewCdp")
        fun event(name: String) = src.substringAfter("\"Network.$name\" ->", "").substringBefore("\"Network.")
        assertTrue(event("requestWillBeSent").contains("record(Entry(id, req.headers()"))
        assertTrue(event("responseReceived").contains("e.responseHeaders = r.headers()"))
        assertTrue(event("loadingFinished").contains("e.finished = true"))
        assertTrue(event("loadingFailed").contains("e.error ="))
    }

    @Test fun sensitiveHeadersAreMaskedWithoutChangingOtherValues() {
        val names = listOf("Authorization", "PROXY-Authorization", "Cookie", "Set-Cookie",
            "X-API-Key", "x-auth-token", "X-CSRF-Token", "X-XSRF-Token")
        val result = redactHeaders(names.associateWith { "secret" } + ("Content-Type" to "text/plain"))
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
