package ai.antigem.ui.chat

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PromptJumpHoldTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun latestPromptStaysHeldUntilOversizedThoughtReachesItsEnd() {
        lateinit var list: LazyListState
        lateinit var scope: CoroutineScope
        compose.setContent {
            list = rememberLazyListState()
            scope = rememberCoroutineScope()
            LazyColumn(Modifier.height(160.dp), state = list) {
                item { Spacer(Modifier.height(160.dp)) }
                item { Spacer(Modifier.height(40.dp)) } // latest prompt
                item { Spacer(Modifier.height(640.dp)) } // thought
                item { Spacer(Modifier.height(32.dp)) } // working row
            }
        }
        compose.runOnIdle { scope.launch { jumpToPrompt(list, 1) } }
        compose.mainClock.advanceTimeBy(80)
        compose.runOnIdle {
            assertTrue(list.layoutInfo.visibleItemsInfo.last().index == 2)
            assertTrue(list.canScrollForward)
            assertTrue(PromptJumpHold.holds(list))
            scope.launch { list.scrollToItem(3) }
        }
        compose.waitUntil { !PromptJumpHold.holds(list) }
        compose.runOnIdle { assertFalse(list.canScrollForward) }
    }
}
