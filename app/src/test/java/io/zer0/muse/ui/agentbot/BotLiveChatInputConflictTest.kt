package io.zer0.muse.ui.agentbot

import io.zer0.muse.data.agentbot.BotLiveBinding
import io.zer0.muse.data.agentbot.BotLiveCommandKind
import io.zer0.muse.data.agentbot.BotLiveIntents
import io.zer0.muse.data.agentbot.BotLivePhase
import io.zer0.muse.data.agentbot.BotLiveState
import io.zer0.muse.data.agentbot.BotTaskEntity
import io.zer0.muse.data.agentbot.BotTaskStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BotLiveChatInputConflictTest {
    private val scope = BotLiveChatScope("bot-1", "session-1", "space-1", 7L)
    private val selectedTask = task("selected-1", "整理周报")
    private val namedTask = task("named-1", "整理月报")

    @Test
    fun conflictKeepsBothEligibleCandidatesAndWaitsForConfirmation() {
        val rows = listOf(row(selectedTask), row(namedTask))
        val input = parsedInput("暂停任务 #named-1", rows, selectedTask.taskId)

        assertTrue(input.intent.selectionConflict)
        assertTrue(input.intent.needsClarification)
        assertNull(input.intent.targetTaskId)
        assertEquals(listOf(selectedTask.taskId, namedTask.taskId), input.intent.candidates)
        assertNull(input.command)
        assertTrue(input.freezeBindings.isEmpty())
        assertEquals(listOf(selectedTask.taskId, namedTask.taskId), input.conflictBindings.map { it.taskId })
    }

    @Test
    fun selectionConflictLeavesBothTasksRunningWhenTheChoiceIsCancelled() {
        val rows = listOf(row(selectedTask), row(namedTask))
        val input = parsedInput("取消任务 #named-1", rows, selectedTask.taskId)

        assertTrue(input.intent.selectionConflict)
        assertNull(input.command)
        assertTrue(input.freezeBindings.isEmpty())
        assertEquals(listOf(BotLivePhase.RUNNING, BotLivePhase.RUNNING), rows.map { it.state.phase })
    }

    @Test
    fun ambiguousReferenceWithoutSelectionStillFreezesBothCandidates() {
        val rows = listOf(row(selectedTask), row(namedTask))
        val input = parsedInput("暂停任务", rows, null)

        assertFalse(input.intent.selectionConflict)
        assertTrue(input.intent.needsClarification)
        assertNull(input.command)
        assertEquals(listOf(selectedTask.taskId, namedTask.taskId), input.freezeBindings.map { it.taskId })
    }

    @Test
    fun staleOrCancelledCandidatesAreExcludedFromFreezeAndCommand() {
        val activeIntent = BotLiveIntents.parse(
            "暂停任务 #named-1",
            listOf(selectedTask, namedTask),
            selectedTask.taskId,
        )
        val staleRows = listOf(
            row(selectedTask),
            row(namedTask, phase = BotLivePhase.FINISHED, status = BotTaskStatus.CANCELLED),
        )
        val stale = BotLiveChatInput(
            scope, "暂停任务 #named-1", staleRows, activeIntent, selectedTaskId = selectedTask.taskId,
        )
        assertEquals(listOf(selectedTask.taskId, namedTask.taskId), activeIntent.candidates)
        assertNull(stale.command)
        assertTrue(stale.freezeBindings.isEmpty())
        assertTrue(stale.conflictBindings.isEmpty())

        val agreed = BotLiveIntents.parse("暂停任务 #selected-1", listOf(selectedTask, namedTask), selectedTask.taskId)
        val staleTargetRows = listOf(
            row(selectedTask, phase = BotLivePhase.FINISHED, status = BotTaskStatus.CANCELLED),
            row(namedTask),
        )
        val staleTarget = BotLiveChatInput(
            scope, "暂停任务 #selected-1", staleTargetRows, agreed, selectedTaskId = selectedTask.taskId,
        )
        assertNull(staleTarget.command)

        val inconsistent = agreed.copy(
            targetTaskId = selectedTask.taskId,
            candidates = listOf(selectedTask.taskId, namedTask.taskId),
        )
        val mixed = BotLiveChatInput(
            scope, "暂停任务 #selected-1", listOf(row(selectedTask), row(namedTask)), inconsistent,
        )
        assertNull(mixed.command)
    }

    @Test
    fun agreedCommandTargetsOnlyTheSelectedTask() {
        val rows = listOf(row(selectedTask), row(namedTask))
        val agreed = parsedInput("暂停任务 #selected-1", rows, selectedTask.taskId)

        assertEquals(selectedTask.taskId, agreed.intent.targetTaskId)
        assertFalse(agreed.intent.needsClarification)
        assertEquals(selectedTask.taskId, agreed.command?.binding?.taskId)
        assertEquals(BotLiveCommandKind.PAUSE, agreed.command?.kind)
        assertTrue(agreed.freezeBindings.isEmpty())
    }

    private fun parsedInput(text: String, rows: List<BotLiveRow>, selectedTaskId: String?): BotLiveChatInput {
        val intent = BotLiveIntents.parse(text, rows.map { it.task }, selectedTaskId)
        return BotLiveChatInput(scope, text, rows, intent, selectedTaskId = selectedTaskId)
    }

    private fun task(taskId: String, goal: String): BotTaskEntity =
        BotTaskEntity(taskId = taskId, goal = goal, status = BotTaskStatus.RUNNING)

    private fun row(
        task: BotTaskEntity,
        phase: BotLivePhase = BotLivePhase.RUNNING,
        status: String = task.status,
        revoked: Boolean = false,
    ): BotLiveRow {
        val binding = BotLiveBinding(
            taskId = task.taskId,
            botId = scope.botId,
            originSessionId = scope.sessionId,
            requestMessageId = "request-${task.taskId}",
            runId = "run-${task.taskId}",
            revision = 1,
            spaceId = scope.spaceId,
            generation = scope.generation,
        )
        return BotLiveRow(
            task.copy(status = status),
            BotLiveState(
                binding = binding,
                requestRevision = 1,
                processId = "process-${task.taskId}",
                phase = phase,
                stateVersion = 1,
                controlSequence = 0,
                appliedSequence = 0,
                lastInputSequence = 1,
                confirmedSteps = 0,
                lastConfirmedStepId = null,
                unresolvedActions = 0,
                revoked = revoked,
                eventSequence = 0,
                lastProgressSequence = 0,
                reviewStateVersion = null,
                updatedAt = 1,
            ),
        )
    }
}
