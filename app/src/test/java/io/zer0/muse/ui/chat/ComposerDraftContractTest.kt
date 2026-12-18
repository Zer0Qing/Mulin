package io.zer0.muse.ui.chat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.zer0.ai.core.Model
import io.zer0.muse.R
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
class ComposerDraftContractTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext<Context>()
    private val strings: ChatStrings get() = ChatStrings { id, args -> context.getString(id, *args) }

    @Test
    fun `scoped draft store isolates sessions and assistants with zero cross bleed`() {
        val store = ScopedComposerDraftStore()
        val keyA1 = ComposerDraftKey(assistantId = "assistant-a", sessionId = "session-1")
        val keyA2 = ComposerDraftKey(assistantId = "assistant-a", sessionId = "session-2")
        val keyB1 = ComposerDraftKey(assistantId = "assistant-b", sessionId = "session-1")

        val draftA1 = ScopedComposerDraft(
            key = keyA1,
            text = "Draft for A1",
            quotedMessage = QuotedMessageDraft("msg-1", "Original"),
            attachments = listOf(
                DraftAttachmentEntry(
                    id = "att-2",
                    displayName = "second.png",
                    kind = ComposerMediaKind.IMAGE,
                    mimeType = "image/png",
                    sizeBytes = 2048L,
                    orderIndex = 2,
                ),
                DraftAttachmentEntry(
                    id = "att-1",
                    displayName = "first.png",
                    kind = ComposerMediaKind.IMAGE,
                    mimeType = "image/png",
                    sizeBytes = 1024L,
                    orderIndex = 1,
                ),
            ),
            voiceDraft = VoiceDraftState(transcript = "语音草稿内容", durationMs = 3_200L),
            folderGrants = listOf(
                FolderGrantSummary(
                    treeUri = "content://tree/docs",
                    displayName = "Docs",
                    readableFileCount = 4,
                    totalBytes = 12_000L,
                ),
            ),
        )
        val draftA2 = ScopedComposerDraft(key = keyA2, text = "Draft for A2")
        val draftB1 = ScopedComposerDraft(key = keyB1, text = "Draft for B1")

        store.save(draftA1)
        store.save(draftA2)
        store.save(draftB1)

        val loadedA1 = store.get(keyA1)
        assertEquals("Draft for A1", loadedA1.text)
        assertEquals(listOf("att-1", "att-2"), loadedA1.orderedAttachments.map(DraftAttachmentEntry::id))
        assertEquals("Draft for A2", store.get(keyA2).text)
        assertEquals("Draft for B1", store.get(keyB1).text)
        assertTrue(store.get(keyA2).attachments.isEmpty())
        assertNull(store.get(keyB1).quotedMessage)

        val assistantADrafts = store.listActiveDraftsForAssistant("assistant-a")
        assertEquals(2, assistantADrafts.size)
        assertTrue(assistantADrafts.all { it.key.assistantId == "assistant-a" })

        val updatedA1 = store.update(keyA1) { current ->
            current.withReplacedAttachmentCopy("att-1", "content://edited/first-cropped.png")
        }
        assertEquals("content://edited/first-cropped.png", updatedA1.orderedAttachments.first().editedCopyUri)
        assertEquals("Draft for A2", store.get(keyA2).text)

        val summary = updatedA1.summaryLabel(strings)
        assertTrue(summary.contains("Draft for A1"))
        assertTrue(summary.contains(context.getString(R.string.chat_draft_summary_attachments, 2)))
        assertTrue(summary.contains(context.getString(R.string.chat_draft_summary_folders, 1, 4)))
        assertTrue(summary.contains(context.getString(R.string.chat_draft_summary_voice)))
        assertTrue(summary.contains(context.getString(R.string.chat_draft_summary_quoted)))

        store.clear(keyA2)
        assertTrue(store.get(keyA2).isEmpty)
        assertEquals(1, store.listActiveDraftsForAssistant("assistant-a").size)
    }

    @Test
    fun `physical keyboard enter policy respects ime composition shift newline and streaming guard`() {
        assertEquals(
            EnterKeyAction.PASS_TO_IME,
            resolveEnterKeyAction(
                EnterKeyContext(
                    isComposingIme = true,
                    isShiftPressed = false,
                    isCtrlOrMetaPressed = true,
                    enterSendsMessage = true,
                    isStreaming = false,
                    hasSendableContent = true,
                ),
            ),
        )

        assertEquals(
            EnterKeyAction.INSERT_NEWLINE,
            resolveEnterKeyAction(
                EnterKeyContext(
                    isComposingIme = false,
                    isShiftPressed = true,
                    enterSendsMessage = true,
                    isStreaming = false,
                    hasSendableContent = true,
                ),
            ),
        )

        assertEquals(
            EnterKeyAction.SEND_MESSAGE,
            resolveEnterKeyAction(
                EnterKeyContext(
                    isComposingIme = false,
                    isShiftPressed = false,
                    enterSendsMessage = true,
                    isStreaming = false,
                    hasSendableContent = true,
                ),
            ),
        )

        assertEquals(
            EnterKeyAction.BLOCKED_WHILE_STREAMING,
            resolveEnterKeyAction(
                EnterKeyContext(
                    isComposingIme = false,
                    isShiftPressed = false,
                    enterSendsMessage = true,
                    isStreaming = true,
                    hasSendableContent = true,
                ),
            ),
        )

        assertEquals(
            EnterKeyAction.INSERT_NEWLINE,
            resolveEnterKeyAction(
                EnterKeyContext(
                    isComposingIme = false,
                    isShiftPressed = false,
                    enterSendsMessage = false,
                    isStreaming = false,
                    hasSendableContent = true,
                ),
            ),
        )

        assertEquals(
            EnterKeyAction.NO_OP,
            resolveEnterKeyAction(
                EnterKeyContext(
                    isComposingIme = false,
                    isShiftPressed = false,
                    enterSendsMessage = true,
                    isStreaming = false,
                    hasSendableContent = false,
                ),
            ),
        )
    }

    @Test
    fun `multimodal compatibility keeps text draft and enforces attachment retention scope`() {
        val draft = ScopedComposerDraft(
            key = ComposerDraftKey("assistant-a", "session-short"),
            text = "请帮我看看这张图和这段语音",
            attachments = listOf(
                DraftAttachmentEntry(
                    id = "img-ephemeral",
                    displayName = "photo.jpg",
                    kind = ComposerMediaKind.IMAGE,
                    mimeType = "image/jpeg",
                    sizeBytes = 4096L,
                    orderIndex = 0,
                    retentionScope = AttachmentRetentionScope.THIS_TURN_ONLY,
                ),
                DraftAttachmentEntry(
                    id = "aud-shared",
                    displayName = "memo.m4a",
                    kind = ComposerMediaKind.AUDIO,
                    mimeType = "audio/mp4",
                    sizeBytes = 8192L,
                    orderIndex = 1,
                    retentionScope = AttachmentRetentionScope.SEARCHABLE_LATER,
                ),
                DraftAttachmentEntry(
                    id = "img-broken",
                    displayName = "broken.jpg",
                    kind = ComposerMediaKind.IMAGE,
                    mimeType = "image/jpeg",
                    sizeBytes = 0L,
                    orderIndex = 2,
                    retentionScope = AttachmentRetentionScope.SEARCHABLE_LATER,
                    corrupted = true,
                ),
            ),
        )

        val visionModel = Model(
            id = "vision-model",
            providerId = "p1",
            supportsVision = true,
            inputModalities = setOf("text", "image"),
        )
        val textOnlyModel = Model(
            id = "text-only",
            providerId = "p1",
            supportsVision = false,
            inputModalities = setOf("text"),
        )

        val visionReport = checkAttachmentCompatibility(draft, ModelMediaCapabilities.fromModel(visionModel), strings)
        assertTrue(visionReport.preservesTextDraft)
        assertFalse(visionReport.allSupported)
        assertEquals(AttachmentDeliveryMode.DIRECT_MULTIMODAL, visionReport.items[0].deliveryMode)
        assertEquals(AttachmentDeliveryMode.TEXT_ONLY_OMITTED, visionReport.items[1].deliveryMode)
        assertEquals(AttachmentDeliveryMode.BLOCKED_CORRUPTED, visionReport.items[2].deliveryMode)
        assertEquals(
            context.getString(R.string.chat_composer_request_mode_multimodal_skipped, context.getString(R.string.chat_media_kind_image)),
            visionReport.actualRequestModeLabel,
        )
        assertTrue(visionReport.actualRequestModeLabel.contains(context.getString(R.string.chat_media_kind_image)))
        assertEquals(
            context.getString(R.string.chat_attachment_compat_audio_unsupported),
            visionReport.items[1].notice,
        )
        assertEquals(
            context.getString(R.string.chat_attachment_compat_corrupted),
            visionReport.items[2].notice,
        )
        // THIS_TURN_ONLY and corrupted attachments must never enter memory search indexing
        assertEquals(listOf("aud-shared"), visionReport.memoryIndexableAttachmentIds)

        val textOnlyReport = checkAttachmentCompatibility(draft, ModelMediaCapabilities.fromModel(textOnlyModel), strings)
        assertTrue(textOnlyReport.preservesTextDraft)
        assertFalse(textOnlyReport.allSupported)
        assertEquals(AttachmentDeliveryMode.TEXT_ONLY_OMITTED, textOnlyReport.items[0].deliveryMode)
        assertEquals(
            context.getString(R.string.chat_composer_request_mode_text_only),
            textOnlyReport.actualRequestModeLabel,
        )
        assertEquals(
            context.getString(R.string.chat_attachment_compat_image_unsupported),
            textOnlyReport.items[0].notice,
        )

        val cleanedDraft = draft.withoutAttachment("img-broken")
        assertEquals("请帮我看看这张图和这段语音", cleanedDraft.text)
        assertEquals(2, cleanedDraft.attachments.size)
    }

    @Test
    fun `reaction binding guard blocks deleted placeholder cross session and stale retry targets`() {
        val activeMessage = ReactionTargetMessage(
            stableMessageId = "msg-42",
            activeRetryVariantId = "variant-2",
            isDeleted = false,
            isPlaceholder = false,
            sessionId = "session-1",
        )

        val userAllowed = canAttachReaction(
            target = activeMessage,
            request = ReactionBindingRequest(
                targetMessageId = "msg-42",
                expectedRetryVariantId = "variant-2",
                sessionId = "session-1",
                actor = ReactionActor.USER,
                emoji = "👍",
            ),
        )
        assertEquals(
            ReactionBindingDecision.Allowed("msg-42", ReactionActor.USER, "👍"),
            userAllowed,
        )

        val assistantAllowed = canAttachReaction(
            target = activeMessage,
            request = ReactionBindingRequest(
                targetMessageId = "msg-42",
                expectedRetryVariantId = "variant-2",
                sessionId = "session-1",
                actor = ReactionActor.ASSISTANT,
                emoji = "✨",
            ),
        )
        assertEquals(
            ReactionBindingDecision.Allowed("msg-42", ReactionActor.ASSISTANT, "✨"),
            assistantAllowed,
        )

        val staleRetry = canAttachReaction(
            target = activeMessage,
            request = ReactionBindingRequest(
                targetMessageId = "msg-42",
                expectedRetryVariantId = "variant-1",
                sessionId = "session-1",
                actor = ReactionActor.USER,
                emoji = "👍",
            ),
        )
        assertEquals(
            ReactionBindingDecision.Rejected(ReactionRejectionReason.STALE_RETRY_VARIANT),
            staleRetry,
        )

        val deletedTarget = canAttachReaction(
            target = activeMessage.copy(isDeleted = true),
            request = ReactionBindingRequest(
                targetMessageId = "msg-42",
                sessionId = "session-1",
                actor = ReactionActor.USER,
                emoji = "👍",
            ),
        )
        assertEquals(
            ReactionBindingDecision.Rejected(ReactionRejectionReason.MESSAGE_DELETED),
            deletedTarget,
        )

        val crossSession = canAttachReaction(
            target = activeMessage,
            request = ReactionBindingRequest(
                targetMessageId = "msg-42",
                sessionId = "session-other",
                actor = ReactionActor.USER,
                emoji = "👍",
            ),
        )
        assertEquals(
            ReactionBindingDecision.Rejected(ReactionRejectionReason.SESSION_MISMATCH),
            crossSession,
        )
    }
}
