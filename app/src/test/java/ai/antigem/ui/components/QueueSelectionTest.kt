package ai.antigem.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class QueueSelectionTest {
    private val openCallbacks = QueueSelection("temp", showCallbacks = true, expanded = true)

    @Test fun firstMessageDoesNotStealCallbackFocus() {
        val before = openCallbacks.reconcile("temp", emptyMap(), 0, 1)
        assertEquals(openCallbacks, before.reconcile("temp", emptyMap(), 1, 1))
    }

    @Test fun promotionPreservesExpansionAndSelection() {
        val promoted = openCallbacks.reconcile("real", mapOf("temp" to "real"), 1, 2)
        assertEquals(openCallbacks.copy(receiver = "real"), promoted)
        assertEquals(promoted, promoted.reconcile("real", emptyMap(), 1, 2))
    }

    @Test fun switchingChatsCollapsesAndChoosesAvailableTab() {
        assertEquals(QueueSelection("other"), openCallbacks.reconcile("other", emptyMap(), 1, 1))
        assertEquals(QueueSelection("other", true), openCallbacks.reconcile("other", emptyMap(), 0, 1))
    }

    @Test fun onlyDrainingSelectedTabChangesSelection() {
        val messages = openCallbacks.copy(showCallbacks = false)
        assertEquals(messages, openCallbacks.reconcile("temp", emptyMap(), 1, 0))
        assertEquals(messages, messages.reconcile("temp", emptyMap(), 1, 1))
        assertEquals(openCallbacks, messages.reconcile("temp", emptyMap(), 0, 1))
        assertEquals(QueueSelection("temp"), messages.reconcile("temp", emptyMap(), 0, 0))
    }
}
