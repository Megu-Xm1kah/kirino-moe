package ai.antigem.ui.browser.mcp

import ai.antigem.ui.browser.captureOffset
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BrowserMcpUpgradesTest {
    @Test fun directDrawUsesNativeScrollOnlyForViewport() {
        assertEquals(-2300f, captureOffset(2300, false), 0f)
        assertEquals(-42f, captureOffset(42, false), 0f)
        assertEquals(0f, captureOffset(2300, true), 0f)
        val manager = source("ui/browser/BrowserSessionManager")
        assertTrue(manager.contains("canvas.scale(scale, scale)\n                wv.drawCapture(canvas)"))
        assertTrue(manager.contains("wv.drawCapture(Canvas(frame), fullPage)"))
        assertTrue(manager.contains("captureOffset(scrollX, fullPage), captureOffset(scrollY, fullPage)"))
    }

    @Test fun staleViewportInvalidatesPointsAndZoom() = runBlocking {
        val view = BrowserMcp.Viewport(1L, "https://example.org", 360.0, 720.0, 0.0, 2300.0, 1.0, 3.0)
        val original = BrowserMcp.Frame(1080, 2160, view)
        original.validate(view)
        var live = view
        var presses = 0
        suspend fun press() {
            original.validateDispatch { live }
            presses++
        }
        press()
        for (changed in listOf(view.copy(generation = 2L), view.copy(url = "https://example.org/new"),
            view.copy(x = 10.0), view.copy(y = 0.0), view.copy(width = 359.0),
            view.copy(height = 719.0), view.copy(scale = 1.1), view.copy(density = 2.0))) {
            // Simulate a change after point mapping, while waiting for hover or CDP.
            live = changed
            val failure = runCatching { press() }.exceptionOrNull()
            assertTrue(failure is BrowserMcp.FrameError)
            assertEquals(1, presses)
        }
        val mcp = source("ui/browser/mcp/BrowserMcp")
        assertTrue(mcp.contains("frame.validate(Viewport(tab.navGeneration.get(), vp))"))
        assertTrue(mcp.contains("frame.validate(raw.viewport)"))
    }

    @Test fun clipEdgesRoundOnceAndNeverSilentlyTruncate() {
        assertEquals(0 until 1080, captureSpan(-0.01, 360.02, 3.0, 1080))
        assertEquals(7997 until 8000, captureSpan(3998.5, 1.5, 2.0, 8000))
        assertEquals(1 until 3, captureSpan(0.6, 2.8, 1.0, 1080))
        fun rejected(start: Double, size: Double, limit: Int) {
            val error = runCatching { captureSpan(start, size, 2.0, limit) }.exceptionOrNull()
            assertTrue(error is IllegalArgumentException)
        }
        rejected(-0.5, 10.0, 1080)
        rejected(530.0, 10.5, 1080)
        rejected(0.0, 541.0, 1080)
        rejected(3999.0, 2.0, 8000)
        rejected(4001.0, 1.0, 8000)
        rejected(0.0, 0.1, 8000)
    }

    @Test fun delayedScreenshotRejectsNavigationReplacementAndRestrictedUrls() {
        assertTrue(screenshotEligible(7L, 7L, true, false))
        assertFalse(screenshotEligible(7L, 8L, true, false))
        assertFalse(screenshotEligible(7L, 7L, false, false))
        assertFalse(screenshotEligible(7L, 7L, true, true))
    }

    @Test fun incompleteFullPageFailsBeforeEncoding() {
        requireCompleteScreenshot(false)
        val failure = runCatching { requireCompleteScreenshot(true) }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
    }

    @Test fun bothCdpFallbacksRespectDocumentCaptureAndBoundScaling() {
        assertTrue(source("ui/browser/mcp/CdpBridge").contains("CdpTabs.draw(request, params)"))
        val mux = source("ui/browser/mcp/CdpBrowserMux")
        assertTrue(mux.contains("captureScreenshot(tab.id, fullPage, 100, allowed = request::current)"))
        assertTrue(mux.contains("if (fullPage) 0.0 else metrics.getDouble(2)"))
        assertTrue(mux.contains("require(w.toLong() * h <= 16_000_000)"))
    }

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
