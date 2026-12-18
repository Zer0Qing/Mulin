package io.zer0.muse.feedback

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class FeedbackControllerTest {
    private val persistence = MemoryDrafts()
    private val files = MemoryFiles()
    private val sent = mutableListOf<FeedbackSubmission>()
    private var response: suspend () -> FeedbackSendResult = { FeedbackSendResult.Sent("receipt") }

    private fun CoroutineScope.controller(type: FeedbackType = FeedbackType.ISSUE) = FeedbackController(
        type, persistence, files,
        object : FeedbackSender {
            override suspend fun send(submission: FeedbackSubmission): FeedbackSendResult {
                sent += submission
                return response()
            }
        },
        this,
    )

    @Test
    fun successClearsOnlySubmittedDraftAndFiles() = runBlocking {
        val controller = controller().also { it.load() }
        val file = files.add()
        controller.updateMessage("Keep my spaces  ")
        controller.updateContact("  fake@example.invalid  ")
        assertTrue(controller.addAttachment(file))
        controller.submit()
        assertEquals("Keep my spaces  ", sent.single().content.message)
        assertEquals("fake@example.invalid", sent.single().content.contact)
        assertEquals(FeedbackStatus.Sent("receipt", false), controller.state.value.status)
        assertEquals(StoredFeedbackDraft(), persistence.current)
        assertFalse(files.verify(file))
    }

    @Test
    fun repeatedClicksAndEditsDuringSendCannotClearNewContent() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        response = {
            entered.complete(Unit)
            finish.await()
            FeedbackSendResult.Sent("receipt")
        }
        val controller = controller().also { it.load() }
        controller.updateMessage("Original")
        val first = launch { controller.submit() }
        entered.await()
        controller.load()
        controller.submit()
        controller.updateMessage("Newer")
        controller.updateMessage("Original")
        finish.complete(Unit)
        first.join()
        assertEquals(1, sent.size)
        assertEquals("Original", controller.state.value.draft.message)
        assertEquals(FeedbackStatus.Sent("receipt", true), controller.state.value.status)
    }

    @Test
    fun timeoutOfflineAndReopenPreservePendingAttachmentAndRequestIdentity() = runBlocking {
        response = { FeedbackSendResult.Uncertain }
        val first = controller().also { it.load() }
        val file = files.add(FeedbackAttachmentKind.DEBUG_LOG)
        assertTrue(first.addAttachment(file))
        first.updateMessage(" \n\t")
        first.submit()
        val request = sent.single()
        assertEquals("", request.content.message)
        assertTrue(files.verify(file))
        val reopened = controller().also { it.load() }
        assertEquals(" \n\t", reopened.state.value.draft.message)
        response = { FeedbackSendResult.Offline }
        reopened.submit()
        assertEquals(request, sent[1])
        reopened.updateContact("changed")
        response = { FeedbackSendResult.Sent("new-receipt") }
        reopened.submit()
        assertNotEquals(request.requestId, sent[2].requestId)
        assertEquals(StoredFeedbackDraft(), persistence.current)
    }

    @Test
    fun cancellationKeepsIdentityAndAllowsRetry() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        response = { entered.complete(Unit); CompletableDeferred<FeedbackSendResult>().await() }
        val controller = controller().also { it.load() }
        controller.updateMessage("Fixture")
        val first = launch { controller.submit() }
        entered.await()
        first.cancelAndJoin()
        assertEquals(FeedbackStatus.Failed(FeedbackSendResult.Uncertain), controller.state.value.status)
        response = { FeedbackSendResult.Sent("receipt") }
        controller.submit()
        assertEquals(sent[0].requestId, sent[1].requestId)
    }

    @Test
    fun preparingInvalidAndRemovedFilesCannotSendAnEmptyIssue() = runBlocking {
        val controller = controller().also { it.load() }
        val file = files.add()
        controller.prepareAttachments {
            assertTrue(controller.state.value.preparingAttachments)
            assertTrue(controller.addAttachment(file))
            controller.submit()
        }
        assertTrue(sent.isEmpty())
        files.delete(file)
        controller.submit()
        assertEquals(setOf(file.id), controller.state.value.invalidAttachmentIds)
        controller.removeAttachment(file.id)
        assertEquals(FeedbackValidationError.MESSAGE_REQUIRED, controller.state.value.draft.validation(FeedbackType.ISSUE))
        controller.submit()
        assertTrue(sent.isEmpty())
    }

    @Test
    fun blankExperienceAndOversizedUnicodeDoNotSend() = runBlocking {
        val controller = controller(FeedbackType.EXPERIENCE).also { it.load() }
        controller.updateMessage(" ")
        controller.submit()
        assertTrue(sent.isEmpty())
        controller.updateMessage("🧪".repeat(5001))
        controller.submit()
        assertTrue(sent.isEmpty())
        controller.updateMessage("🧪".repeat(5000))
        controller.submit()
        assertEquals(5000, sent.single().content.message.feedbackCodePointCount())
        assertNull(sent.single().content.appVersion)
    }

    @Test
    fun slowDiskKeepsImeUpdatesImmediateAndSendsOnlyAfterThePendingSnapshotIsSaved() = runBlocking {
        val firstCommitStarted = CompletableDeferred<Unit>()
        val releaseCommit = CompletableDeferred<Unit>()
        var first = true
        persistence.beforeSave = {
            if (first) {
                first = false
                firstCommitStarted.complete(Unit)
                releaseCommit.await()
            }
            true
        }
        val controller = controller().also { it.load() }
        controller.updateMessage("首")
        withTimeout(5_000) { firstCommitStarted.await() }
        controller.updateMessage("首个")
        controller.updateMessage("首个🧪")
        controller.updateContact("fixture")
        assertEquals("首个🧪", controller.state.value.draft.message)
        assertEquals("fixture", controller.state.value.draft.contact)
        assertEquals("", persistence.current.message)
        response = {
            assertEquals(sent.single().requestId, persistence.current.pending?.requestId)
            assertEquals("首个🧪", persistence.current.pending?.content?.message)
            assertEquals("后来编辑", persistence.current.message)
            FeedbackSendResult.Sent("receipt")
        }
        val sending = launch { controller.submit() }
        try {
            yield()
            assertEquals(FeedbackStatus.Sending, controller.state.value.status)
            assertTrue(sent.isEmpty())
            controller.updateMessage("后来编辑")
        } finally {
            releaseCommit.complete(Unit)
        }
        sending.join()
        assertEquals("首个🧪", sent.single().content.message)
        assertEquals("后来编辑", persistence.current.message)
        assertEquals("后来编辑", controller().also { it.load() }.state.value.draft.message)
    }

    @Test
    fun editWhileReceiptIsWritingCanReopenAndNeverRevertsToTheClearedSnapshot() = runBlocking {
        val clearing = CompletableDeferred<Unit>()
        val releaseClear = CompletableDeferred<Unit>()
        persistence.beforeSave = { draft ->
            if (draft == StoredFeedbackDraft() && persistence.current.pending != null) {
                clearing.complete(Unit)
                releaseClear.await()
            }
            true
        }
        val controller = controller().also { it.load() }
        controller.updateMessage("Submitted")
        val sending = launch { controller.submit() }
        withTimeout(5_000) { clearing.await() }
        try {
            controller.updateMessage("New content while clearing")
            assertEquals("New content while clearing", controller.state.value.draft.message)
        } finally {
            releaseClear.complete(Unit)
        }
        sending.join()
        controller.saveDraft()
        assertEquals("New content while clearing", controller().also { it.load() }.state.value.draft.message)
    }

    @Test
    fun writeFailureKeepsTextAndAttachmentAndRetrySavesBeforeSending() = runBlocking {
        persistence.beforeSave = { false }
        val controller = controller().also { it.load() }
        val log = files.add(FeedbackAttachmentKind.DEBUG_LOG)
        assertTrue(controller.addAttachment(log))
        controller.updateMessage("Still here")
        controller.submit()
        assertTrue(sent.isEmpty())
        assertTrue(controller.state.value.draftSaveFailed)
        assertEquals("Still here", controller.state.value.draft.message)
        assertTrue(files.verify(log))
        persistence.beforeSave = { true }
        controller.saveDraft()
        assertFalse(controller.state.value.draftSaveFailed)
        assertEquals("Still here", controller().also { it.load() }.state.value.draft.message)
        response = { FeedbackSendResult.Offline }
        controller.submit()
        assertTrue(files.verify(log))
        response = { FeedbackSendResult.Sent("receipt") }
        controller.submit()
        assertEquals(sent.first().requestId, sent.last().requestId)
        assertFalse(files.verify(log))
    }

    @Test
    fun receivedFeedbackRetainsOriginalUntilAFailedClearCanBeSaved() = runBlocking {
        val controller = controller().also { it.load() }
        val file = files.add()
        assertTrue(controller.addAttachment(file))
        persistence.beforeSave = { it != StoredFeedbackDraft() }
        controller.submit()
        assertEquals(FeedbackStatus.Sent("receipt", false), controller.state.value.status)
        assertTrue(controller.state.value.draftSaveFailed)
        assertTrue(files.verify(file))
        assertEquals(listOf(file), persistence.current.attachments)
        persistence.beforeSave = { true }
        controller.saveDraft()
        assertEquals(StoredFeedbackDraft(), persistence.current)
        assertFalse(controller.state.value.draftSaveFailed)
        assertFalse(files.verify(file))
    }

    @Test
    fun removalKeepsFilesUntilTheSavedDraftAndUploadReleaseThem() = runBlocking {
        val controller = controller().also { it.load() }
        val pic = files.add()
        val log = files.add(FeedbackAttachmentKind.DEBUG_LOG)
        assertTrue(controller.addAttachment(pic))
        assertTrue(controller.addAttachment(log))
        persistence.beforeSave = { false }
        controller.removeAttachment(log.id)
        assertTrue(files.verify(log))
        persistence.beforeSave = { true }
        controller.saveDraft()
        assertFalse(files.verify(log))

        val entered = CompletableDeferred<Unit>()
        val reply = CompletableDeferred<FeedbackSendResult>()
        response = { entered.complete(Unit); reply.await() }
        val sending = async { controller.submit() }
        withTimeout(5_000) { entered.await() }
        try {
            controller.removeAttachment(pic.id)
            assertTrue(files.verify(pic))
        } finally {
            reply.complete(FeedbackSendResult.Uncertain)
        }
        sending.await()
        assertFalse(files.verify(pic))
        assertEquals(FeedbackValidationError.MESSAGE_REQUIRED, controller.state.value.draft.validation(FeedbackType.ISSUE))
    }

    private class MemoryDrafts : FeedbackDraftPersistence {
        var current = StoredFeedbackDraft()
        var beforeSave: suspend (StoredFeedbackDraft) -> Boolean = { true }
        override suspend fun load(type: FeedbackType) = current
        override suspend fun save(type: FeedbackType, draft: StoredFeedbackDraft): Boolean {
            if (!beforeSave(draft)) return false
            current = draft
            return true
        }
    }
}

internal class MemoryFiles : FeedbackAttachmentRepository {
    private val data = mutableMapOf<String, ByteArray>()

    fun add(kind: FeedbackAttachmentKind = FeedbackAttachmentKind.SCREENSHOT, bytes: ByteArray = byteArrayOf(1)): FeedbackAttachment {
        val id = java.util.UUID.randomUUID().toString()
        data[id] = bytes
        val image = kind == FeedbackAttachmentKind.SCREENSHOT
        return FeedbackAttachment(
            id, kind, if (image) "fixture.png" else "debug-log.txt",
            if (image) "image/png" else "text/plain", bytes.size.toLong(), feedbackSha256(bytes), id,
        )
    }

    override suspend fun verify(attachment: FeedbackAttachment): Boolean =
        data[attachment.id]?.let { feedbackSha256(it) == attachment.sha256 } == true
    override suspend fun openInput(attachment: FeedbackAttachment): ByteArrayInputStream? =
        data[attachment.id]?.inputStream()
    override suspend fun delete(attachment: FeedbackAttachment) {
        data.remove(attachment.id)
    }
    override suspend fun cleanup(keepStorageNames: Set<String>) {
        data.keys.retainAll(keepStorageNames)
    }
}
