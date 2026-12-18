package io.zer0.muse.data.agentbot

import io.zer0.muse.tools.BotLiveBrowserPermission
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BotLiveWebControlTest {
    private val bound = BotLiveBinding("task", "bot", "chat", "request", "old-run", 2, "space", 1L)
    private val initial = BotLivePermit(bound, controlSequence = 4, stateVersion = 8, fenceToken = 11)

    @Test
    fun manualControlRetainsOnlyThePageAndRebindsOnlyAfterMatchingReturn() {
        val automatic = BotLiveWebControl.Automatic(initial)
        val waitingTakeover = snapshot(BotLivePhase.RUNNING, 9, 5, 4)
        val stopped = requireNotNull(automatic.observe(waitingTakeover))
        assertEquals(BotLiveWebControl.Stopping(initial), stopped)
        assertFalse(stopped.allows(BotLiveBrowserPermission.AUTOMATE))
        val taking = stopped.prepare(claim(BotLiveCommandKind.TAKEOVER, 5, "ui:take"), waitingTakeover)
        val user = snapshot(BotLivePhase.USER_CONTROL, 10, 5, 5)
        val human = requireNotNull(taking?.observe(user) as? BotLiveWebControl.Human)
        assertTrue(human.allows(BotLiveBrowserPermission.HAND_BACK))
        assertFalse(human.allows(BotLiveBrowserPermission.AUTOMATE))

        val pendingReturn = snapshot(BotLivePhase.USER_CONTROL, 11, 6, 5)
        val returningClaim = claim(BotLiveCommandKind.RETURN, 6, "ui:verified-return")
        assertNull(human.prepare(returningClaim, pendingReturn))
        val verified = BotLiveWebControl.Verified(human, "verified-return", pageGeneration = 16)
        assertNull(verified.prepare(claim(BotLiveCommandKind.RETURN, 6, "ui:other-return"), pendingReturn))
        val returning = requireNotNull(verified.prepare(returningClaim, pendingReturn))
        assertFalse(returning.allows(BotLiveBrowserPermission.AUTOMATE))

        val queued = snapshot(BotLivePhase.QUEUED, 12, 6, 6)
        assertEquals(returning, returning.observe(queued))
        assertFalse(returning.canRebind(initial, queued))
        val nextRun = bound.copy(runId = "new-run")
        val running = snapshot(BotLivePhase.RUNNING, 13, 6, 6, nextRun)
        val newPermit = BotLivePermit(nextRun, controlSequence = 6, stateVersion = 13, fenceToken = 12)
        assertTrue(returning.canRebind(newPermit, running))
        assertFalse(returning.canRebind(initial, running))
        assertNull(returning.observe(running.copy(binding = nextRun.copy(spaceId = "different-space"))))
        assertNull(returning.observe(running.copy(revoked = true)))
    }

    @Test
    fun extraControlAndUnverifiedQueuedRunsLoseTheOriginalGrant() {
        val human = BotLiveWebControl.Human(bound, version = 10, sequence = 5)
        val user = snapshot(BotLivePhase.USER_CONTROL, 10, 5, 5)
        assertEquals(human, human.observe(user))
        val pending = user.copy(controlSequence = 6, stateVersion = 11)
        val held = requireNotNull(human.observe(pending))
        assertFalse(held.allows(BotLiveBrowserPermission.TAKE_OVER))
        assertNull(held.prepare(claim(BotLiveCommandKind.RETURN, 6, "message:unverified"), pending))
        assertEquals(BotLiveWebControl.Human(bound, 12, 6), held.observe(pending.copy(stateVersion = 12, appliedSequence = 6)))
        assertNull(human.observe(snapshot(BotLivePhase.QUEUED, 11, 6, 6)))
        assertNull(human.observe(user.copy(binding = bound.copy(generation = 2))))
    }

    private fun claim(kind: BotLiveCommandKind, sequence: Long, id: String) = BotLiveCommandClaim(
        bound,
        BotLiveCommand(
            bound.taskId, sequence, kind, id, sourceMessageId = null, inputRevision = null,
            status = BotLiveCommandStatus.CLAIMED, claimToken = "claim", receivedAt = 1, settledAt = null,
        ),
    )

    private fun snapshot(phase: BotLivePhase, version: Long, received: Long, applied: Long, binding: BotLiveBinding = bound) = BotLiveState(
        binding = binding, requestRevision = 1, processId = "process", phase = phase, stateVersion = version,
        controlSequence = received, appliedSequence = applied, lastInputSequence = 1, confirmedSteps = 0,
        lastConfirmedStepId = null, unresolvedActions = 0, revoked = false, eventSequence = 0,
        lastProgressSequence = 0, reviewStateVersion = null, updatedAt = 0,
    )
}
