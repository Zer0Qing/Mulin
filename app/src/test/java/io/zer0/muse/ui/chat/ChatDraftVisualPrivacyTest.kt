package io.zer0.muse.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ChatDraftVisualPrivacyTest {
    @Test
    fun savedExclusionsAreScopedAndReversible() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val key = privateVisualFingerprint("test-only")
        DraftPrivateVisualMarks.setBlocked(context, "a", key, true)
        assertEquals(setOf(key), DraftPrivateVisualMarks.saved(context, "a"))
        assertTrue(DraftPrivateVisualMarks.saved(context, "b").isEmpty())
        DraftPrivateVisualMarks.setBlocked(context, "a", key, false)
        assertTrue(DraftPrivateVisualMarks.saved(context, "a").isEmpty())
    }

    @Test
    fun `only marked private images are withheld from auxiliary vision`() {
        val plain = "plain-image"
        val secret = "private-image"
        val partition = partitionDraftVisionImages(
            images = listOf(plain, secret),
            privateFingerprints = setOf(privateVisualFingerprint(secret)),
            auxiliaryAllowed = true,
        )
        assertEquals(listOf(plain), partition.eligible)
        assertEquals(listOf(secret), partition.withheld)
    }

    @Test
    fun `disabled auxiliary vision or private session withholds every image`() {
        val images = listOf("a", "b")
        val off = partitionDraftVisionImages(images, emptySet(), auxiliaryAllowed = false)
        assertTrue(off.eligible.isEmpty())
        assertEquals(images, off.withheld)

        val sessionBlocked = partitionDraftVisionImages(
            images = images,
            privateFingerprints = setOf(privateVisualFingerprint("a")),
            auxiliaryAllowed = false,
        )
        assertEquals(images, sessionBlocked.withheld)
    }

    @Test
    fun `marks stay scoped to their session and never store raw image data`() {
        DraftPrivateVisualMarks.clearAll()
        try {
            DraftPrivateVisualMarks.mark("session-a", listOf("secret"))
            assertTrue(privateVisualFingerprint("secret") in DraftPrivateVisualMarks.fingerprints("session-a"))
            assertFalse("secret" in DraftPrivateVisualMarks.fingerprints("session-a"))
            assertTrue(DraftPrivateVisualMarks.fingerprints("session-b").isEmpty())

            DraftPrivateVisualMarks.clear("session-a")
            assertTrue(DraftPrivateVisualMarks.fingerprints("session-a").isEmpty())
        } finally {
            DraftPrivateVisualMarks.clearAll()
        }
    }

    @Test
    fun `private attachment entry is this turn only and blocks auxiliary models`() {
        val entry = privateDraftAttachmentEntry("p1", "secret.png", ComposerMediaKind.IMAGE, "image/png", 4L, 0)
        assertTrue(entry.privateOnly)
        assertEquals(AttachmentRetentionScope.THIS_TURN_ONLY, entry.retentionScope)
        assertFalse(entry.retentionScope.isEligibleForMemoryIndexing)
        assertFalse(visionHelperMayRunForAttachment(entry, mainSupportsImageInput = false, visionHelperEnabled = true))
        assertTrue(visionHelperMayRunForAttachment(entry.copy(privateOnly = false), mainSupportsImageInput = false, visionHelperEnabled = true))
    }

    @Test
    fun `mixed draft keeps non-private image routed while private image is blocked`() {
        val draft = ScopedComposerDraft(
            key = ComposerDraftKey("assistant-a", "session-mixed"),
            text = "compare",
            attachments = listOf(
                DraftAttachmentEntry("plain", "plain.png", ComposerMediaKind.IMAGE, "image/png", 4L, 0),
                privateDraftAttachmentEntry("secret", "secret.png", ComposerMediaKind.IMAGE, "image/png", 4L, 1),
            ),
        )
        val textOnly = ModelMediaCapabilities(supportsImageInput = false, supportsVideoInput = false, supportsAudioInput = false)
        val preview = previewDraftAttachmentSend(draft, textOnly, visionHelperEnabled = true)
        assertEquals(DraftAttachmentSendLabel.VISUAL_DESCRIPTION, preview[0].label)
        assertTrue(preview[0].goesToOtherModel)
        assertNull(preview[1].label)
        assertTrue(preview[1].blocked)
        assertFalse(preview[1].goesToOtherModel)
    }

    @Test
    fun `private picker keeps clip order and ignores cancelled results`() {
        val clipUri = android.net.Uri.parse("content://media/1")
        val dataUri = android.net.Uri.parse("content://media/0")
        val intent = android.content.Intent().apply {
            data = dataUri
            clipData = android.content.ClipData.newRawUri("pick", clipUri)
        }
        assertEquals(listOf(dataUri, clipUri), privateVisualPickerResult(android.app.Activity.RESULT_OK, intent))
        assertTrue(privateVisualPickerResult(android.app.Activity.RESULT_CANCELED, intent).isEmpty())
    }
}
