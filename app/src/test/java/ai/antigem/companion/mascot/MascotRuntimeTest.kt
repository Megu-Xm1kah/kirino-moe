package ai.antigem.companion.mascot

import ai.antigem.domain.model.ChatActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MascotRuntimeTest {
    @Test
    fun chatActivityMapping() {
        assertEquals(MascotStates.IDLE, map(ChatActivity.IDLE).ongoing)
        assertEquals(MascotStates.THINKING, map(ChatActivity.STREAMING).ongoing)
        assertEquals(MascotStates.APPROVAL, map(ChatActivity.WAITING_APPROVAL).ongoing)
        assertEquals(MascotStates.WAITING, map(ChatActivity.WAITING_QUESTION).ongoing)
    }

    @Test
    fun pendingApprovalsHaveHighestPriority() {
        for (activity in ChatActivity.entries) {
            assertEquals(
                "pending approval should win over $activity",
                MascotStates.APPROVAL,
                map(
                    chatActivity = activity,
                    pendingApprovals = 1,
                    backgroundActive = true,
                    toolRunning = true,
                ).ongoing,
            )
        }
    }

    @Test
    fun waitingForApprovalWinsOverQuestionAndWorking() {
        assertEquals(
            MascotStates.APPROVAL,
            map(
                chatActivity = ChatActivity.WAITING_APPROVAL,
                pendingApprovals = 0,
                backgroundActive = true,
                toolRunning = true,
            ).ongoing,
        )
    }

    @Test
    fun waitingForQuestionWinsOverWorkingAndThinking() {
        assertEquals(
            MascotStates.WAITING,
            map(
                chatActivity = ChatActivity.WAITING_QUESTION,
                pendingApprovals = 0,
                backgroundActive = true,
                toolRunning = true,
            ).ongoing,
        )
        assertEquals(
            MascotStates.WAITING,
            map(
                chatActivity = ChatActivity.WAITING_QUESTION,
                pendingApprovals = 0,
                backgroundActive = false,
                toolRunning = false,
            ).ongoing,
        )
    }

    @Test
    fun toolRunningMapsToWorkingOverStreaming() {
        assertEquals(
            MascotStates.WORKING,
            map(
                chatActivity = ChatActivity.STREAMING,
                toolRunning = true,
            ).ongoing,
        )
        assertEquals(
            MascotStates.WORKING,
            map(
                chatActivity = ChatActivity.IDLE,
                toolRunning = true,
            ).ongoing,
        )
    }

    @Test
    fun backgroundActiveMapsToWorkingOverStreamingAndIdle() {
        assertEquals(
            MascotStates.WORKING,
            map(
                chatActivity = ChatActivity.IDLE,
                backgroundActive = true,
            ).ongoing,
        )
        assertEquals(
            MascotStates.WORKING,
            map(
                chatActivity = ChatActivity.STREAMING,
                backgroundActive = true,
            ).ongoing,
        )
    }

    @Test
    fun streamingWithoutWorkSignalsMapsToThinking() {
        assertEquals(
            MascotStates.THINKING,
            map(
                chatActivity = ChatActivity.STREAMING,
                pendingApprovals = 0,
                backgroundActive = false,
                toolRunning = false,
            ).ongoing,
        )
    }

    @Test
    fun zeroOrNegativePendingApprovalsDoNotTriggerApproval() {
        for (count in listOf(0, -1, Int.MIN_VALUE)) {
            val result = map(
                chatActivity = ChatActivity.STREAMING,
                pendingApprovals = count,
            )
            assertEquals(MascotStates.THINKING, result.ongoing)
        }
    }

    @Test
    fun noOutcomeEventIsEverInferredFromSignals() {
        val activities = listOf(true, false)
        for (chatActivity in ChatActivity.entries) {
            for (pending in listOf(0, 1, 3)) {
                for (background in activities) {
                    for (tool in activities) {
                        val result = map(
                            chatActivity = chatActivity,
                            pendingApprovals = pending,
                            backgroundActive = background,
                            toolRunning = tool,
                        )
                        assertNull(
                            "no success/error should be inferred for $chatActivity/$pending/$background/$tool",
                            result.event,
                        )
                    }
                }
            }
        }
    }

    @Test
    fun explicitOutcomeIsTheOnlySourceOfOneShotEvents() {
        val success = MascotEvent(1L, MascotStates.SUCCESS)
        val error = MascotEvent(2L, MascotStates.ERROR)

        val withSuccess = map(ChatActivity.STREAMING, explicitOutcome = success)
        assertEquals(MascotStates.THINKING, withSuccess.ongoing)
        assertEquals(success, withSuccess.event)

        val withError = map(ChatActivity.IDLE, explicitOutcome = error)
        assertEquals(MascotStates.IDLE, withError.ongoing)
        assertEquals(error, withError.event)

        val withoutOutcome = map(ChatActivity.IDLE)
        assertNull(withoutOutcome.event)
    }

    @Test
    fun sequenceOfStateChangesNeverCreatesEvents() {
        val sequence = listOf(
            ChatActivity.IDLE,
            ChatActivity.STREAMING,
            ChatActivity.WAITING_APPROVAL,
            ChatActivity.STREAMING,
            ChatActivity.WAITING_QUESTION,
            ChatActivity.STREAMING,
            ChatActivity.IDLE,
        )
        for (activity in sequence) {
            val mapped = map(chatActivity = activity)
            assertNull("${activity.name} must not emit an outcome event", mapped.event)
        }
    }

    private fun map(
        chatActivity: ChatActivity,
        pendingApprovals: Int = 0,
        backgroundActive: Boolean = false,
        toolRunning: Boolean = false,
        explicitOutcome: MascotEvent? = null,
    ): MascotActivity = MascotRuntime.map(
        chatActivity = chatActivity,
        pendingApprovals = pendingApprovals,
        backgroundActive = backgroundActive,
        toolRunning = toolRunning,
        explicitOutcome = explicitOutcome,
    )
}
