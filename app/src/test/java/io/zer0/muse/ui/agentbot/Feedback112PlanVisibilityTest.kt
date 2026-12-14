package io.zer0.muse.ui.agentbot

import io.zer0.common.AppJson
import io.zer0.muse.data.agentbot.AgentBotProjection
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.BotCardKind
import io.zer0.muse.data.agentbot.BotCardStatus
import io.zer0.muse.data.agentbot.BotTaskPlanRecord
import io.zer0.muse.ui.taskcard.AgentPlan
import io.zer0.muse.ui.taskcard.AgentPlanStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Feedback112PlanVisibilityTest {
    @Test
    fun closedPlanHidesBeforeRoomRespondsAndStaysHiddenThroughProgressUpdates() {
        val navigation = BotPlanBarNavigation()
        var closeResult: (Boolean) -> Unit = {}
        navigation.changePlanVisibility("first", false) { closeResult = it }

        assertFalse(navigation.planIsOpen("first", persisted = true))
        assertTrue(navigation.planIsOpen("second", persisted = true))
        closeResult(true)
        navigation.reconcilePlanVisibility(mapOf("first" to true, "second" to true))
        assertFalse(navigation.planIsOpen("first", persisted = true))

        navigation.reconcilePlanVisibility(mapOf("first" to false, "second" to true))
        assertFalse(navigation.planIsOpen("first", persisted = false))
        assertTrue(navigation.planIsOpen("first", persisted = true))
    }

    @Test
    fun undoWinsOverTheEarlierCloseResultAndFailedWritesFallBackToStorage() {
        val navigation = BotPlanBarNavigation()
        var closeResult: (Boolean) -> Unit = {}
        var undoResult: (Boolean) -> Unit = {}
        navigation.changePlanVisibility("first", false) { closeResult = it }
        navigation.changePlanVisibility("first", true) { undoResult = it }

        closeResult(true)
        navigation.reconcilePlanVisibility(mapOf("first" to false))
        assertTrue(navigation.planIsOpen("first", persisted = false))
        undoResult(false)
        assertFalse(navigation.planIsOpen("first", persisted = false))
    }

    @Test
    fun aFailedHideRestoresThePersistedVisibilityOfThatPlan() {
        val navigation = BotPlanBarNavigation()
        var writeResult: (Boolean) -> Unit = {}
        navigation.changePlanVisibility("first", false) { writeResult = it }

        assertFalse(navigation.planIsOpen("first", persisted = true))
        assertTrue(navigation.planIsOpen("second", persisted = true))
        writeResult(false)

        assertTrue(navigation.planIsOpen("first", persisted = true))
        assertTrue(navigation.planIsOpen("second", persisted = true))
    }

    @Test
    fun contextRestartKeepsOldPlansOnlyInHistoryAndNewPlanOpensNormally() {
        val projection = AgentBotProjection(
            assistantId = "bot",
            sessionId = "session",
            contextRestartSequence = 40,
            cards = listOf(
                card("old-open", 0, 1),
                card("old-closed", 0, 2, BotCardStatus.RESOLVED),
                card("new-open", 40, 3),
            ),
        )
        val current = projection.taskPlans()
        assertEquals(listOf("new-open"), current.map { it.cardId })
        assertTrue(current.single().open)
        val history = projection.taskPlans(includeHistory = true)
        assertEquals(listOf("new-open", "old-closed", "old-open"), history.map { it.cardId })
        assertTrue(history.drop(1).none { it.open || it.inContext })
    }

    private fun card(
        id: String,
        context: Long,
        createdAt: Long,
        status: String = BotCardStatus.ACTIVE,
    ): AgentBotUiState.MessageCardUi {
        val plan = AgentPlan(id, id, listOf(AgentPlanStep("step", "Check")), "session", createdAt)
        return AgentBotUiState.MessageCardUi(
            id, "source", "", BotCardKind.TASK_PLAN, id, "",
            status = status,
            payloadJson = AppJson.encodeToString(BotTaskPlanRecord.serializer(), BotTaskPlanRecord(context, plan)),
        )
    }
}
