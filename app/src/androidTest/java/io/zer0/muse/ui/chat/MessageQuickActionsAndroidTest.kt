package io.zer0.muse.ui.chat

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.artifact.ArtifactChecklist
import io.zer0.muse.data.artifact.ArtifactChecklistItem
import io.zer0.muse.data.artifact.ArtifactRepository
import io.zer0.muse.data.artifact.replyChecklistId
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.artifact.ArtifactOpenHost
import io.zer0.muse.ui.settings.QuickActionsSettingsPage
import io.zer0.muse.ui.settings.SETTINGS_SCROLL_CONTAINER_TAG
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class MessageQuickActionsAndroidTest {
    @get:Rule val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun reorderRemoveAllAndResetUseTheSavedSettings() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("messageActionsFixture") == "true")
        val settings = GlobalContext.get().get<SettingsRepository>()
        val original = runBlocking { settings.getChatPreferences() }
        try {
            runBlocking {
                settings.updateChatPreferences { it.copy(
                    quickActionOrderCustomized = true,
                    quickActionOrder = listOf(QuickAction.COPY.id, QuickAction.TRANSLATE.id),
                ) }
            }
            var showing by mutableStateOf(true)
            compose.setContent { MuseTheme { if (showing) QuickActionsSettingsPage(onBack = {}) } }

            openOptions(QuickAction.COPY)
            compose.onNodeWithText(context.getString(R.string.agent_directives_move_up)).assertDoesNotExist()
            tapMenu(R.string.agent_directives_move_down)
            awaitOrder(settings, QuickAction.TRANSLATE, QuickAction.COPY)
            openOptions(QuickAction.COPY)
            tapMenu(R.string.agent_directives_move_up)
            awaitOrder(settings, QuickAction.COPY, QuickAction.TRANSLATE)
            openOptions(QuickAction.COPY)
            tapMenu(R.string.settings_chat_quick_remove)
            awaitOrder(settings, QuickAction.TRANSLATE)
            openOptions(QuickAction.TRANSLATE)
            tapMenu(R.string.settings_chat_quick_remove)
            awaitOrder(settings)
            assertTrue(runBlocking { settings.getChatPreferences().hasCustomQuickActions })

            compose.runOnIdle { showing = false }
            compose.waitForIdle()
            compose.runOnIdle { showing = true }
            compose.onNodeWithText(context.getString(R.string.settings_chat_quick_empty_hint)).assertIsDisplayed()
            tapMenu(R.string.common_copy)
            awaitOrder(settings, QuickAction.COPY)
            compose.onNodeWithText(context.getString(R.string.artifact_checklist_save_reply)).performScrollTo().performClick()
            awaitOrder(settings, QuickAction.COPY, QuickAction.CHECKLIST)
            compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToIndex(0)
            val checklistHint = context.getString(R.string.artifact_checklist_shortcut_hint)
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(checklistHint)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(checklistHint).assertIsDisplayed()
            tapMenu(R.string.settings_chat_quick_reset)
            compose.waitUntil(10_000) { runBlocking { settings.getChatPreferences().hasDefaultQuickActions() } }
            openOptions(QuickAction.COPY)
            compose.onNodeWithText(context.getString(R.string.agent_directives_move_down)).assertIsDisplayed()
        } finally {
            runBlocking {
                settings.updateChatPreferences { prefs -> prefs.copy(
                    quickActionOrderCustomized = original.quickActionOrderCustomized,
                    quickActionOrder = original.quickActionOrder,
                    quickActionCopy = original.quickActionCopy,
                    quickActionReasoning = original.quickActionReasoning,
                    quickActionTranslate = original.quickActionTranslate,
                    quickActionShare = original.quickActionShare,
                    quickActionRegenerate = original.quickActionRegenerate,
                    quickActionDelete = original.quickActionDelete,
                ) }
            }
        }
    }

    @Test
    fun shortcutsWrapAndHiddenActionsStayReachableFromTheMessageMenu() {
        val reasoning = "Reasoning fixture"
        val reply = UIMessage(role = MessageRole.ASSISTANT, content = "Assistant reply fixture", reasoning = reasoning)
        val question = UIMessage(role = MessageRole.USER, content = "User message fixture")
        var message by mutableStateOf(reply)
        var prefs by mutableStateOf(ChatPreferences(
            quickActionOrder = QuickAction.entries.map { it.id },
            quickActionOrderCustomized = true,
            showModelName = true,
        ))
        var copied = ""
        var edited = 0
        compose.setContent {
            MuseTheme {
                Box(Modifier.width(240.dp)) {
                    MessageBubble(
                        msg = message,
                        isStreaming = false,
                        isLastAssistant = message.role == MessageRole.ASSISTANT,
                        isTranslating = false,
                        onEdit = { edited++ },
                        onQuote = {},
                        onRegenerate = {},
                        onTranslate = {},
                        onCopyMessage = { copied = it },
                        onEnterMultiSelect = {},
                        modelName = "Recorded model fixture",
                        tokenStats = { Text("Token stats fixture") },
                        chatPrefs = prefs,
                    )
                }
            }
        }

        val copy = compose.onNodeWithContentDescription(context.getString(R.string.common_copy)).assertIsDisplayed()
        val more = compose.onNodeWithContentDescription(context.getString(R.string.action_more)).assertIsDisplayed()
        assertTrue(more.fetchSemanticsNode().boundsInRoot.top > copy.fetchSemanticsNode().boundsInRoot.top)
        compose.onNodeWithContentDescription(context.getString(R.string.message_quick_copy_reasoning)).performClick()
        assertEquals(reasoning, copied)

        compose.runOnIdle { prefs = prefs.copy(quickActionOrder = emptyList()) }
        copy.assertDoesNotExist()
        more.assertDoesNotExist()
        compose.onNodeWithText("Recorded model fixture").assertIsDisplayed()
        compose.onNodeWithText("Token stats fixture").assertIsDisplayed()

        compose.runOnIdle { message = question }
        compose.onNodeWithContentDescription(context.getString(R.string.common_edit)).assertDoesNotExist()
        compose.onNodeWithText(question.content).performTouchInput { longClick() }
        compose.onNodeWithContentDescription(context.getString(R.string.action_more)).performClick()
        compose.onNodeWithText(context.getString(R.string.chat_delete_message)).performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText(context.getString(R.string.chat_delete_message_confirm)).assertIsDisplayed()
        tapMenu(R.string.common_cancel)

        compose.runOnIdle { prefs = prefs.addQuickAction(QuickAction.EDIT) }
        compose.onNodeWithContentDescription(context.getString(R.string.common_edit)).performClick()
        assertEquals(1, edited)
    }

    @Test
    fun checklistMenusAndShortcutPreviewPersistAndReopenTheSameArtifact() {
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val repository = koin.get<ArtifactRepository>()
        val sessions = koin.get<SessionRepository>()
        val viewModel = koin.get<ChatViewModel>()
        val previousSession = viewModel.snapshot.currentSessionId
        val sessionId = UUID.randomUUID().toString()
        val question = UIMessage(role = MessageRole.USER, content = "What should I pack?")
        val message = UIMessage(
            role = MessageRole.ASSISTANT,
            content = "Trip fixture\n\n- Pack charger",
            parentGroupId = question.id.toString(),
        )
        val messageId = message.id.toString()
        val artifactId = replyChecklistId(messageId)
        var prefs by mutableStateOf(ChatPreferences(quickActionOrderCustomized = true))
        val source = runBlocking {
            database.sessionDao().insert(SessionEntity(sessionId, "Checklist test", 1, 1))
            sessions.appendMessage(sessionId, question)
            sessions.appendMessage(sessionId, message)
            requireNotNull(sessions.getMessageById(messageId))
        }
        try {
            compose.setContent {
                MuseTheme {
                    val artifacts by remember { repository.observeByMessage(messageId) }.collectAsStateWithLifecycle(emptyList())
                    MessageBubble(
                        msg = message,
                        isStreaming = false,
                        isLastAssistant = true,
                        isTranslating = false,
                        onEdit = {},
                        onQuote = {},
                        onRegenerate = {},
                        onTranslate = {},
                        onSaveChecklist = { viewModel.prepareReplyChecklist(messageId) },
                        artifacts = artifacts,
                        chatPrefs = prefs,
                    )
                    ChatSheetHost(
                        sheetState = remember { ChatSheetState() },
                        viewModel = viewModel,
                        knowledgeDocs = emptyList(),
                        onLaunchSystemSpeech = {},
                        ioScope = rememberCoroutineScope(),
                        onOpenPromptTemplateManager = {},
                    )
                }
            }
            compose.runOnIdle { viewModel.switchSession(sessionId) }
            compose.waitUntil(12_000) {
                effectiveChatSessionId(viewModel.snapshot) == sessionId && !viewModel.snapshot.isSwitchingSession &&
                    viewModel.messages.value.any { it.id == message.id }
            }

            fun longPressReply() {
                compose.onNodeWithText("Trip fixture", substring = true, useUnmergedTree = true).performTouchInput { longClick() }
            }

            val saveShortcut = compose.onNodeWithText(context.getString(R.string.artifact_checklist_save_reply))
            saveShortcut.assertDoesNotExist()
            longPressReply()
            saveShortcut.assertIsDisplayed().performClick()
            val title = hasSetTextAction() and hasText(context.getString(R.string.artifact_type_checklist))
            val items = hasSetTextAction() and hasText("Pack charger", substring = true)
            compose.onNode(title).assertIsDisplayed()
            compose.onNode(items).assertIsDisplayed()
            compose.onNodeWithText(context.getString(R.string.artifact_checklist_save_location)).assertIsDisplayed()
            assertNull(runBlocking { repository.getById(artifactId) })
            tapMenu(R.string.common_cancel)
            assertNull(runBlocking { repository.getById(artifactId) })

            compose.runOnIdle { prefs = prefs.addQuickAction(QuickAction.CHECKLIST) }
            saveShortcut.assertIsDisplayed().performClick()
            compose.onNode(title).performTextReplacement("Packing for the trip")
            compose.onNode(items).performTextReplacement("- [x] Pack phone")
            tapMenu(R.string.common_save)
            compose.waitUntil(5_000) { viewModel.snapshot.selectedArtifact?.id == artifactId }
            val savedTitle = compose.onNode(hasText("Packing for the trip") and hasAnyAncestor(isDialog()))
            savedTitle.assertIsDisplayed()
            compose.onNodeWithText(context.getString(R.string.artifact_checklist_progress, 1, 1)).assertIsDisplayed()
            val stored = requireNotNull(runBlocking { repository.getById(artifactId) })
            val item = requireNotNull(ArtifactChecklist.decode(stored.content)).versions.single().items.single()
            assertTrue(item.checked)
            assertEquals("Pack phone", item.text)
            compose.onNode(hasText("Pack phone") and hasAnyAncestor(isDialog())).performClick()
            compose.waitUntil(5_000) {
                runBlocking { repository.getById(artifactId) }?.content != stored.content
            }
            val updated = requireNotNull(runBlocking { repository.getById(artifactId) })
            val versions = requireNotNull(ArtifactChecklist.decode(updated.content)).versions
            assertEquals(listOf(true, false), versions.map { it.items.single().checked })
            val remainingProgress = context.getString(R.string.artifact_checklist_progress, 0, 1)
            compose.waitUntil(5_000) { compose.onAllNodes(hasText(remainingProgress)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(remainingProgress).assertIsDisplayed()
            tapMenu(R.string.artifact_checklist_compare)
            compose.onNodeWithText(context.getString(R.string.artifact_checklist_reopened)).assertIsDisplayed()
            compose.onNodeWithText(context.getString(R.string.artifact_checklist_added)).assertDoesNotExist()
            compose.onNodeWithText(context.getString(R.string.artifact_checklist_removed)).assertDoesNotExist()

            compose.onNodeWithText(context.getString(R.string.artifact_checklist_source)).performScrollTo().performClick()
            compose.waitUntil(5_000) { viewModel.snapshot.targetMessageId == messageId }
            savedTitle.assertDoesNotExist()
            saveShortcut.assertDoesNotExist()
            val openChecklist = compose.onNodeWithText(context.getString(R.string.artifact_checklist_open))
            openChecklist.assertIsDisplayed().performClick()
            compose.waitUntil(5_000) { viewModel.snapshot.selectedArtifact?.id == artifactId }
            assertEquals(updated, runBlocking { repository.getById(artifactId) })

            val existingDraft = "Keep the text I was typing."
            compose.runOnIdle { viewModel.updateInput(existingDraft) }
            compose.onNodeWithText(context.getString(R.string.prompt_template_draft_append)).performScrollTo().performClick()
            compose.waitUntil(5_000) { viewModel.snapshot.selectedArtifact == null }
            assertEquals("$existingDraft\n\n- [ ] Pack phone", viewModel.snapshot.input)
            openChecklist.performClick()
            compose.waitUntil(5_000) { viewModel.snapshot.selectedArtifact?.id == artifactId }

            tapMenu(R.string.artifact_checklist_source)
            compose.waitUntil(5_000) { viewModel.snapshot.selectedArtifact == null }
            compose.runOnIdle { viewModel.consumeTargetMessage() }
            compose.runOnIdle { prefs = prefs.removeQuickAction(QuickAction.CHECKLIST) }
            longPressReply()
            compose.onNodeWithContentDescription(context.getString(R.string.action_more)).performClick()
            compose.onNodeWithText(context.getString(R.string.artifact_checklist_open)).performScrollTo().performClick()
            compose.waitUntil(5_000) { viewModel.snapshot.selectedArtifact?.id == artifactId }
            assertEquals(updated, runBlocking { repository.getById(artifactId) })

            tapMenu(R.string.artifact_checklist_edit)
            val editor = compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
            val localEdits = "- [ ] Keep my unsaved change"
            editor.performTextReplacement(localEdits)
            val elsewhere = listOf(ArtifactChecklistItem("Updated elsewhere", checked = true))
            assertTrue(runBlocking { repository.saveChecklistVersion(updated, elsewhere) })
            val copyLabel = context.getString(R.string.artifact_checklist_copy_edit)
            compose.waitUntil(5_000) { compose.onAllNodes(hasText(copyLabel)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(context.getString(R.string.artifact_checklist_save_version)).assertIsNotEnabled()
            compose.onNodeWithText(copyLabel).performScrollTo().performClick()
            compose.runOnIdle {
                val clipboard = requireNotNull(context.getSystemService(ClipboardManager::class.java))
                assertEquals(localEdits, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
            }
            tapMenu(R.string.artifact_checklist_view_latest)
            compose.onNodeWithText("Updated elsewhere").assertIsDisplayed()

            runBlocking { database.messageDao().upsert(source.copy(deletedAt = 2)) }
            tapMenu(R.string.artifact_checklist_source)
            val unavailable = context.getString(R.string.artifact_checklist_source_unavailable)
            compose.waitUntil(5_000) { compose.onAllNodes(hasText(unavailable)).fetchSemanticsNodes().isNotEmpty() }
            savedTitle.assertIsDisplayed()
            assertNull(viewModel.snapshot.targetMessageId)
        } finally {
            compose.runOnIdle {
                viewModel.dismissArtifactViewer()
                viewModel.replyChecklistDraft.value?.let(viewModel::dismissReplyChecklist)
                previousSession?.let(viewModel::switchSession)
            }
            runBlocking {
                repository.delete(artifactId)
                database.messageDao().deleteById(messageId)
                database.sessionDao().deleteById(sessionId)
            }
        }
    }

    @Test
    fun usingChecklistInNewChatKeepsTheViewerOpenUntilTheDraftIsReady() {
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val repository = koin.get<ArtifactRepository>()
        val sessionId = UUID.randomUUID().toString()
        val source = MessageEntity(UUID.randomUUID().toString(), sessionId, MessageRole.ASSISTANT.name, "- Pack charger", createdAt = 1)
        val firstAttempt = CompletableDeferred<Boolean>()
        val insertions = mutableListOf<String>()
        var dismissed by mutableStateOf(false)
        try {
            val artifact = runBlocking {
                database.sessionDao().insert(SessionEntity(sessionId, "Draft fixture", 1, 1))
                database.messageDao().upsert(source)
                requireNotNull(repository.createChecklist(source, "Packing list", ArtifactChecklist.initialItems(source.content), ProcessWriteGate.generation))
            }
            compose.setContent {
                MuseTheme {
                    ArtifactOpenHost(
                        artifact = artifact.takeUnless { dismissed },
                        onDismiss = { dismissed = true },
                        checklistDraftLabel = R.string.artifact_checklist_use_in_new_chat,
                        onUseChecklistDraft = { markdown ->
                            insertions += markdown
                            if (insertions.size == 1) firstAttempt.await() else true
                        },
                    )
                }
            }

            val use = compose.onNodeWithText(context.getString(R.string.artifact_checklist_use_in_new_chat))
            use.assertIsDisplayed().performClick().assertIsNotEnabled()
            compose.onNodeWithText("Packing list").assertIsDisplayed()
            compose.onNodeWithText(context.getString(R.string.common_close)).assertDoesNotExist()
            compose.runOnIdle { assertEquals(listOf("- [ ] Pack charger"), insertions) }

            firstAttempt.complete(false)
            val error = context.getString(R.string.artifact_checklist_draft_failed)
            compose.waitUntil(5_000) { compose.onAllNodes(hasText(error)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(error).assertIsDisplayed()
            use.performClick()
            compose.waitUntil(5_000) { dismissed }
            compose.onNodeWithText("Packing list").assertDoesNotExist()
            compose.runOnIdle { assertEquals(List(2) { "- [ ] Pack charger" }, insertions) }
        } finally {
            firstAttempt.cancel()
            runBlocking { database.sessionDao().deleteById(sessionId) }
        }
    }

    private fun openOptions(action: QuickAction) {
        val label = context.getString(R.string.settings_chat_quick_options, context.getString(action.labelRes))
        compose.onNodeWithContentDescription(label).performScrollTo().performClick()
    }

    private fun tapMenu(label: Int) = compose.onNodeWithText(context.getString(label)).performClick()

    private fun awaitOrder(settings: SettingsRepository, vararg actions: QuickAction) {
        compose.waitUntil(10_000) { runBlocking { settings.getChatPreferences().quickActionsInSettings() == actions.toList() } }
    }
}
