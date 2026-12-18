package io.zer0.muse.ui.chat

import io.zer0.ai.core.AttachmentRef
import io.zer0.ai.core.MessageRole
import io.zer0.common.AppJson
import io.zer0.muse.data.session.MessageOutboxEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class ChatOutboxRecoveryActionsTest {
    private fun row(id: String = "original", text: String = "first question") = MessageOutboxEntity(
        id = id,
        sessionId = "session",
        text = text,
        userMessageId = Uuid.random().toString(),
        assistantMessageId = Uuid.random().toString(),
        createdAt = 1L,
    )

    @Test
    fun restoringTheOriginalKeepsTheNewDraftAndDoesNotSendIt() {
        val original = row()
        val rows = listOf(original)
        val newDraft = "second sentence typed while offline"

        val copy = recoverOutboxMessage("session", rows, OutboxRecoveryAction.RestoreCopy(original.id), newDraft)
        val restored = copy as OutboxRecoveryResult.CopyRestored
        assertEquals("first question", restored.copy.row.text)
        assertEquals(newDraft, restored.currentDraft)

        // 第二句话只在输入栏，不在发送箱：既不会被恢复，也不会被重发。
        assertEquals(
            OutboxRecoveryResult.NotRecoverable,
            recoverOutboxMessage("session", rows, OutboxRecoveryAction.Resend("draft-second"), newDraft),
        )
        assertEquals("session", original.sessionId)
    }

    @Test
    fun verifyRestoreCopyAndResendAreThreeMutuallyExclusiveOutcomes() {
        val original = row()
        val rows = listOf(original)

        val verified = recoverOutboxMessage("session", rows, OutboxRecoveryAction.Verify(original.id), "draft")
        val copied = recoverOutboxMessage("session", rows, OutboxRecoveryAction.RestoreCopy(original.id), "draft")
        val resent = recoverOutboxMessage("session", rows, OutboxRecoveryAction.Resend(original.id), "draft")

        assertTrue(verified is OutboxRecoveryResult.Verified)
        assertTrue(copied is OutboxRecoveryResult.CopyRestored)
        assertTrue(resent is OutboxRecoveryResult.ExplicitResend)
        assertEquals(original, (resent as OutboxRecoveryResult.ExplicitResend).send.row)
        assertEquals("first question", (verified as OutboxRecoveryResult.Verified).send.row.text)
    }

    @Test
    fun resendAndCopyOnlyAcceptTheOriginalRecordOfThatSession() {
        val original = row()
        val other = row(id = "other", text = "next queued question")
        val rows = listOf(original, other)

        assertEquals(
            OutboxRecoveryResult.NotRecoverable,
            recoverOutboxMessage("other-session", rows, OutboxRecoveryAction.Resend(original.id), "draft"),
        )
        assertEquals(
            OutboxRecoveryResult.NotRecoverable,
            recoverOutboxMessage("session", rows, OutboxRecoveryAction.Verify("missing"), "draft"),
        )
        val broken = original.copy(imageBase64Json = "broken")
        assertEquals(
            OutboxRecoveryResult.NotRecoverable,
            recoverOutboxMessage("session", listOf(broken), OutboxRecoveryAction.Resend(original.id), "draft"),
        )
    }

    private class FakeOutboxCopyHost(
        val sessionId: String = "session",
        val branchId: String = "root",
        var storedDraft: String = "",
        var input: String = "",
        val generation: Long = 7L,
    ) : OutboxCopyHost {
        var rows: List<MessageOutboxEntity> = emptyList()
        var images: List<String>? = emptyList()
        var sendCount = 0
        var target: OutboxCopyTarget? = OutboxCopyTarget(sessionId, branchId, storedDraft, generation)
        var writeCalls = 0
        var failWrite = false
        var storedText: String? = null

        override suspend fun currentTarget(sessionId: String): OutboxCopyTarget? =
            target?.takeIf { it.sessionId == sessionId }

        override suspend fun readOutbox(sessionId: String): List<MessageOutboxEntity> =
            rows.filter { it.sessionId == sessionId }

        override suspend fun recoverImages(send: RestoredSend): List<String>? = images

        override fun inputEmpty(): Boolean = input.isEmpty()

        override suspend fun writeCopy(guard: OutboxCopyTarget, images: List<String>, draft: ChatInputDraft): Boolean {
            writeCalls++
            if (failWrite || currentTarget(guard.sessionId) != guard || !inputEmpty()) return false
            if (storedDraft != guard.storedDraft) return false
            val saved = draft.copy(imageRefs = images)
            storedDraft = saved.encode()
            storedText = saved.text
            return true
        }
    }

    private fun guardOf(host: FakeOutboxCopyHost) = OutboxCopyTarget(host.sessionId, host.branchId, host.storedDraft, host.generation)

    @Test
    fun copyIsWrittenOnlyIntoAnEmptyComposerAndThePendingRecordIsKeptWithoutResending() = runBlocking {
        val original = row()
        val host = FakeOutboxCopyHost().apply { rows = listOf(original) }

        val outcome = restoreOutboxCopy(original.id, guardOf(host), host)

        assertTrue(outcome is OutboxCopyOutcome.Restored)
        assertEquals("first question", host.storedText)
        assertEquals(listOf(original), host.rows)
        assertEquals(0, host.sendCount)
    }

    @Test
    fun theSecondSentenceTypedAfterThePendingSendIsNeitherOverwrittenNorSent() = runBlocking {
        val original = row()
        val newDraft = "second sentence typed while offline"
        val host = FakeOutboxCopyHost(storedDraft = newDraft, input = newDraft).apply {
            rows = listOf(original)
            target = OutboxCopyTarget("session", "root", newDraft, generation)
        }

        val outcome = restoreOutboxCopy(original.id, guardOf(host), host)

        assertEquals(OutboxCopyOutcome.InputOccupied, outcome)
        assertEquals(newDraft, host.storedDraft)
        assertEquals(newDraft, host.input)
        assertEquals(0, host.writeCalls)
        assertEquals(0, host.sendCount)
        assertEquals(listOf(original), host.rows)
    }

    @Test
    fun aComposerWithTextOrAttachmentsIsNeverOverwritten() = runBlocking {
        val original = row()
        for (input in listOf("typed but not yet saved", " ")) {
            val host = FakeOutboxCopyHost(input = input).apply { rows = listOf(original) }
            assertEquals(OutboxCopyOutcome.InputOccupied, restoreOutboxCopy(original.id, guardOf(host), host))
            assertEquals("", host.storedDraft)
            assertEquals(0, host.writeCalls)
        }
    }

    @Test
    fun theRestoredCopySurvivesReopeningEvenThoughItMatchesThePendingText() = runBlocking {
        val original = row()
        val host = FakeOutboxCopyHost().apply { rows = listOf(original) }
        assertTrue(restoreOutboxCopy(original.id, guardOf(host), host) is OutboxCopyOutcome.Restored)

        // 重开时 restoreInputDraft 会把库中草稿与待发原文比对；带 revision 的副本不能被当成已发送草稿丢弃。
        val reopened = ChatInputDraft.decode(host.storedDraft)
        val restored = reopened.forRestore(listOf(original.text), lastSentText = original.text)
        assertEquals("first question", restored.text)
        assertEquals(reopened, restored)
        assertTrue(reopened.revision != null)
    }

    @Test
    fun aChangedBranchDraftOrRecoveryGenerationRejectsTheStaleCopy() = runBlocking {
        val original = row()
        val base = FakeOutboxCopyHost().apply { rows = listOf(original) }
        val guard = guardOf(base)

        val otherBranch = base.copyFor(branchId = "other")
        assertEquals(OutboxCopyOutcome.Stale, restoreOutboxCopy(original.id, guard, otherBranch))

        val changedDraft = base.copyFor(storedDraft = "edited elsewhere")
        assertEquals(OutboxCopyOutcome.Stale, restoreOutboxCopy(original.id, guard, changedDraft))

        val nextGeneration = base.copyFor(generation = 8L)
        assertEquals(OutboxCopyOutcome.Stale, restoreOutboxCopy(original.id, guard, nextGeneration))

        val switched = base.copyFor(sessionId = "other-session")
        assertEquals(OutboxCopyOutcome.Stale, restoreOutboxCopy(original.id, guard, switched))
        assertEquals(0, otherBranch.writeCalls + changedDraft.writeCalls + nextGeneration.writeCalls + switched.writeCalls)
        assertEquals("", base.storedDraft)
    }

    @Test
    fun unavailableAttachmentsAndAFailedGuardedWriteLeaveEverythingUntouched() = runBlocking {
        val original = row()
        val host = FakeOutboxCopyHost().apply {
            rows = listOf(original)
            images = null
        }
        assertEquals(OutboxCopyOutcome.AttachmentsUnavailable, restoreOutboxCopy(original.id, guardOf(host), host))
        assertEquals(0, host.writeCalls)
        assertEquals("", host.storedDraft)

        val failing = FakeOutboxCopyHost().apply {
            rows = listOf(original)
            failWrite = true
        }
        assertEquals(OutboxCopyOutcome.WriteFailed, restoreOutboxCopy(original.id, guardOf(failing), failing))
        assertEquals("", failing.storedDraft)
        assertEquals(listOf(original), failing.rows)
    }

    @Test
    fun copyKeepsDocumentsAndReplyFromTheStoredPayload() {
        val composer = ChatInputDraft(
            text = "",
            documents = listOf(PendingDocument(name = "note.txt", content = "body", charCount = 4, persistWithDraft = true)),
            reply = ChatReplyDraft(Uuid.random(), MessageRole.ASSISTANT, "quoted"),
        )
        val send = RestoredSend(
            row = row(),
            userId = Uuid.random(),
            assistantId = Uuid.random(),
            images = emptyList(),
            payload = ChatOutboxPayload(composer = composer),
        )
        val copy = send.copyDraft(branchId = "branch").copy(imageRefs = listOf("file://a"))
        assertEquals("first question", copy.text)
        assertEquals(composer.documents, copy.documents)
        assertEquals(composer.reply, copy.reply)
        assertEquals("branch", copy.branchId)
        assertEquals(listOf("file://a"), copy.imageRefs)
        assertTrue(copy.revision != null)
    }

    @Test
    fun payloadAttachmentsWithoutARestorableComposerAreRejected() = runBlocking {
        val payload = ChatOutboxPayload(attachments = listOf(AttachmentRef(name = "report.pdf")))
        val row = row().copy(payloadJson = AppJson.encodeToString(ChatOutboxPayload.serializer(), payload))
        val host = FakeOutboxCopyHost().apply { rows = listOf(row) }

        val outcome = restoreOutboxCopy(row.id, guardOf(host), host)

        assertEquals(OutboxCopyOutcome.AttachmentsUnavailable, outcome)
        assertEquals("", host.storedDraft)
        assertEquals(0, host.writeCalls)
        assertNull(host.rows.firstOrNull { it.id != row.id })
        assertFalse(host.storedDraft.startsWith("first question"))
    }

    private fun FakeOutboxCopyHost.copyFor(
        sessionId: String = this.sessionId,
        branchId: String = this.branchId,
        storedDraft: String = this.storedDraft,
        generation: Long = this.generation,
    ): FakeOutboxCopyHost {
        val copy = FakeOutboxCopyHost(sessionId, branchId, storedDraft, input, generation)
        copy.rows = rows
        copy.images = images
        copy.target = OutboxCopyTarget(sessionId, branchId, storedDraft, generation)
        return copy
    }
}
