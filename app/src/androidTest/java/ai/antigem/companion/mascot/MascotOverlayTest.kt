package ai.antigem.companion.mascot

import android.graphics.Bitmap
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertDoesNotExist
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Instrumentation coverage for [MascotOverlay] interaction:
 * - tap vs double tap callbacks
 * - drag + settled position clamped to bounds
 * - touches outside the sprite hitbox pass through to underlying content
 * - null sprite renders no hitbox and intercepts nothing
 * - reduced motion settles without waiting for fling/spring animation frames
 */
@RunWith(AndroidJUnit4::class)
class MascotOverlayTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val tag = "Gemini Chan"

    private fun testSprite(): MascotSpriteSet {
        val manifestJson = """
            {
              "version": 1,
              "id": "gemini-chan",
              "frameWidth": 8,
              "frameHeight": 8,
              "anchorX": 4,
              "anchorY": 7,
              "states": {
                "idle": {"sheet": "idle.png", "frames": 4, "fps": 8, "loop": true},
                "drag": {"sheet": "drag.png", "frames": 4, "fps": 8, "loop": true},
                "landing": {"sheet": "landing.png", "frames": 4, "fps": 10, "loop": false}
              }
            }
        """.trimIndent()
        val parsed = MascotManifest.parse(manifestJson)
        assertTrue("test manifest should parse: $parsed", parsed is MascotManifestResult.Valid)
        val manifest = (parsed as MascotManifestResult.Valid).manifest
        val sheet = Bitmap.createBitmap(32, 8, Bitmap.Config.ARGB_8888).asImageBitmap()
        return MascotSpriteSet(
            manifest = manifest,
            sheets = mapOf("idle" to sheet, "drag" to sheet, "landing" to sheet),
        )
    }

    private fun dragRoot(start: Offset, end: Offset, steps: Int = 8) {
        composeRule.onRoot().performTouchInput {
            down(start)
            for (i in 1..steps) {
                val t = i / steps.toFloat()
                moveTo(Offset(start.x + (end.x - start.x) * t, start.y + (end.y - start.y) * t))
            }
            up()
        }
    }

    @Test
    fun tapCallsOnOpenOnceAndDoubleTapCallsOnPetOnce() {
        val sprite = testSprite()
        val opens = AtomicInteger(0)
        val pets = AtomicInteger(0)

        composeRule.setContent {
            MascotOverlay(
                sprite = sprite,
                contentDescription = tag,
                reducedMotion = true,
                initialPositionNormalized = MascotPoint(0.5f, 0.5f),
                onOpen = { opens.incrementAndGet() },
                onPet = { pets.incrementAndGet() },
            )
        }
        composeRule.waitForIdle()

        // Single tap: detectTapGestures waits for the double-tap timeout before firing onTap.
        composeRule.onNodeWithContentDescription(tag).performTouchInput {
            down(center)
            moveTo(center)
            up()
        }
        composeRule.waitUntil(timeoutMillis = 2_000L) { opens.get() == 1 }
        assertEquals(1, opens.get())
        assertEquals(0, pets.get())

        // Double tap: two taps 120 ms apart (above doubleTapMinTime, below doubleTapTimeout).
        composeRule.onNodeWithContentDescription(tag).performTouchInput {
            down(center)
            moveTo(center)
            up()
            advanceEventTime(120L)
            down(center)
            moveTo(center)
            up()
        }
        composeRule.waitUntil(timeoutMillis = 2_000L) { pets.get() == 1 }
        assertEquals(1, opens.get())
        assertEquals(1, pets.get())
    }

    @Test
    fun dragSettlesWithinBoundsAndReportsNormalizedPosition() {
        composeRule.mainClock.autoAdvance = false
        val sprite = testSprite()
        val settled = AtomicReference<MascotPoint?>(null)
        val settles = AtomicInteger(0)

        composeRule.setContent {
            MascotOverlay(
                sprite = sprite,
                contentDescription = tag,
                size = 80.dp,
                reducedMotion = false,
                initialPositionNormalized = MascotPoint(0.5f, 0.5f),
                onSettled = {
                    settled.set(it)
                    settles.incrementAndGet()
                },
            )
        }
        composeRule.waitForIdle()

        val rootBounds = composeRule.onRoot().fetchSemanticsNode().boundsInRoot
        val startBounds = composeRule.onNodeWithContentDescription(tag).fetchSemanticsNode().boundsInRoot

        // Drag to the root's top-left corner: position must clamp and normalize to (0, 0).
        dragRoot(startBounds.center, Offset(1f, 1f))
        composeRule.mainClock.advanceTimeBy(2_000L)
        composeRule.waitForIdle()

        assertNotNull("Drag release should settle and report a position", settled.get())
        assertEquals(1, settles.get())
        val topLeft = settled.get()!!
        assertEquals(0f, topLeft.x, 0.001f)
        assertEquals(0f, topLeft.y, 0.001f)
        val afterTopLeft = composeRule.onNodeWithContentDescription(tag).fetchSemanticsNode().boundsInRoot
        assertTrue("settled left ${afterTopLeft.left} must be >= 0", afterTopLeft.left >= 0f - 0.5f)
        assertTrue("settled top ${afterTopLeft.top} must be >= 0", afterTopLeft.top >= 0f - 0.5f)
        assertTrue("settled right ${afterTopLeft.right} must be <= ${rootBounds.right}", afterTopLeft.right <= rootBounds.right + 0.5f)
        assertTrue("settled bottom ${afterTopLeft.bottom} must be <= ${rootBounds.bottom}", afterTopLeft.bottom <= rootBounds.bottom + 0.5f)

        // Drag to the root's bottom-right corner: position must clamp and normalize to (1, 1).
        dragRoot(afterTopLeft.center, Offset(rootBounds.right - 1f, rootBounds.bottom - 1f))
        composeRule.mainClock.advanceTimeBy(2_000L)
        composeRule.waitForIdle()

        assertEquals(2, settles.get())
        val bottomRight = settled.get()!!
        assertEquals(1f, bottomRight.x, 0.001f)
        assertEquals(1f, bottomRight.y, 0.001f)
        assertTrue("normalized x must be in 0..1", bottomRight.x in 0f..1f)
        assertTrue("normalized y must be in 0..1", bottomRight.y in 0f..1f)
        val afterBottomRight = composeRule.onNodeWithContentDescription(tag).fetchSemanticsNode().boundsInRoot
        assertTrue("settled right must stay inside root", afterBottomRight.right <= rootBounds.right + 0.5f)
        assertTrue("settled bottom must stay inside root", afterBottomRight.bottom <= rootBounds.bottom + 0.5f)
        assertTrue("settled left must stay inside root", afterBottomRight.left >= 0f - 0.5f)
        assertTrue("settled top must stay inside root", afterBottomRight.top >= 0f - 0.5f)
    }

    @Test
    fun reducedMotionDragSettlesImmediatelyWithoutAnimationWait() {
        composeRule.mainClock.autoAdvance = false
        val sprite = testSprite()
        val settled = AtomicReference<MascotPoint?>(null)
        val settles = AtomicInteger(0)

        composeRule.setContent {
            MascotOverlay(
                sprite = sprite,
                contentDescription = tag,
                size = 80.dp,
                reducedMotion = true,
                initialPositionNormalized = MascotPoint(0.5f, 0.5f),
                onSettled = {
                    settled.set(it)
                    settles.incrementAndGet()
                },
            )
        }
        composeRule.waitForIdle()

        val rootBounds = composeRule.onRoot().fetchSemanticsNode().boundsInRoot
        val startBounds = composeRule.onNodeWithContentDescription(tag).fetchSemanticsNode().boundsInRoot

        // No mainClock.advanceTimeBy() before checking: reduced motion must snap synchronously
        // on release instead of waiting for a fling/spring or landing animation.
        dragRoot(startBounds.center, Offset(rootBounds.right - 1f, rootBounds.bottom - 1f))

        assertNotNull("Reduced-motion drag must settle without waiting for animation", settled.get())
        assertEquals(1, settles.get())
        val position = settled.get()!!
        assertEquals(1f, position.x, 0.001f)
        assertEquals(1f, position.y, 0.001f)

        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        val afterDrag = composeRule.onNodeWithContentDescription(tag).fetchSemanticsNode().boundsInRoot
        assertTrue("settled right must stay inside root", afterDrag.right <= rootBounds.right + 0.5f)
        assertTrue("settled bottom must stay inside root", afterDrag.bottom <= rootBounds.bottom + 0.5f)
    }

    @Test
    fun dragFollowsFingerAcrossMultipleMoveEvents() {
        composeRule.mainClock.autoAdvance = false
        val sprite = testSprite()
        val settled = AtomicReference<MascotPoint?>(null)

        composeRule.setContent {
            MascotOverlay(
                sprite = sprite,
                contentDescription = tag,
                size = 80.dp,
                reducedMotion = true,
                initialPositionNormalized = MascotPoint(0.5f, 0.5f),
                onSettled = { settled.set(it) },
            )
        }
        composeRule.waitForIdle()

        val rootBounds = composeRule.onRoot().fetchSemanticsNode().boundsInRoot
        val startBounds = composeRule.onNodeWithContentDescription(tag).fetchSemanticsNode().boundsInRoot
        val distance = rootBounds.width * 0.3f
        dragRoot(
            start = startBounds.center,
            end = Offset(startBounds.center.x + distance, startBounds.center.y),
            steps = 12,
        )
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()

        val position = settled.get()
        assertNotNull("Drag must settle after moving with the finger", position)
        assertTrue(
            "Dragging right by 30% of the root must move the mascot substantially, got $position",
            position!!.x > 0.65f,
        )
        assertEquals(0.5f, position.y, 0.01f)
    }

    @Test
    fun outsideHitboxTouchesPassThroughToUnderlyingContent() {
        val sprite = testSprite()
        val backgroundClicks = AtomicInteger(0)
        val opens = AtomicInteger(0)

        composeRule.setContent {
            Box(Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("background")
                        .clickable { backgroundClicks.incrementAndGet() },
                )
                MascotOverlay(
                    sprite = sprite,
                    contentDescription = tag,
                    size = 80.dp,
                    reducedMotion = true,
                    initialPositionNormalized = MascotPoint(1f, 1f),
                    onOpen = { opens.incrementAndGet() },
                )
            }
        }
        composeRule.waitForIdle()

        // A touch far from the sprite must reach the content underneath.
        composeRule.onRoot().performTouchInput {
            down(Offset(5f, 5f))
            moveTo(Offset(5f, 5f))
            up()
        }
        composeRule.waitForIdle()
        assertEquals(1, backgroundClicks.get())
        assertEquals(0, opens.get())

        // A touch on the sprite hitbox must be consumed by the mascot, not the background.
        val hitBounds = composeRule.onNodeWithContentDescription(tag).fetchSemanticsNode().boundsInRoot
        composeRule.onRoot().performTouchInput {
            down(hitBounds.center)
            moveTo(hitBounds.center)
            up()
        }
        composeRule.waitUntil(timeoutMillis = 2_000L) { opens.get() == 1 }
        assertEquals(1, opens.get())
        assertEquals(1, backgroundClicks.get())
    }

    @Test
    fun nullSpriteRendersNoHitboxAndInterceptsNothing() {
        val backgroundClicks = AtomicInteger(0)
        val opens = AtomicInteger(0)
        val pets = AtomicInteger(0)
        val menus = AtomicInteger(0)
        val settled = AtomicReference<MascotPoint?>(null)

        composeRule.setContent {
            Box(Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("background")
                        .clickable { backgroundClicks.incrementAndGet() },
                )
                MascotOverlay(
                    sprite = null,
                    contentDescription = tag,
                    reducedMotion = true,
                    onSettled = { settled.set(it) },
                    onOpen = { opens.incrementAndGet() },
                    onPet = { pets.incrementAndGet() },
                    onMenu = { menus.incrementAndGet() },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription(tag).assertDoesNotExist()

        composeRule.onNodeWithTag("background").performTouchInput {
            down(center)
            moveTo(center)
            up()
        }
        composeRule.waitForIdle()

        assertEquals(1, backgroundClicks.get())
        assertEquals(0, opens.get())
        assertEquals(0, pets.get())
        assertEquals(0, menus.get())
        assertNull(settled.get())
    }
}
