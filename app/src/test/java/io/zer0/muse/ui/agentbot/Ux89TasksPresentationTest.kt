package io.zer0.muse.ui.agentbot

import io.zer0.muse.R
import io.zer0.muse.data.agentbot.BotLiveActionKind
import io.zer0.muse.data.agentbot.BotLiveActionReceipt
import io.zer0.muse.data.agentbot.BotLiveActionStatus
import io.zer0.muse.data.agentbot.BotLiveBinding
import io.zer0.muse.data.agentbot.BotLiveCommand
import io.zer0.muse.data.agentbot.BotLiveCommandKind
import io.zer0.muse.data.agentbot.BotLiveCommandStatus
import io.zer0.muse.data.agentbot.BotLivePhase
import io.zer0.muse.data.agentbot.BotLiveState
import io.zer0.muse.data.agentbot.BotTaskEntity
import io.zer0.muse.data.agentbot.BotTaskStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Ux89TasksPresentationTest {
    @Test
    fun distinguishesPauseRequestFromAppliedPause() {
        val running = ux89TaskFixture()
        val pending = running.copy(state = running.state.copy(controlSequence = 1))
        val command = command(BotLiveCommandKind.PAUSE, BotLiveCommandStatus.RECEIVED)
        assertEquals(BotLiveCommandKind.PAUSE, running.primaryControl(true))
        assertEquals(R.string.ux89_tasks_pausing, pending.statusLabel(true, command))
        assertEquals(R.string.bot_live_panel_pending, pending.statusLabel(true, command.copy(sequence = 2)))
        assertNull(pending.primaryControl(true))

        val stopped = pending.copy(state = pending.state.copy(phase = BotLivePhase.PAUSED, appliedSequence = 1))
        assertEquals(R.string.bot_live_panel_paused, stopped.statusLabel(true, command))
        assertEquals(BotLiveCommandKind.RESUME, stopped.primaryControl(true))
    }

    @Test
    fun retainsKnownFreezeWhenThePanelDoesNotHaveAChoice() {
        val running = ux89TaskFixture()
        val queued = running.copy(state = running.state.copy(controlSequence = 1, lastInputSequence = 2))
        val freeze = command(BotLiveCommandKind.FREEZE, BotLiveCommandStatus.CLAIMED)
        assertEquals(R.string.ux89_tasks_holding, queued.statusLabel(true, freeze))

        val state = queued.state.copy(phase = BotLivePhase.NEEDS_CONFIRMATION, appliedSequence = 1)
        val held = queued.copy(state = state)
        val applied = freeze.copy(status = BotLiveCommandStatus.APPLIED)
        assertEquals(R.string.ux89_tasks_held, held.statusLabel(true, applied))
        assertEquals(R.string.ux89_tasks_resume_without_change, held.controlLabel(BotLiveCommandKind.RESUME, applied))
        assertNull(held.copy(state = state.copy(unresolvedActions = 1)).primaryControl(true))
        assertNull(held.primaryControl(false))
    }

    @Test
    fun unrelatedAndUnappliedCommandsCannotClaimAFreeze() {
        val row = ux89TaskFixture()
        val parked = row.copy(
            state = row.state.copy(
                phase = BotLivePhase.NEEDS_CONFIRMATION,
                controlSequence = 1,
                appliedSequence = 1,
                lastInputSequence = 2,
            ),
        )
        val freeze = command(BotLiveCommandKind.FREEZE, BotLiveCommandStatus.APPLIED)
        for (other in listOf(
            freeze.copy(inputRevision = 1),
            freeze.copy(taskId = "other"),
            freeze.copy(status = BotLiveCommandStatus.NEEDS_CONFIRMATION),
            freeze.copy(kind = BotLiveCommandKind.AMEND),
        )) {
            assertEquals(R.string.bot_live_panel_needs_confirmation, parked.statusLabel(true, other))
            assertEquals(R.string.bot_live_panel_resume, parked.controlLabel(BotLiveCommandKind.RESUME, other))
        }
    }

    @Test
    fun endedCancelledAndRevokedRemainDistinctWithAnUnresolvedReceipt() {
        val running = ux89TaskFixture()
        val cancelled = running.copy(
            task = running.task.copy(status = BotTaskStatus.CANCELLED),
            state = running.state.copy(phase = BotLivePhase.CANCELLED, unresolvedActions = 1),
        )
        val completed = cancelled.copy(
            task = running.task.copy(status = BotTaskStatus.SUCCEEDED),
            state = cancelled.state.copy(phase = BotLivePhase.FINISHED),
        )
        val revoked = cancelled.copy(state = cancelled.state.copy(revoked = true))
        assertEquals(R.string.bot_live_panel_cancelled, cancelled.statusLabel(true))
        assertEquals(R.string.bot_live_panel_ended, completed.statusLabel(true))
        assertEquals(R.string.bot_live_panel_revoked, revoked.statusLabel(true))
        for (closed in listOf(cancelled, completed, revoked)) {
            assertFalse(closed.acceptsInterjection())
            assertFalse(closed.ux89CanShowWork())
            assertNull(closed.primaryControl(true))
        }
    }

    @Test
    fun onlyActiveAndSuccessfulTaskWithLiveAccessCanOfferWorkTools() {
        val running = ux89TaskFixture()
        assertTrue(running.ux89CanShowWork())
        assertFalse(running.copy(state = running.state.copy(phase = BotLivePhase.PAUSED)).ux89CanShowWork())
        assertFalse(running.copy(state = running.state.copy(controlSequence = 1)).ux89CanShowWork())
        assertFalse(running.copy(task = running.task.copy(status = BotTaskStatus.CANCEL_REQUESTED)).ux89CanShowWork())
        val done = running.copy(
            task = running.task.copy(status = BotTaskStatus.SUCCEEDED),
            state = running.state.copy(phase = BotLivePhase.FINISHED),
        )
        assertTrue(done.ux89CanShowWork())
        assertFalse(done.copy(task = done.task.copy(status = BotTaskStatus.FAILED)).ux89CanShowWork())
    }

    @Test
    fun pendingDownloadMustMatchEveryCurrentLedgerFence() {
        val running = ux89TaskFixture()
        val approval = approval()
        assertTrue(running.ux89MatchesPendingDownload(approval, now = 99))
        val stale = listOf(
            approval.copy(taskId = "other"), approval.copy(runId = "old"), approval.copy(generation = 0),
            approval.copy(revision = 2), approval.copy(processId = "old"), approval.copy(stateVersion = 0),
            approval.copy(controlSequence = 1), approval.copy(kind = BotLiveActionKind.SEND),
            approval.copy(status = BotLiveActionStatus.SENT), approval.copy(status = BotLiveActionStatus.APPROVED),
        )
        for (receipt in stale) assertFalse(running.ux89MatchesPendingDownload(receipt, now = 99))
        assertFalse(running.ux89MatchesPendingDownload(approval, now = 100))
        assertFalse(running.copy(state = running.state.copy(revoked = true)).ux89MatchesPendingDownload(approval, now = 99))
        assertFalse(running.copy(state = running.state.copy(unresolvedActions = 1)).ux89MatchesPendingDownload(approval, now = 99))
        assertFalse(running.copy(state = running.state.copy(phase = BotLivePhase.FINISHED)).ux89MatchesPendingDownload(approval, now = 99))
    }

    @Test
    fun equalDisplayedTimesAndMissingTimesGetStableDisambiguators() {
        val first = ux89TaskFixture("b", 1_855)
        val second = ux89TaskFixture("a", 1_697)
        val later = ux89TaskFixture("c", 2_000)
        val unknown = ux89TaskFixture("d", 0)
        val rows = listOf(first, second, later, unknown)
        assertEquals(2, ux89TaskDuplicateOrdinal(rows, first))
        assertEquals(1, ux89TaskDuplicateOrdinal(rows, second))
        assertNull(ux89TaskDuplicateOrdinal(rows, later))
        assertEquals(1, ux89TaskDuplicateOrdinal(rows, unknown))
    }

    private fun command(kind: BotLiveCommandKind, status: BotLiveCommandStatus) = BotLiveCommand(
        "task", 1, kind, "source", "change", 2, status, null, 1, null,
    )

    private fun approval() = BotLiveActionReceipt(
        "task", "action", BotLiveActionKind.DOWNLOAD, "digest", "run", 1, 1, "process", 0, 1,
        BotLiveActionStatus.PREPARED, "confirmation", null, 100, 1,
    )
}

private fun ux89TaskFixture(id: String = "task", createdAt: Long = 0, title: String = "Collect the test report"): BotLiveRow {
    val binding = BotLiveBinding(id, "bot", "session", "message-$id", "run", 1, "default", 1)
    val task = BotTaskEntity(
        taskId = id,
        botId = binding.botId,
        originSessionId = binding.originSessionId,
        requestMessageId = binding.requestMessageId,
        goal = title,
        status = BotTaskStatus.RUNNING,
        nativeLive = true,
        createdAt = createdAt,
    )
    return BotLiveRow(
        task,
        BotLiveState(
            binding = binding, requestRevision = 1, processId = "process", phase = BotLivePhase.RUNNING,
            stateVersion = 1, controlSequence = 0, appliedSequence = 0, lastInputSequence = 0, confirmedSteps = 0,
            lastConfirmedStepId = null, unresolvedActions = 0, revoked = false, eventSequence = 0,
            lastProgressSequence = 0, reviewStateVersion = null, updatedAt = 0,
        ),
    )
}
