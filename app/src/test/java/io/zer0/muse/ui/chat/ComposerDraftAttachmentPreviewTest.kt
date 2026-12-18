package io.zer0.muse.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposerDraftAttachmentPreviewTest {
    private fun image(id: String, order: Int, corrupted: Boolean = false) = DraftAttachmentEntry(
        id = id,
        displayName = "$id.png",
        kind = ComposerMediaKind.IMAGE,
        mimeType = "image/png",
        sizeBytes = 10L,
        orderIndex = order,
        corrupted = corrupted,
    )

    private fun draft() = ScopedComposerDraft(
        key = ComposerDraftKey("assistant-a", "session-1"),
        text = "check these three images and one audio",
        attachments = listOf(
            image("img-1", 0),
            image("img-2", 1, corrupted = true),
            image("img-3", 2),
            DraftAttachmentEntry(
                id = "aud-1", displayName = "memo.m4a", kind = ComposerMediaKind.AUDIO,
                mimeType = "audio/mp4", sizeBytes = 20L, orderIndex = 3,
            ),
        ),
    )

    private val visionModel = ModelMediaCapabilities(
        supportsImageInput = true, supportsVideoInput = false, supportsAudioInput = true,
    )

    private val textOnlyModel = ModelMediaCapabilities(
        supportsImageInput = false, supportsVideoInput = false, supportsAudioInput = false,
    )

    @Test
    fun brokenSecondImageIsIsolatedAndTextWithOtherOrderStays() {
        val preview = previewDraftAttachmentSend(draft(), visionModel)
        assertEquals(listOf("img-1", "img-2", "img-3", "aud-1"), preview.map { it.attachmentId })
        assertEquals(listOf(0, 1, 2, 3), preview.map { it.orderIndex })
        assertEquals(DraftAttachmentSendLabel.ORIGINAL, preview[0].label)
        assertNull(preview[1].label)
        assertTrue(preview[1].blocked)
        assertTrue(preview[1].repairable)
        assertEquals(DraftAttachmentSendLabel.ORIGINAL, preview[2].label)
        assertEquals(DraftAttachmentSendLabel.ORIGINAL, preview[3].label)
        assertTrue(preview.none { it.goesToOtherModel })

        val repaired = draft().withoutAttachment("img-2")
        assertEquals("check these three images and one audio", repaired.text)
        assertEquals(listOf("img-1", "img-3", "aud-1"), repaired.orderedAttachments.map { it.id })
    }

    @Test
    fun textOnlyModelNeverSilentlySendsImagesToAnotherModel() {
        val off = previewDraftAttachmentSend(draft(), textOnlyModel)
        assertEquals(listOf("img-1", "img-2", "img-3", "aud-1"), off.map { it.attachmentId })
        assertTrue(off.none { it.goesToOtherModel })
        val imagesOff = off.filter { it.kind == ComposerMediaKind.IMAGE }
        assertTrue(imagesOff.all { it.label == null && it.blocked && it.repairable })
        assertTrue(off.first { it.attachmentId == "aud-1" }.blocked)

        val on = previewDraftAttachmentSend(draft(), textOnlyModel, visionHelperEnabled = true)
        val imagesOn = on.filter { it.kind == ComposerMediaKind.IMAGE && !it.attachmentId.contains("2") }
        assertTrue(imagesOn.all { it.label == DraftAttachmentSendLabel.VISUAL_DESCRIPTION && it.goesToOtherModel })
        assertFalse(on.first { it.attachmentId == "img-2" }.goesToOtherModel)
    }

    @Test
    fun documentIsLabelledAsWorkspaceLinkRatherThanOriginal() {
        val withDocument = ScopedComposerDraft(
            key = ComposerDraftKey("assistant-a", "session-1"),
            text = "read the attached report",
            attachments = listOf(
                DraftAttachmentEntry(
                    id = "doc-1", displayName = "report.pdf", kind = ComposerMediaKind.DOCUMENT,
                    mimeType = "application/pdf", sizeBytes = 100L, orderIndex = 0,
                ),
            ),
        )
        val preview = previewDraftAttachmentSend(withDocument, visionModel)
        assertEquals(DraftAttachmentSendLabel.LINK, preview.single().label)
        assertFalse(preview.single().goesToOtherModel)
        assertFalse(preview.single().blocked)
    }

    @Test
    fun privateAttachmentNeverCallsAuxiliaryVisionModel() {
        val privateImage = DraftAttachmentEntry(
            id = "img-private",
            displayName = "private.png",
            kind = ComposerMediaKind.IMAGE,
            mimeType = "image/png",
            sizeBytes = 10L,
            orderIndex = 0,
            privateOnly = true,
        )
        val draft = ScopedComposerDraft(
            key = ComposerDraftKey("assistant-a", "session-private"),
            text = "look at this",
            attachments = listOf(privateImage),
        )
        assertFalse(visionHelperMayRunForAttachment(privateImage, mainSupportsImageInput = false, visionHelperEnabled = true))
        val preview = previewDraftAttachmentSend(draft, textOnlyModel, visionHelperEnabled = true)
        assertTrue(preview.single().blocked)
        assertNull(preview.single().label)
        assertFalse(preview.single().goesToOtherModel)

        val outboundBlocked = previewDraftAttachmentSend(draft(), textOnlyModel, visionHelperEnabled = true, allowAuxiliaryModel = false)
        val images = outboundBlocked.filter { it.kind == ComposerMediaKind.IMAGE && it.attachmentId != "img-2" }
        assertTrue(images.all { it.blocked && !it.goesToOtherModel && it.label == null })
    }
}
