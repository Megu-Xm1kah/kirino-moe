package ai.antigem.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class StudioFeedScrollTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var list: LazyListState

    private fun showFeed(interactive: Boolean) {
        compose.setContent {
            list = rememberLazyListState(initialFirstVisibleItemIndex = 50)
            Box(Modifier.size(180.dp)) {
                LazyColumn(Modifier.matchParentSize(), state = list, reverseLayout = false) {
                    items(100) { Spacer(Modifier.height(32.dp)) }
                }
                Box(Modifier.matchParentSize().testTag("overlay").studioFeedScroll(list, interactive))
            }
        }
    }

    @Test
    fun swipeUpAdvancesAndSwipeDownReturnsTowardOlderRows() {
        showFeed(interactive = true)
        val overlay = compose.onNodeWithTag("overlay")
        overlay.performTouchInput { swipeUp() }
        val advanced = compose.runOnIdle { list.firstVisibleItemIndex }
        assertTrue(advanced > 50)
        overlay.performTouchInput { swipeDown() }
        compose.runOnIdle { assertTrue(list.firstVisibleItemIndex < advanced) }
    }

    @Test
    fun inactiveOverlayBlocksUnderlyingList() {
        showFeed(interactive = false)
        compose.onNodeWithTag("overlay").performTouchInput { swipeUp() }
        compose.runOnIdle {
            assertEquals(50, list.firstVisibleItemIndex)
            assertEquals(0, list.firstVisibleItemScrollOffset)
        }
    }
}
