package io.zer0.muse.ui.chat

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.artifact.ArtifactRepository
import io.zer0.muse.data.artifact.PresentationDeck
import io.zer0.muse.data.artifact.PresentationSlide
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.ui.artifact.ArtifactPresentationDialog
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipFile

@RunWith(AndroidJUnit4::class)
class ReplyPresentationDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun exportsAnEditedPresentationThroughSystemPicker() {
        val name = InstrumentationRegistry.getArguments().getString("presentationPickerFixture").orEmpty()
        assumeTrue(name.matches(Regex("muse-picker-[a-z0-9-]+")))
        val context = ApplicationProvider.getApplicationContext<Context>()
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val repository = koin.get<ArtifactRepository>()
        val sessionId = UUID.randomUUID().toString()
        val deck = PresentationDeck(name, listOf(PresentationSlide("First page"), PresentationSlide("Second page", "From the editor")))
        val artifact = deck.asReplyArtifact(sessionId, UUID.randomUUID().toString())
        runBlocking {
            database.sessionDao().insert(SessionEntity(sessionId, "Picker fixture", 1, 1))
            repository.upsert(artifact)
        }
        try {
            compose.setContent {
                MuseTheme { ArtifactPresentationDialog(artifact, onDismiss = {}, onOpenSource = null) }
            }
            compose.onNodeWithText(context.getString(R.string.deck_next)).performSemanticsAction(SemanticsActions.OnClick)
            compose.onNode(hasSetTextAction() and hasText("From the editor")).performTextReplacement("Uncommitted edit from Muse")
            compose.onNodeWithText(context.getString(R.string.deck_export)).performScrollTo()
                .performSemanticsAction(SemanticsActions.OnClick)
            val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
            compose.waitUntil(10_000) {
                val root = automation.rootInActiveWindow ?: return@waitUntil false
                if (root.packageName?.toString()?.endsWith(".documentsui") != true) return@waitUntil false
                val matchingName = root.findAccessibilityNodeInfosByViewId("android:id/title")
                    .any { it.text?.toString() == io.zer0.muse.ui.artifact.artifactExportFileName(name, ".pptx") }
                matchingName && root.findAccessibilityNodeInfosByViewId("android:id/button1").singleOrNull()
                    ?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
            }
            compose.waitUntil(10_000) {
                automation.rootInActiveWindow?.packageName?.toString() == context.packageName &&
                    runCatching {
                        compose.onAllNodes(hasText(context.getString(R.string.deck_exported))).fetchSemanticsNodes().isNotEmpty()
                    }.getOrDefault(false)
            }
            assertEquals(artifact, runBlocking { repository.getById(artifact.id) })
        } finally {
            runBlocking { database.sessionDao().deleteById(sessionId) }
        }
    }

    @Test
    fun previewAndExportDoNotSaveTheDraftAndFirstSaveKeepsTheCurrentSlide() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val repository = koin.get<ArtifactRepository>()
        val viewModel = koin.get<ChatViewModel>()
        val previousSession = viewModel.snapshot.currentSessionId
        val sessionId = UUID.randomUUID().toString()
        val message = UIMessage(role = MessageRole.ASSISTANT, content = "# Trip fixture\n\n- Ticket\n\n## Travel\n\n1、Pack charger")
        val messageId = message.id.toString()
        val source = MessageEntity(messageId, sessionId, MessageRole.ASSISTANT.name, message.content, createdAt = 1)
        val export = File.createTempFile("muse-presentation-", ".pptx", context.cacheDir)
        val destinations = ArrayDeque(listOf(Uri.fromFile(File(export, "invalid.pptx")), Uri.fromFile(export)))
        val pickerRequests = AtomicInteger()
        val filePicker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int,
                    contract: ActivityResultContract<I, O>,
                    input: I,
                    options: ActivityOptionsCompat?,
                ) {
                    assertEquals(Intent.ACTION_CREATE_DOCUMENT, contract.createIntent(context, input).action)
                    pickerRequests.incrementAndGet()
                    val destination = destinations.removeFirst()
                    Handler(Looper.getMainLooper()).post {
                        dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(destination))
                    }
                }
            }
        }
        fun label(res: Int) = context.getString(res)
        fun tap(res: Int) = compose.onNodeWithText(label(res)).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        fun waitForText(res: Int) = compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(label(res))).fetchSemanticsNodes().isNotEmpty()
        }
        fun openFromMenu(res: Int) {
            // The saved artifact card repeats the title. The slide body belongs only to the message.
            compose.doubleTapMessageBody("Pack charger", substring = true)
            compose.tapChatSheetAction(label(res))
        }

        runBlocking {
            database.sessionDao().insert(SessionEntity(sessionId, "Presentation test", 1, 1))
            database.messageDao().upsert(source)
        }
        try {
            compose.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides filePicker) {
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
                            onSavePresentation = { viewModel.prepareReplyPresentation(messageId) },
                            artifacts = artifacts,
                            chatPrefs = ChatPreferences(quickActionOrderCustomized = true),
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
            }
            compose.runOnIdle { viewModel.switchSession(sessionId) }
            compose.waitUntil(10_000) { effectiveChatSessionId(viewModel.snapshot) == sessionId }
            openFromMenu(R.string.deck_create_from_reply)
            waitForText(R.string.deck_draft_title)
            compose.onNodeWithContentDescription(label(R.string.action_back)).performClick()
            compose.onNodeWithText(label(R.string.deck_draft_title)).assertDoesNotExist()
            assertNull(runBlocking { repository.replyPresentation(sessionId, messageId) })

            openFromMenu(R.string.deck_create_from_reply)
            waitForText(R.string.deck_draft_title)
            tap(R.string.deck_next)
            compose.onNode(hasSetTextAction() and hasText("Pack charger", substring = true))
                .performTextReplacement("Pack phone and ticket")
            tap(R.string.deck_export)
            assertEquals(1, pickerRequests.get())
            waitForText(R.string.media_deck_incomplete)
            assertEquals(0L, export.length())
            assertNull(runBlocking { repository.replyPresentation(sessionId, messageId) })
            compose.onNode(hasSetTextAction() and hasText("Pack phone and ticket")).performScrollTo().assertIsDisplayed()
            tap(R.string.deck_export)
            assertEquals(2, pickerRequests.get())
            waitForText(R.string.deck_exported)
            ZipFile(export).use { file ->
                val secondPage = file.getInputStream(file.getEntry("ppt/slides/slide2.xml")).bufferedReader().use { it.readText() }
                assertTrue(secondPage.contains("Pack phone and ticket"))
            }
            assertNull(runBlocking { repository.replyPresentation(sessionId, messageId) })

            tap(R.string.common_save)
            waitForText(R.string.deck_saved)
            val page = context.getString(R.string.deck_page, 2, 2)
            compose.onNodeWithText(page).performScrollTo().assertIsDisplayed()
            val saved = requireNotNull(runBlocking { repository.replyPresentation(sessionId, messageId) })
            assertEquals("Pack phone and ticket", requireNotNull(PresentationDeck.decode(saved.content)).slides[1].body)

            compose.onNodeWithContentDescription(label(R.string.action_back)).performClick()
            compose.onNodeWithText(label(R.string.deck_saved)).assertDoesNotExist()
            openFromMenu(R.string.deck_open_existing)
            compose.waitUntil(5_000) { viewModel.snapshot.selectedArtifact?.id == saved.id }
            runBlocking { database.messageDao().upsert(source.copy(deletedAt = 2)) }
            compose.onNode(hasText(label(R.string.deck_open_source)) and hasAnyAncestor(isDialog())).performClick()
            waitForText(R.string.deck_source_unavailable)
            assertEquals(saved, runBlocking { repository.replyPresentation(sessionId, messageId) })

            compose.onAllNodes(hasSetTextAction() and hasText(saved.title))[0].performScrollTo().performTextReplacement("Local title")
            assertTrue(runBlocking { repository.rename(saved.id, "Remote title") })
            waitForText(R.string.deck_conflict)
            tap(R.string.deck_reload)
            waitForText(R.string.media_reload_warning)
            compose.onNodeWithText(label(R.string.common_cancel)).performClick()
            compose.onNode(hasSetTextAction() and hasText("Local title")).performScrollTo().assertIsDisplayed()
            assertEquals("Remote title", runBlocking { repository.replyPresentation(sessionId, messageId) }?.title)
        } finally {
            compose.runOnIdle {
                viewModel.dismissArtifactViewer()
                viewModel.replyPresentationDraft.value?.let(viewModel::dismissReplyPresentation)
                previousSession?.let(viewModel::switchSession)
            }
            runBlocking {
                database.messageDao().deleteById(messageId)
                database.sessionDao().deleteById(sessionId)
            }
            export.delete()
        }
    }
}
