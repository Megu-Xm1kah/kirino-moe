package ai.antigem.ui.browser

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureHostTest {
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
        assertTrue(manager.contains("val visibleOnScreen = tab.isVisibleOnScreen()"))
        assertTrue(manager.contains("captureWithRecovery("))
        assertTrue(manager.contains("The WebView did not draw the page (blank frame)"))
        val mcp = source("ui/browser/mcp/BrowserMcp")
        assertTrue(mcp.contains("val visibleOnScreen = withContext(Dispatchers.Main) { tab.isVisibleOnScreen() }"))
        assertTrue(mcp.contains("val direct = if (visibleOnScreen) surface(6000) else null"))
    }

    private fun source(path: String): String {
        val relative = "src/main/java/ai/antigem/$path.kt"
        return listOf(File(relative), File("app", relative)).first { it.isFile }.readText()
    }
}
