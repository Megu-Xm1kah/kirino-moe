package ai.antigem.ui.browser

import kotlinx.coroutines.launch
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureHostTest {
    @Test fun solidPixelsRequireMatchingOpaqueRendererEvidence() {
        assertTrue(matchesSolidBackground(-1, "16777215"))
        assertTrue(matchesSolidBackground(0xff123456.toInt(), "1193046"))
        assertFalse(matchesSolidBackground(-1, "0"))
        assertFalse(matchesSolidBackground(0, "0"))
        assertFalse(matchesSolidBackground(-1, null))
        assertFalse(matchesSolidBackground(-1, "null"))
    }

    @Test fun callbackTimeoutCannotUseStaleDrawingOrSubstituteViewportForFullPage() = kotlinx.coroutines.runBlocking {
        var draws = 0
        var copies = 0
        suspend fun capture(fullPage: Boolean, marked: Boolean) = freshCapture(false, fullPage,
            draw = { draws++; true }, copyViewport = { copies++; marked })
        assertTrue(runCatching { capture(false, false) }.exceptionOrNull() is CaptureUnavailable)
        assertTrue(capture(false, true))
        assertTrue(runCatching { capture(true, true) }.exceptionOrNull() is CaptureUnavailable)
        assertTrue(draws == 0 && copies == 2)
    }

    @Test fun firstReadyDrawAvoidsFurtherWork() = kotlinx.coroutines.runBlocking {
        assertTrue(freshCapture(true, false, { true }, { error("unexpected copy") }))
        assertFalse(freshCapture(true, true, { false }, { error("viewport for full page") }))
    }

    @Test fun cancellationWhileAwaitingEvidenceDoesNotRetry() = kotlinx.coroutines.runBlocking {
        val waiting = kotlinx.coroutines.CompletableDeferred<Unit>()
        var attempts = 0
        val capture = launch {
            captureWithRecovery({ true }) {
                attempts++
                freshCapture(false, false, { error("stale draw") }) {
                    waiting.complete(Unit)
                    kotlinx.coroutines.awaitCancellation()
                }
            }
        }
        waiting.await()
        capture.cancel()
        capture.join()
        assertTrue(capture.isCancelled && attempts == 1)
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
}
