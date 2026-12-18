package io.zer0.muse.data.agentbot

import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.acceptsReceiptAnchor
import io.zer0.muse.tools.DelegationOrigin
import io.zer0.muse.ui.agentbot.HanaGoalExecutionState
import io.zer0.muse.ui.agentbot.goalPlanAdmissionAllowed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageHandoffOriginTest {
    private val row = MessageEntity(
        "legacy:message", "source", "USER", "same text", createdAt = 100, seq = 2, commitSeq = 3,
        variantGroupId = "root", variantIndex = 0, variantCount = 2, parentMessageId = "parent",
    )
    private val origin = MessageHandoffOrigin("author", "source", row.id, row.handoffVersion(), "worker", "work", "space", "materials")

    @Test
    fun sameWordsAreNotAnIdentityAndTheSameSourceIsStable() {
        assertEquals(origin.requestId, origin.copy().requestId)
        assertTrue(isHandoffRequest(origin.requestId))
        val identities = listOf(
            origin, origin.copy(sourceAssistantId = "a"), origin.copy(sourceSessionId = "s"),
            origin.copy(sourceMessageId = "id"), origin.copy(sourceVersion = "changed"),
            origin.copy(targetAssistantId = "b"), origin.copy(targetSessionId = "w"),
            origin.copy(spaceId = "new-space"), origin.copy(materialVersion = "updated"),
        )
        assertEquals(identities.size, identities.map { it.requestId }.distinct().size)
        assertEquals(identities.size, identities.map { it.taskKey }.distinct().size)
    }

    @Test
    fun retiredRowsAndChangedParentsCannotBeClaimed() {
        assertTrue(origin.matches(row, "author"))
        assertFalse(origin.matches(row, "someone else"))
        val changed = listOf(
            row.copy(id = "another"), row.copy(sessionId = "elsewhere"), row.copy(createdAt = 101),
            row.copy(superseded = true), row.copy(deletedAt = 10), row.copy(content = "different"),
            row.copy(variantIndex = 1), row.copy(variantGroupId = "new"), row.copy(parentMessageId = "other"),
            row.copy(parentGroupId = "other"), row.copy(seq = 4), row.copy(commitSeq = 5),
            row.copy(imageUrlsJson = "changed"), row.copy(attachmentsJson = "changed"),
        )
        changed.forEach { assertFalse(origin.matches(it, "author")) }
    }

    @Test
    fun restartRequiresBothTheRequestAndItsOriginalLedgerBinding() {
        val request = row.copy(id = origin.requestId, sessionId = "work", content = "proposal request")
        val record = StoredMessageHandoff(origin, request.handoffVersion())
        val event = BotEventEntity(
            eventId = origin.requestId,
            botId = "worker",
            originSessionId = "work",
            kind = BotEventKind.HANDOFF_REQUEST,
            payloadRef = record.encoded(),
            dedupeKey = origin.eventKey,
            consumedAt = 1,
        )
        assertEquals(record, StoredMessageHandoff.read(event))
        assertTrue(record.matchesRequest(request))
        assertFalse(record.matchesRequest(request.copy(superseded = true)))
        assertFalse(record.matchesRequest(request.copy(content = "proposal request with an identical prefix")))
        assertNull(StoredMessageHandoff.read(event.copy(botId = "different")))
        assertNull(StoredMessageHandoff.read(event.copy(originSessionId = "different")))
        assertNull(StoredMessageHandoff.read(event.copy(dedupeKey = "different")))
        assertNull(StoredMessageHandoff.read(event.copy(payloadRef = "{}")))
    }

    @Test
    fun missingOriginAndExecutionEpochFailClosedOnlyForHandoffPlans() {
        val snapshot = BotGoalPlanSourceSnapshot(
            proposalContentDigest = "proposal",
            requestMessageId = origin.requestId,
            requestContentDigest = "body",
            requestImageDigest = "images",
        )
        assertFalse(snapshot.isComplete())
        assertFalse(snapshot.copy(handoff = origin).isComplete())
        assertTrue(snapshot.copy(handoff = origin, executionEpoch = 2).isComplete())
        assertFalse(snapshot.copy(handoff = origin.copy(spaceId = "other"), executionEpoch = 2).isComplete())
        assertTrue(snapshot.copy(requestMessageId = "ordinary").isComplete())
    }

    @Test
    fun previewWaitsForOwnershipAndRejectsOldHandoffPermissionOnly() {
        val enabled = HanaGoalExecutionState(true, 4L)
        val disabled = HanaGoalExecutionState(false, 5L)
        assertFalse(goalPlanAdmissionAllowed(false, false, enabled))
        assertTrue(goalPlanAdmissionAllowed(true, false, disabled))
        assertTrue(goalPlanAdmissionAllowed(true, false, null))
        assertFalse(goalPlanAdmissionAllowed(true, true, null))
        assertFalse(goalPlanAdmissionAllowed(true, true, disabled))
        assertTrue(goalPlanAdmissionAllowed(true, true, enabled))
        assertTrue(goalPlanAdmissionAllowed(true, true, enabled, 4L))
        assertFalse(goalPlanAdmissionAllowed(true, true, enabled.copy(enabledEpoch = 6L), 4L))
    }

    @Test
    fun delayedReceiptRejectsOtherBranchSessionAndRetiredAnchor() {
        val input = DelegationOrigin(DelegationOrigin.Surface.CHAT, row.sessionId, "author", "turn", row.id, "run")
        assertTrue(input.acceptsReceiptAnchor(false, row))
        assertFalse(input.acceptsReceiptAnchor(true, row))
        assertFalse(input.acceptsReceiptAnchor(false, row.copy(superseded = true)))
        assertFalse(input.acceptsReceiptAnchor(false, row.copy(sessionId = "other")))
        assertFalse(input.copy(branchId = "other").acceptsReceiptAnchor(false, row))
        assertFalse(input.copy(surface = DelegationOrigin.Surface.GROUP).acceptsReceiptAnchor(false, row))
    }

    @Test
    fun taskDetailsRejectAnotherAttemptOrRestoredGeneration() {
        val task = BotTaskEntity(taskId = "task", botId = "worker", originSessionId = "work", status = BotTaskStatus.UNKNOWN)
        val run = TaskRunEntity(runId = "attempt", taskId = "task", taskRevision = task.revision)
        val destination = HandoffDestination(origin, "name", "proposal", task.taskId, task.revision, run.runId, task.status, 4L)
        assertTrue(destination.ownsAttempt(task, run, 4L))
        assertTrue(destination.ownsAttempt(task.copy(status = BotTaskStatus.CANCELLED), run, 4L))
        assertFalse(destination.ownsAttempt(task, run.copy(runId = "next"), 4L))
        assertFalse(destination.ownsAttempt(task.copy(revision = 2), run, 4L))
        assertFalse(destination.ownsAttempt(task.copy(botId = "other"), run, 4L))
        assertFalse(destination.ownsAttempt(task, run, 5L))
        assertFalse(destination.ownsAttempt(task, null, 4L))
    }

    @Test
    fun approvedResultBelongsToExactlyOneAttempt() {
        val task = BotTaskEntity(taskId = "task", botId = "worker", originSessionId = "work", status = BotTaskStatus.SUCCEEDED)
        val run = TaskRunEntity(runId = "run", taskId = task.taskId)
        val target = HandoffDestination(origin, "Worker", "plan", task.taskId, 1, run.runId, task.status, 3L)
        val approval = ReviewDecision(
            disposition = ReviewDisposition.ACCEPT,
            publicationAllowed = true,
            finalState = BotTaskStatus.SUCCEEDED,
            userVisibleSummary = "approved",
            publicationKey = PublicationService.publicationKeyFor(task.taskId, run.runId, 1),
            taskRevision = 1,
        )
        assertTrue(target.permitsResult(task, run, approval))
        assertFalse(target.permitsResult(task, run, approval.copy(publicationAllowed = false)))
        assertFalse(target.permitsResult(task, run.copy(runId = "another"), approval))
        assertFalse(target.permitsResult(task, run, approval.copy(publicationKey = "another")))
        assertFalse(target.permitsResult(task.copy(status = BotTaskStatus.UNKNOWN), run, approval))
    }
}
