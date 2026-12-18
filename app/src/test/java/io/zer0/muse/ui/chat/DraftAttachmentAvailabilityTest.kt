package io.zer0.muse.ui.chat

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DraftAttachmentAvailabilityTest {
    private fun probe(
        local: Boolean = false,
        remote: Boolean = true,
        online: Boolean = true,
        authorized: Boolean = true,
        preview: Boolean = true,
    ) = DraftAttachmentProbe(
        localOriginalReadable = local,
        remoteOriginalConfigured = remote,
        computerOnline = online,
        readAuthorized = authorized,
        previewCached = preview,
    )

    @Test
    fun workspaceAudioSendsAReferenceAndRevocationWinsOverThePreview() {
        val audio = PendingDocument("audio.ogg", "file ref", 0, mimeType = "audio/ogg", workspacePath = "audio.ogg")
        assertEquals(io.zer0.muse.R.string.chat_draft_file_checking, audio.sendLabelRes(null))
        assertEquals(io.zer0.muse.R.string.chat_draft_file_link, audio.sendLabelRes(draftAttachmentAvailability(probe(local = true))))
        assertEquals(io.zer0.muse.R.string.chat_draft_file_regrant, audio.sendLabelRes(draftAttachmentAvailability(probe(authorized = false))))
        assertEquals(io.zer0.muse.R.string.chat_draft_file_reconnect, audio.sendLabelRes(draftAttachmentAvailability(probe(online = false))))
        assertEquals(io.zer0.muse.R.string.chat_draft_inline_text, PendingDocument("note", "text", 4).sendLabelRes(null))
    }

    @Test
    fun localOriginalNeedsNoRecoveryAndIsUsable() {
        val state = draftAttachmentAvailability(probe(local = true))
        assertEquals(DraftAttachmentOrigin.LOCAL_ORIGINAL, state.origin)
        assertEquals(DraftAttachmentRecoveryAction.NONE, state.action)
        assertTrue(state.originalUsable)
    }

    @Test
    fun clearedCacheKeepsOnlineOriginalAndOnlyRebuildsPreview() {
        val state = draftAttachmentAvailability(probe(local = false, online = true, preview = false))
        assertEquals(DraftAttachmentOrigin.REMOTE_ORIGINAL, state.origin)
        assertEquals(DraftAttachmentRecoveryAction.REBUILD_PREVIEW, state.action)
        assertTrue(state.originalUsable)
    }

    @Test
    fun offlineComputerOffersReconnectInsteadOfTreatingPreviewAsOriginal() {
        val state = draftAttachmentAvailability(probe(local = false, online = false, preview = true))
        assertEquals(DraftAttachmentOrigin.PREVIEW_ONLY, state.origin)
        assertEquals(DraftAttachmentRecoveryAction.RECONNECT_COMPUTER, state.action)
        assertFalse(state.originalUsable)
    }

    @Test
    fun revokedReadAccessOffersRegrantBeforeOpenOrHandoff() {
        val state = draftAttachmentAvailability(probe(local = false, authorized = false, preview = true))
        assertEquals(DraftAttachmentOrigin.PREVIEW_ONLY, state.origin)
        assertEquals(DraftAttachmentRecoveryAction.REGRANT_ACCESS, state.action)
        assertFalse(state.originalUsable)
    }

    @Test
    fun theThreeFailureCasesHaveThreeDifferentActions() {
        val actions = listOf(
            draftAttachmentAvailability(probe(preview = false)),
            draftAttachmentAvailability(probe(online = false)),
            draftAttachmentAvailability(probe(authorized = false)),
        ).map(DraftAttachmentAvailability::action)
        assertEquals(
            listOf(
                DraftAttachmentRecoveryAction.REBUILD_PREVIEW,
                DraftAttachmentRecoveryAction.RECONNECT_COMPUTER,
                DraftAttachmentRecoveryAction.REGRANT_ACCESS,
            ),
            actions,
        )
        assertEquals(3, actions.distinct().size)
    }

    @Test
    fun missingOriginalWithoutPreviewRequiresRemovalOrReselect() {
        val state = draftAttachmentAvailability(probe(remote = false, preview = false))
        assertEquals(DraftAttachmentOrigin.INVALID, state.origin)
        assertEquals(DraftAttachmentRecoveryAction.RESELECT_OR_REMOVE, state.action)
        assertFalse(state.originalUsable)
    }

    @Test
    fun eachDistinctWorkspacePathIsProbedOnceInOrder() = runTest {
        val first = PendingDocument("a.txt", "a", 1, mimeType = "text/plain", sizeBytes = 4, workspacePath = "attachments/a.txt")
        val second = PendingDocument("b.png", "", 0, mimeType = "image/png", sizeBytes = 8, workspacePath = "attachments/b.png")
        val legacy = PendingDocument("legacy", "text", 4, workspacePath = null)
        val probed = mutableListOf<String>()
        val result = draftAttachmentAvailability(listOf(legacy, first, first.copy(name = "a-copy.txt"), second)) { file ->
            probed += file.path
            if (file.path.endsWith("a.txt")) probe(local = true) else probe(online = false)
        }
        assertEquals(listOf("attachments/a.txt", "attachments/b.png"), probed)
        assertEquals(
            listOf(
                DraftAttachmentOrigin.LOCAL_ORIGINAL,
                DraftAttachmentOrigin.PREVIEW_ONLY,
            ),
            result.map { it.second.origin },
        )
    }
}
