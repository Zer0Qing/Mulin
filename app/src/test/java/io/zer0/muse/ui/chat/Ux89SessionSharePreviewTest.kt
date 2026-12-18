package io.zer0.muse.ui.chat

import android.content.Context
import android.content.Intent
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.ShareTemplateConfig
import io.zer0.muse.data.audit.AuditLogger
import io.zer0.muse.data.chat.ConversationTree
import io.zer0.muse.data.export.ExportFormat
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.util.ShareIntentHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import kotlin.uuid.Uuid

class Ux89SessionSharePreviewTest {
    @Test
    fun markdownPreviewsTheExactSelectedBranchAndRenderedMetadata() = runTest {
        val fixture = Fixture()
        val preview = checkNotNull(fixture.preview(ExportFormat.MARKDOWN))
        val rendered = checkNotNull(preview.renderedText)

        assertEquals("Selected conversation", preview.sessionTitle)
        assertEquals("Custom export title", preview.exportTitle)
        assertEquals("Model for this export", preview.modelName)
        assertTrue(preview.includesMood)
        assertTrue(preview.includesReasoning)
        assertFalse(preview.includesTimestamp)
        assertTrue(preview.includesTokenCount)
        assertEquals(0, preview.attachmentCount)
        listOf("Custom export title", "Model for this export", "Visible mood", "Visible reasoning", "History page", "Selected reply")
            .forEach { assertTrue(rendered.contains(it)) }
        listOf("private metadata", "Unselected reply", "Unselected reasoning", "secret-signature")
            .forEach { assertFalse(rendered.contains(it)) }
        assertTrue(fixture.coordinator.isSharePreviewCurrent(preview) { true })
        fixture.assertNoAudit()
    }

    @Test
    fun htmlCountsOneFileAndSeparatelyDisclosesEmbeddedImagesAndLinks() = runTest {
        val fixture = Fixture()
        val preview = checkNotNull(fixture.preview(ExportFormat.HTML))
        val rendered = checkNotNull(preview.renderedText)

        assertEquals(preview.sessionTitle, preview.exportTitle)
        assertNull(preview.modelName)
        assertFalse(preview.includesMood)
        assertTrue(preview.includesReasoning)
        assertTrue(preview.includesTimestamp)
        assertFalse(preview.includesTokenCount)
        assertEquals(1, preview.attachmentCount)
        assertEquals(1, preview.inlineImageCount)
        assertEquals(2, preview.imageLinkCount)
        assertTrue(rendered.contains("<p class=\"meta\">"))
        assertTrue(rendered.contains("<div class=\"time\">"))
        assertTrue(rendered.contains("<details class=\"reasoning\">"))
        assertTrue(rendered.contains("Visible reasoning"))
        assertTrue(rendered.contains("src=\"data:image/jpeg;base64,YQ==\""))
        assertFalse(rendered.contains("Visible mood"))
        assertFalse(rendered.contains("private metadata"))
        assertFalse(rendered.contains("private card payload"))
        assertFalse(rendered.contains("Unselected reply"))
        fixture.assertNoAudit()
    }

    @Test
    fun htmlAndMarkdownDoNotExportReasoningHiddenInChatOrExcludedByTemplate() = runTest {
        val fixture = Fixture()
        for (format in listOf(ExportFormat.HTML, ExportFormat.MARKDOWN)) {
            val hidden = checkNotNull(fixture.preview(format, fixture.state.copy(chatPreferences = ChatPreferences(showReasoning = false))))
            assertFalse(hidden.includesReasoning)
            assertFalse(checkNotNull(hidden.renderedText).contains("Visible reasoning"))
        }
        fixture.preferences.value = ChatPreferences(showReasoning = false)
        for (format in listOf(ExportFormat.HTML, ExportFormat.MARKDOWN)) {
            val restricted = checkNotNull(fixture.preview(format))
            assertFalse(restricted.includesReasoning)
            assertFalse(checkNotNull(restricted.renderedText).contains("Visible reasoning"))
        }
        fixture.preferences.value = ChatPreferences(showReasoning = true)
        fixture.template.value = fixture.template.value.copy(includeReasoning = false, includeMoodBlock = false)
        for (format in listOf(ExportFormat.HTML, ExportFormat.MARKDOWN)) {
            val disabled = checkNotNull(fixture.preview(format))
            assertFalse(disabled.includesReasoning)
            assertFalse(disabled.includesMood)
            assertFalse(checkNotNull(disabled.renderedText).contains("Visible reasoning"))
        }
        fixture.assertNoAudit()
    }

    @Test
    fun plainTextAndPdfKeepTheirExistingFormatCapabilities() = runTest {
        val fixture = Fixture()
        val plain = checkNotNull(fixture.preview(ExportFormat.PLAIN_TEXT))
        val pdf = checkNotNull(fixture.preview(ExportFormat.PDF))

        for (preview in listOf(plain, pdf)) {
            assertEquals(preview.sessionTitle, preview.exportTitle)
            assertNull(preview.modelName)
            assertFalse(preview.includesMood)
            assertFalse(preview.includesReasoning)
            assertFalse(preview.includesTokenCount)
            assertEquals(0, preview.inlineImageCount)
            assertEquals(0, preview.imageLinkCount)
        }
        assertFalse(plain.includesTimestamp)
        assertTrue(pdf.includesTimestamp)
        assertEquals(0, plain.attachmentCount)
        assertEquals(1, pdf.attachmentCount)
        val text = checkNotNull(plain.renderedText)
        listOf("Selected conversation", "Selected prompt", "Selected reply").forEach { assertTrue(it in text) }
        listOf("Visible reasoning", "Visible mood", "private metadata", "Model for this export", "Custom export title")
            .forEach { assertFalse(it in text) }
        assertFalse(checkNotNull(plain.renderedText).contains("Visible reasoning"))
        assertNull(pdf.renderedText)
        assertTrue(pdf.pdfMessages.none { it.reasoning != null || it.mood != null || "private card payload" in it.content })
        fixture.assertNoAudit()
    }

    @Test
    fun textAttachmentUsesTheActualUtf8DispatchThreshold() = runTest {
        val fixture = Fixture()
        fixture.messages = fixture.messages.map { if (it.id == fixture.reply.id) it.copy(content = "界".repeat(33_000)) else it }
        val plain = checkNotNull(fixture.preview(ExportFormat.PLAIN_TEXT))
        val markdown = checkNotNull(fixture.preview(ExportFormat.MARKDOWN))

        for (preview in listOf(plain, markdown)) {
            val text = checkNotNull(preview.renderedText)
            assertTrue(text.length < 96 * 1024)
            assertTrue(text.encodeToByteArray().size > 96 * 1024)
            assertEquals(1, preview.attachmentCount)
        }
        fixture.assertNoAudit()
    }

    @Test
    fun changedTemplateAuthorizationOrSessionNeverHandsOff() = runTest {
        val fixture = Fixture()
        val preview = checkNotNull(fixture.preview(ExportFormat.MARKDOWN))
        val context = mockk<Context>()
        var handoffs = 0
        val handOff: (android.content.Intent) -> Boolean = {
            handoffs++
            true
        }
        val hidden = fixture.state.copy(chatPreferences = ChatPreferences(showReasoning = false))
        val other = fixture.state.copy(currentSessionId = "different")
        val differentModel = fixture.state.copy(selectedModelId = "different")

        for (state in listOf(hidden, other, differentModel)) {
            assertFalse(
                fixture.coordinator.prepareSessionShare(context, preview, {
                    fixture.coordinator.isSessionShareStateCurrent(preview, state)
                }, handOff),
            )
        }
        assertFalse(fixture.coordinator.prepareSessionShare(context, preview, { false }, handOff))
        fixture.preferences.value = ChatPreferences(showReasoning = false)
        assertFalse(fixture.coordinator.prepareSessionShare(context, preview, { true }, handOff))
        assertFalse(checkNotNull(fixture.preview(ExportFormat.HTML)).includesReasoning)
        fixture.preferences.value = ChatPreferences(showReasoning = true)
        fixture.template.value = fixture.template.value.copy(includeModelName = false)
        assertFalse(fixture.coordinator.prepareSessionShare(context, preview, { true }, handOff))
        assertNull(fixture.coordinator.previewSessionShare(fixture.request, fixture.state, ExportFormat.MARKDOWN, preview.template))
        assertEquals(0, handoffs)
        fixture.assertNoAudit()
    }

    @Test
    fun editDeletionRenameOrMissingSelectedVersionInvalidatesRatherThanFallingBack() = runTest {
        val fixture = Fixture()
        val originalSession = checkNotNull(fixture.session)
        val originalMessages = fixture.messages
        val preview = checkNotNull(fixture.preview(ExportFormat.HTML))
        fixture.messages = originalMessages.map { if (it.id == fixture.reply.id) it.copy(content = "Edited") else it }
        assertFalse(fixture.coordinator.isSharePreviewCurrent(preview) { true })

        fixture.messages = originalMessages.filterNot { it.id == fixture.reply.id }
        assertNull(fixture.preview(ExportFormat.HTML))
        assertFalse(fixture.coordinator.isSharePreviewCurrent(preview) { true })

        fixture.messages = originalMessages
        fixture.session = originalSession.copy(title = "Renamed")
        assertFalse(fixture.coordinator.isSharePreviewCurrent(preview) { true })
        fixture.session = originalSession.copy(deletedAt = 5_000L)
        assertNull(fixture.preview(ExportFormat.HTML))
        assertFalse(fixture.coordinator.isSharePreviewCurrent(preview) { true })
        fixture.assertNoAudit()
    }

    @Test
    fun enabledTemplateDoesNotClaimBlankOrFilteredFields() = runTest {
        val fixture = Fixture()
        fixture.messages = fixture.messages.map {
            if (it.id == fixture.reply.id) it.copy(mood = " ", reasoning = "<think>hidden block</think>") else it
        }
        val preview = checkNotNull(fixture.preview(ExportFormat.MARKDOWN))
        val rendered = checkNotNull(preview.renderedText)
        assertFalse(preview.includesMood)
        assertFalse(preview.includesReasoning)
        assertFalse(rendered.contains("hidden block"))
        fixture.assertNoAudit()
    }

    @Test
    fun confirmedTextHandsOffExactlyThePreviewedBytesAndAuditsOnlyTheFormat() = runTest {
        val fixture = Fixture()
        val preview = checkNotNull(fixture.preview(ExportFormat.MARKDOWN))
        val context = mockk<Context>()
        val intent = mockk<Intent>()
        every { context.getString(R.string.chat_share_subject) } returns "Subject"
        mockkObject(ShareIntentHelper)
        try {
            every {
                ShareIntentHelper.buildTextOrFileIntent(
                    context, "text/markdown", checkNotNull(preview.renderedText), "Subject", "Mulin-chat", "md",
                )
            } returns intent
            val sent = mutableListOf<Intent>()
            assertTrue(
                fixture.coordinator.prepareSessionShare(context, preview, { true }) {
                    sent += it
                    true
                },
            )
            assertEquals(listOf(intent), sent)
            fixture.assertMarkdownAudit()
        } finally {
            unmockkObject(ShareIntentHelper)
        }
    }

    @Test
    fun cancelWhileAFileIsPreparedDiscardsItWithoutChooserOrAudit() = runTest {
        val fixture = Fixture()
        val preview = checkNotNull(fixture.preview(ExportFormat.HTML))
        val context = mockk<Context>()
        val intent = mockk<Intent>()
        val temporary = kotlin.io.path.createTempFile("ux89-share-test", ".html").toFile()
        var current = true
        every { context.getString(R.string.chat_share_subject) } returns "Subject"
        mockkObject(ShareIntentHelper)
        try {
            every { ShareIntentHelper.writeShareFile(context, "Mulin-chat", "html", any()) } returns temporary
            every { ShareIntentHelper.buildFileIntent(context, temporary, "text/html", "Subject") } answers {
                current = false
                intent
            }
            assertFalse(
                fixture.coordinator.prepareSessionShare(context, preview, { current }) {
                    error("A cancelled preview must never reach the chooser")
                },
            )
            assertFalse(temporary.exists())
            fixture.assertNoAudit()
        } finally {
            unmockkObject(ShareIntentHelper)
            temporary.delete()
        }
    }

    @Test
    fun failedHtmlIntentUsesPreviewBytesAndDeletesThePreparedFile() = runTest {
        val fixture = Fixture()
        val preview = checkNotNull(fixture.preview(ExportFormat.HTML))
        val expected = checkNotNull(preview.renderedText).encodeToByteArray()
        val context = mockk<Context>()
        val temporary = kotlin.io.path.createTempFile("ux89-share-failed", ".html").toFile()
        every { context.getString(R.string.chat_share_subject) } returns "Subject"
        mockkObject(ShareIntentHelper)
        try {
            every { ShareIntentHelper.writeShareFile(context, "Mulin-chat", "html", any()) } answers {
                assertArrayEquals(expected, arg<ByteArray>(3))
                temporary
            }
            every { ShareIntentHelper.buildFileIntent(context, temporary, "text/html", "Subject") } throws IOException("No URI")
            val result = runCatching {
                fixture.coordinator.prepareSessionShare(context, preview, { true }) {
                    error("A failed file intent must never reach the chooser")
                }
            }

            assertTrue(result.exceptionOrNull() is IOException)
            assertFalse(temporary.exists())
            fixture.assertNoAudit()
        } finally {
            unmockkObject(ShareIntentHelper)
            temporary.delete()
        }
    }

    private class Fixture {
        var session: SessionEntity? = SessionEntity(id = "selected", title = "Selected conversation", createdAt = 1, updatedAt = 1)
        private val originalSession = checkNotNull(session)
        val template = MutableStateFlow(
            ShareTemplateConfig(
                includeTimestamp = false,
                includeModelName = true,
                includeMoodBlock = true,
                includeReasoning = true,
                includeTokenCount = true,
                format = "html",
                customTitle = "Custom export title",
            ),
        )
        val preferences = MutableStateFlow(ChatPreferences(showReasoning = true))
        private val history = UIMessage(role = MessageRole.USER, content = "History page", createdAt = 1)
        private val prompt = UIMessage(
            role = MessageRole.USER,
            content = "Selected prompt",
            createdAt = 2,
            parentMessageId = history.id.toString(),
        )
        val reply = UIMessage(
            role = MessageRole.ASSISTANT,
            content = "<think>private metadata</think>\n\nSelected reply\n\n```a2ui\nprivate card payload\n```",
            mood = "Visible mood",
            reasoning = "Visible reasoning",
            thinkingSignature = "secret-signature",
            imageBase64List = listOf("YQ=="),
            imageUrls = listOf("https://example.invalid/a", "https://example.invalid/b"),
            createdAt = 3,
            variantGroupId = "versions",
            parentGroupId = prompt.id.toString(),
        )
        private val otherReply = reply.copy(
            id = Uuid.random(),
            content = "Unselected reply",
            reasoning = "Unselected reasoning",
            variantIndex = 1,
        )
        var messages = listOf(history, prompt, reply, otherReply)
        val state = ChatUiState(
            sessionState = ChatSessionState(currentSessionId = originalSession.id, sessions = listOf(originalSession)),
            providers = listOf(
                ProviderConfig("provider", "Provider", models = listOf(Model("model", "Model for this export", "provider"))),
            ),
            activeProviderId = "provider",
            selectedModelId = "model",
            chatPreferences = ChatPreferences(showReasoning = true),
        )
        val request = ChatSessionExportRequest(
            originalSession.id,
            originalSession.title,
            1,
            1,
            ConversationTree.build(listOf(prompt, reply, otherReply)).selectAssistantVariant(prompt.id.toString(), "versions", 0),
        )
        private val settings = mockk<SettingsRepository> {
            every { shareTemplateFlow } returns template
            every { chatPreferencesFlow } returns preferences
        }
        private val repository = mockk<SessionRepository> {
            coEvery { getSessionById(originalSession.id) } answers { session }
            coEvery { readMessagesForExport(originalSession.id) } answers { messages }
        }
        private val audit = mockk<AuditLogger>(relaxed = true)
        val coordinator = ChatExportCoordinator(mockk(), settings, repository, audit)

        suspend fun preview(format: ExportFormat, state: ChatUiState = this.state): ChatSessionSharePreview? =
            coordinator.previewSessionShare(request, state, format, template.value)

        fun assertNoAudit() = verify(exactly = 0) { audit.log(any(), any(), any(), any(), any()) }

        fun assertMarkdownAudit() = verify(exactly = 1) {
            audit.log("user_action", "export_session", originalSession.id, mapOf("format" to "markdown"))
        }
    }
}
