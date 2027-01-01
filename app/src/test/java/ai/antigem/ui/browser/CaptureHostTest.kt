package ai.antigem.ui.browser

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureHostTest {
    @Test fun onlyConfirmedEmptyBlankDocumentAllowsSolidPixels() {
        assertTrue(acceptSolidFrame("about:blank", "true"))
        assertFalse(acceptSolidFrame("about:blank", "false"))
        assertFalse(acceptSolidFrame("about:blank", null))
        assertFalse(acceptSolidFrame("https://example.org/", "true"))
        assertFalse(acceptSolidFrame(null, "true"))
    }

    @Test fun persistentBlankFailsAfterTwoDrawAttempts() = kotlinx.coroutines.runBlocking {
        var attempts = 0
        val failure = runCatching {
            captureWithRecovery<Unit>({ true }) {
                attempts++
                throw CaptureUnavailable("blank")
            }
        }.exceptionOrNull()
        assertTrue(failure is CaptureUnavailable && attempts == 2)
    }

    @Test fun transientFailureRetriesOnlyOnce() = kotlinx.coroutines.runBlocking {
        val attempts = mutableListOf<Boolean>()
        val value = captureWithRecovery({ true }) { retry ->
            attempts.add(retry)
            if (!retry) throw CaptureUnavailable("blank")
            "ready"
        }
        assertTrue(value == "ready" && attempts == listOf(false, true))
    }

    @Test fun changedPageAndCancellationNeverRetry() = kotlinx.coroutines.runBlocking {
        for (error in listOf(CaptureUnavailable("stale"), kotlinx.coroutines.CancellationException("closed"))) {
            var attempts = 0
            val result = runCatching {
                captureWithRecovery<Unit>({ error !is CaptureUnavailable }) { attempts++; throw error }
            }
            assertTrue(result.exceptionOrNull() === error && attempts == 1)
        }
    }

    @Test fun solidFramesOfAnyColorCountAsBlank() {
        for (color in listOf(0, -1, 0xFF000000.toInt(), 0xFF121212.toInt(), 0xFFFF0000.toInt())) {
            assertTrue("0x${color.toUInt().toString(16)}",
                uniformPixels(8, 4) { _, row -> row.fill(color) })
        }
    }

    @Test fun anyDifferingPixelMeansContent() {
        val rows = listOf(IntArray(8) { 0xFF000000.toInt() }, IntArray(8) { 0xFF000000.toInt() },
            IntArray(8) { 0xFF000000.toInt() }.also { it[5] = -1 }, IntArray(8) { 0xFF000000.toInt() })
        assertFalse(uniformPixels(8, 4) { y, out -> rows[y].copyInto(out) })
    }

    @Test fun emptyFramesAreBlankWithoutReadingRows() {
        assertTrue(uniformPixels(0, 10) { _, _ -> throw AssertionError("must not read") })
        assertTrue(uniformPixels(10, 0) { _, _ -> throw AssertionError("must not read") })
    }

    @Test fun captureRequiresARealWindowAndHostsHiddenWebViews() {
        val host = source("ui/browser/CaptureHost")
        assertTrue(host.contains("view.isAttachedToWindow && view.isShown && view.windowVisibility == View.VISIBLE"))
        assertTrue(host.contains("wm.addView(host, overlay)"))
        assertTrue(host.contains("WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE"))
        assertTrue(host.contains("alpha = 0f"))
        assertTrue(host.contains("beginCapturePlayback()"))
        assertTrue(host.contains("endCapturePlayback()"))
        assertTrue(host.contains("getPixels(out, 0, width, 0, y, width, 1)"))
        assertFalse(host.contains("pixel != -1 && pixel != 0"))
        val manager = source("ui/browser/BrowserSessionManager")
        assertTrue(host.contains("dialog.window?.setLayout(width, height)"))
        assertTrue(host.contains("if (retry) awaitVisualFrame(view)"))
        assertTrue(host.contains("if (privateDisplay) return super.dispatchDraw(canvas)"))
        assertTrue(manager.contains("var solid = blank(frame)"))
        assertTrue(manager.contains("solid && !fullPage && copyViewport(frame)"))
        assertTrue(manager.contains("if (retry) alternate?.invoke() else null"))
        assertTrue(manager.contains("captureWithRecovery("))
        assertTrue(manager.contains("The WebView did not draw the page (blank frame)"))
        val mcp = source("ui/browser/mcp/BrowserMcp")
        assertTrue(mcp.contains("val visibleOnScreen = withContext(Dispatchers.Main) { tab.isVisibleOnScreen() }"))
        assertTrue(mcp.contains("val direct = if (visibleOnScreen) surface(1800) else null"))
        assertTrue(mcp.contains("takeUnless { it.looksBlank() }"))
        for (bridge in listOf("CdpBridge", "CdpBrowserMux")) {
            val code = source("ui/browser/mcp/$bridge")
            assertTrue(code.contains("answerWithDrawing("))
            assertFalse(code.contains("SCREENSHOT_WAIT_MS"))
        }
    }

    private fun source(path: String): String {
        val relative = "src/main/java/ai/antigem/$path.kt"
        return listOf(File(relative), File("app", relative)).first { it.isFile }.readText()
    }
}
