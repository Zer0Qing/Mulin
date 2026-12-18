package io.zer0.muse.ui.settings

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.net.Uri
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.muse.R
import io.zer0.muse.feedback.AndroidFeedbackAttachmentStore
import io.zer0.muse.feedback.DebugLogAttachResult
import io.zer0.muse.feedback.FeedbackAttachment
import io.zer0.muse.feedback.FeedbackAttachmentKind
import io.zer0.muse.feedback.FeedbackContent
import io.zer0.muse.feedback.FeedbackController
import io.zer0.muse.feedback.FeedbackDraftPersistence
import io.zer0.muse.feedback.FeedbackEmailLaunchResult
import io.zer0.muse.feedback.FeedbackSendResult
import io.zer0.muse.feedback.FeedbackSender
import io.zer0.muse.feedback.FeedbackSubmission
import io.zer0.muse.feedback.FeedbackType
import io.zer0.muse.feedback.StoredFeedbackDraft
import io.zer0.muse.feedback.feedbackSha256
import io.zer0.muse.ui.theme.MuseDialogSizes
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class FeedbackStatusDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun narrowImeShowsReceiptAndKeepsEditorFocused() = withFixture(FeedbackType.EXPERIENCE) { fixture ->
        compose.runOnUiThread {
            WindowCompat.setDecorFitsSystemWindows(compose.activity.window, false)
            compose.activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        showPage(fixture, narrow = true)
        val original = (1..12).joinToString("\n") { "Synthetic line $it" }
        val revised = "$original\nNew edit"
        val editor = compose.onNode(
            hasSetTextAction() and hasContentDescription(text(R.string.feedback_message_label)),
            useUnmergedTree = true,
        )
        editor.performClick()
        editor.performTextReplacement(original)
        assertImeVisible()
        compose.onNodeWithTag("feedback-send").performTouchInput { click() }
        assertEquals(original, fixture.sender.request().content.message)
        compose.onNodeWithTag("feedback-send").assertIsNotEnabled()
        compose.onNodeWithTag("feedback-status").assertDoesNotExist()

        editor.assertIsFocused().performTextReplacement(revised)
        fixture.sender.answer(FeedbackSendResult.Sent("synthetic-receipt"))
        waitForText(text(R.string.feedback_sent_kept_newer))
        compose.onNodeWithTag("feedback-status")
            .assertTextContains(text(R.string.feedback_sent_kept_newer))
            .assertIsDisplayed()
        assertImeVisible()
        editor.assertIsFocused().assertTextContains(revised)
        assertEquals(revised, fixture.controller.state.value.draft.message)
        compose.onNodeWithTag("feedback-send").assertIsEnabled()
        capture("01-narrow-ime-receipt-new-edit")
    }

    @Test
    fun attachmentErrorIsInlineThenThreeImagesAndLogSendWithoutText() = withFixture(FeedbackType.ISSUE) { fixture ->
        val broken = fixture.directory.resolve("synthetic-broken.png").apply { writeText("invalid image") }
        val pictures = List(3) { index -> fixture.screenshot(index) }
        var selection = listOf(Uri.fromFile(broken))
        showPage(
            fixture,
            selectScreenshots = { selected -> selected(selection) },
            createDebugLog = { DebugLogAttachResult.Added(fixture.logFile()) },
        )
        val addImage = compose.onNodeWithTag("feedback-add-screenshot")
        addImage.performScrollTo().performClick()
        waitForTag("feedback-attachment-notice")
        compose.onNodeWithTag("feedback-attachment-notice").assertIsDisplayed()
        compose.onNodeWithTag("feedback-status").assertDoesNotExist()
        capture("02-inline-attachment-error")

        selection = pictures.map(Uri::fromFile)
        addImage.performClick()
        waitForTag("feedback-screenshot-3")
        val addLog = compose.onNodeWithTag("feedback-add-debug-log")
        addLog.performScrollTo().performClick()
        waitForText(text(R.string.feedback_close))
        compose.onNodeWithText(text(R.string.feedback_close)).performClick()
        compose.onNodeWithTag("feedback-debug-log").performScrollTo().assertIsDisplayed()
        for (index in 1..3) compose.onNodeWithTag("feedback-screenshot-$index").assertExists()
        compose.onNodeWithTag("feedback-attachment-notice").assertDoesNotExist()
        capture("03-three-images-and-log")

        compose.onNodeWithTag("feedback-send").performClick()
        val sent = fixture.sender.request()
        assertEquals("", sent.content.message)
        assertEquals(
            listOf(
                FeedbackAttachmentKind.SCREENSHOT, FeedbackAttachmentKind.SCREENSHOT,
                FeedbackAttachmentKind.SCREENSHOT, FeedbackAttachmentKind.DEBUG_LOG,
            ),
            sent.content.attachments.map { it.kind },
        )
        fixture.sender.answer(FeedbackSendResult.Sent("synthetic-attachments"))
        waitForTag("feedback-status")
        compose.onNodeWithTag("feedback-status").assertIsDisplayed()
        compose.onNodeWithTag("feedback-screenshot-1").assertDoesNotExist()
        compose.onNodeWithTag("feedback-debug-log").assertDoesNotExist()
        capture("04-attachment-only-receipt")
    }

    @Test
    fun offlineStatusOffersMailAndSameIdRetryFromScrolledForm() = withFixture(FeedbackType.ISSUE) { fixture ->
        val original = "Synthetic offline draft"
        fixture.drafts.active = StoredFeedbackDraft(message = original)
        showPage(fixture, narrow = true)
        compose.onNodeWithTag("feedback-contact").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("feedback-send").performClick()
        val first = fixture.sender.request()
        fixture.sender.answer(FeedbackSendResult.Offline)
        waitForText(text(R.string.feedback_offline))
        compose.onNodeWithTag("feedback-status").assertTextContains(text(R.string.feedback_offline)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.feedback_retry)).assertIsDisplayed()
        compose.onNodeWithTag("feedback-email").assertIsDisplayed()
        capture("05-offline-retry-and-mail")

        compose.onNodeWithTag("feedback-email").performClick()
        assertEquals(first.content, awaitMailEvent("offline mail launch", fixture.mail))
        waitForText(text(R.string.feedback_email_opened))
        compose.onNodeWithTag("feedback-status").assertTextContains(text(R.string.feedback_email_opened)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.feedback_offline)).assertDoesNotExist()
        assertEquals(original, fixture.controller.state.value.draft.message)
        capture("06-email-action-keeps-draft")

        compose.onNodeWithTag("feedback-send").performClick()
        assertEquals(first, fixture.sender.request())
        compose.onNodeWithTag("feedback-status").assertDoesNotExist()
        fixture.sender.answer(FeedbackSendResult.Sent("synthetic-retry"))
        waitForTag("feedback-status")
        compose.onNodeWithTag("feedback-status").assertIsDisplayed()
        compose.onNodeWithTag("feedback-email").assertDoesNotExist()
        assertEquals(StoredFeedbackDraft(), fixture.controller.state.value.draft)
        capture("07-retry-receipt")
    }

    @Test
    fun uncertainWithAttachmentsKeepsWarningAndScopesMailToOriginalDraft() = withFixture(FeedbackType.ISSUE) { fixture ->
        val original = "Synthetic issue with three images and one log"
        val revised = "Synthetic updated issue"
        fixture.drafts.active = StoredFeedbackDraft(message = original)
        val pictures = List(3) { fixture.screenshot(it) }
        val launched = Channel<MailLaunch>(Channel.UNLIMITED)
        val allowLateReturn = CompletableDeferred<Unit>()
        val lateReturned = CompletableDeferred<Unit>()
        var calls = 0
        showPage(
            fixture = fixture,
            selectScreenshots = { selected -> selected(pictures.map(Uri::fromFile)) },
            createDebugLog = { DebugLogAttachResult.Added(fixture.logFile()) },
            onOpenEmail = { title, content, isCurrent ->
                try {
                    openFeedbackEmail(compose.activity, title, content, fixture.store, isCurrent) { body, files ->
                        calls++
                        val snap = fixture.mailFiles()
                        launched.send(MailLaunch(body, files.orEmpty(), snap))
                        when (calls) {
                            1 -> FeedbackEmailLaunchResult.OPENED
                            2 -> {
                                withContext(NonCancellable) { allowLateReturn.await() }
                                FeedbackEmailLaunchResult.FAILED
                            }
                            else -> error("Unexpected mail launch")
                        }
                    }
                } finally {
                    if (calls == 2) lateReturned.complete(Unit)
                }
            },
        )
        compose.onNodeWithTag("feedback-add-screenshot").performScrollTo().performClick()
        waitForTag("feedback-screenshot-3")
        compose.onNodeWithTag("feedback-add-debug-log").performScrollTo().performClick()
        waitForText(text(R.string.feedback_close))
        compose.onNodeWithText(text(R.string.feedback_close)).performClick()

        compose.onNodeWithTag("feedback-send").performClick()
        val first = fixture.sender.request()
        assertEquals(original, first.content.message)
        assertEquals(4, first.content.attachments.size)
        assertEquals("debug-log.txt", first.content.attachments.last().fileName)
        fixture.sender.answer(FeedbackSendResult.Uncertain)
        statusContains(R.string.feedback_uncertain)
        capture("08-attachment-failure-keeps-warning")

        compose.onNodeWithTag("feedback-email").performClick()
        val opened = awaitMailEvent("mail launch with three images and TXT", launched)
        assertEquals(4, opened.uris.size)
        assertEquals(first.content.attachments.associate { it.fileName to it.sha256 }, opened.files)
        assertTrue(opened.body.contains(original))
        statusContains(R.string.feedback_email_opened_with_attachments)
        statusContains(R.string.feedback_uncertain)
        capture("09-attachment-mail-and-uncertain")

        compose.onNodeWithTag("feedback-send").performClick()
        assertEquals(first, fixture.sender.request())
        fixture.sender.answer(FeedbackSendResult.Uncertain)
        statusContains(R.string.feedback_uncertain)
        compose.onNodeWithTag("feedback-email").performClick()
        try {
            val pending = awaitMailEvent("mail launch before removing an image", launched)
            assertEquals(opened.body, pending.body)
            assertEquals(opened.files, pending.files)
            assertEquals(opened.uris.size, pending.uris.size)

            messageEditor().performScrollTo().performTextReplacement(revised)
            val screenshot = compose.activity.getString(R.string.feedback_screenshot_number, 1)
            val remove = compose.activity.getString(R.string.feedback_remove_attachment, screenshot)
            compose.onNodeWithContentDescription(remove).performScrollTo().performClick()
            compose.waitUntil(10_000) {
                val draft = fixture.controller.state.value.draft
                draft.message == revised && draft.attachments.size == 3
            }
            assertEquals(first.content.attachments.drop(1), fixture.controller.state.value.draft.attachments)
            statusContains(R.string.feedback_previous_uncertain)
            compose.onNodeWithTag("feedback-send").assertIsEnabled()
        } finally {
            allowLateReturn.complete(Unit)
        }
        compose.waitUntil("mail callback returned after editing and removing an image", 5_000) { lateReturned.isCompleted }
        compose.waitForIdle()
        compose.onNodeWithTag("feedback-status").assertTextContains(text(R.string.feedback_previous_uncertain)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.feedback_email_failed), substring = true).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.feedback_email_opened_with_attachments), substring = true).assertDoesNotExist()
        capture("10-edited-and-removed-attachment")

        compose.onNodeWithTag("feedback-send").performClick()
        val edited = fixture.sender.request()
        assertNotEquals(first.requestId, edited.requestId)
        assertEquals(revised, edited.content.message)
        assertEquals(first.content.attachments.drop(1), edited.content.attachments)
        fixture.sender.answer(FeedbackSendResult.Sent("synthetic-edited-receipt"))
        waitForTag("feedback-status")
    }

    @Test
    fun unavailableMailCopiesTextThenEditCannotReviveItsNotice() = withFixture(FeedbackType.ISSUE) { fixture ->
        val original = "Synthetic clipboard fallback draft"
        fixture.drafts.active = StoredFeedbackDraft(message = original)
        val copied = Channel<String>(Channel.UNLIMITED)
        showPage(
            fixture = fixture,
            createDebugLog = { DebugLogAttachResult.Added(fixture.logFile()) },
            onOpenEmail = { title, content, isCurrent ->
                openFeedbackEmail(compose.activity, title, content, fixture.store, isCurrent) { body, files ->
                    assertEquals(1, files?.size)
                    copied.send(body)
                    FeedbackEmailLaunchResult.COPIED
                }
            },
        )
        compose.onNodeWithTag("feedback-add-debug-log").performScrollTo().performClick()
        waitForText(text(R.string.feedback_close))
        compose.onNodeWithText(text(R.string.feedback_close)).performClick()
        compose.onNodeWithTag("feedback-send").performClick()
        val sent = fixture.sender.request()
        fixture.sender.answer(FeedbackSendResult.Offline)
        statusContains(R.string.feedback_offline)

        compose.onNodeWithTag("feedback-email").performClick()
        assertTrue(awaitMailEvent("clipboard fallback with TXT", copied).contains(original))
        statusContains(R.string.feedback_email_copied_with_attachments)
        assertEquals(sent.content, fixture.controller.state.value.draft.content())
        assertTrue(fixture.mailFiles().isEmpty())
        val log = sent.content.attachments.single()
        assertEquals("debug-log.txt", log.fileName)
        val retained = runBlocking { fixture.store.readPreview(log) }
        assertEquals(log.sha256, feedbackSha256(checkNotNull(retained)))
        capture("11-no-mail-app-keeps-txt")

        messageEditor().performScrollTo().performTextReplacement("Temporary edit")
        statusContains(R.string.feedback_offline)
        messageEditor().performTextReplacement(original)
        statusContains(R.string.feedback_offline)
        compose.onNodeWithText(text(R.string.feedback_email_copied_with_attachments), substring = true).assertDoesNotExist()
        assertEquals(sent.requestId, fixture.controller.state.value.draft.pending?.requestId)
        assertEquals(sent.content, fixture.controller.state.value.draft.content())
    }

    @Test
    fun lateMailFromAnotherDraftDoesNotChangeCurrentForm() = withFixture(FeedbackType.ISSUE) { issue ->
        withFixture(FeedbackType.EXPERIENCE) { experience ->
            issue.drafts.active = StoredFeedbackDraft(message = "Synthetic first draft")
            experience.drafts.active = StoredFeedbackDraft(message = "Synthetic second draft")
            val current = mutableStateOf(issue)
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val returned = CompletableDeferred<Unit>()
            compose.setContent {
                MuseTheme {
                    val fixture = current.value
                    Form(fixture, null, { error("This case does not attach logs") }) { _, _, _ ->
                        started.complete(Unit)
                        try {
                            withContext(NonCancellable) { release.await() }
                            text(R.string.feedback_email_opened)
                        } finally {
                            returned.complete(Unit)
                        }
                    }
                }
            }
            compose.waitUntil(10_000) { issue.controller.state.value.loaded }
            compose.onNodeWithTag("feedback-send").performClick()
            val original = issue.sender.request()
            issue.sender.answer(FeedbackSendResult.Offline)
            statusContains(R.string.feedback_offline)
            compose.onNodeWithTag("feedback-email").performClick()
            try {
                compose.waitUntil("old draft mail launch", 5_000) { started.isCompleted }
                compose.runOnIdle { current.value = experience }
                compose.waitUntil(10_000) { experience.controller.state.value.loaded }
                messageEditor().assertTextContains("Synthetic second draft")
                compose.onNodeWithTag("feedback-status").assertDoesNotExist()
            } finally {
                release.complete(Unit)
            }
            compose.waitUntil("old draft mail callback returned after switching drafts", 5_000) { returned.isCompleted }
            compose.waitForIdle()
            compose.onNodeWithTag("feedback-status").assertDoesNotExist()

            compose.runOnIdle { current.value = issue }
            statusContains(R.string.feedback_offline)
            assertEquals(original.requestId, issue.controller.state.value.draft.pending?.requestId)
            assertEquals(original.content, issue.controller.state.value.draft.content())
        }
    }

    private fun messageEditor() = compose.onNode(
        hasSetTextAction() and hasContentDescription(text(R.string.feedback_message_label)),
        useUnmergedTree = true,
    )

    private fun statusContains(resource: Int) {
        val expected = text(resource)
        compose.waitUntil(10_000) { compose.onAllNodesWithText(expected, substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("feedback-status").assertTextContains(expected, substring = true).assertIsDisplayed()
    }

    private fun showPage(
        fixture: Fixture,
        narrow: Boolean = false,
        selectScreenshots: (((List<Uri>) -> Unit) -> Unit)? = null,
        createDebugLog: suspend () -> DebugLogAttachResult = { error("This case does not attach logs") },
        onOpenEmail: (suspend (String, FeedbackContent, () -> Boolean) -> String?)? = null,
    ) {
        compose.setContent {
            MuseTheme {
                if (narrow) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                        Box(Modifier.widthIn(max = MuseDialogSizes.maxWidth).fillMaxWidth().fillMaxHeight()) {
                            Form(fixture, selectScreenshots, createDebugLog, onOpenEmail)
                        }
                    }
                } else {
                    Form(fixture, selectScreenshots, createDebugLog, onOpenEmail)
                }
            }
        }
        compose.waitUntil(10_000) { fixture.controller.state.value.loaded }
    }

    @Composable
    private fun Form(
        fixture: Fixture,
        selectScreenshots: (((List<Uri>) -> Unit) -> Unit)?,
        createDebugLog: suspend () -> DebugLogAttachResult,
        onOpenEmail: (suspend (String, FeedbackContent, () -> Boolean) -> String?)? = null,
    ) {
        FeedbackPage(
            type = fixture.type,
            onBack = {},
            controller = fixture.controller,
            attachmentStore = fixture.store,
            scope = fixture.scope,
            openEmail = onOpenEmail ?: { _, content, _ ->
                fixture.mail.send(content)
                text(R.string.feedback_email_opened)
            },
            selectScreenshots = selectScreenshots,
            createDebugLog = createDebugLog,
        )
    }

    private fun <T : Any> awaitMailEvent(description: String, events: Channel<T>): T {
        var event: T? = null
        // Mail starts in a LaunchedEffect. Drive Compose frames while waiting for the actual callback.
        compose.waitUntil(description, 5_000) {
            val result = events.tryReceive()
            result.exceptionOrNull()?.let { throw it }
            event = result.getOrNull()
            event != null
        }
        return checkNotNull(event)
    }

    private fun text(id: Int) = compose.activity.getString(id)

    private fun assertImeVisible() {
        compose.waitUntil(10_000) {
            ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
                ?.isVisible(WindowInsetsCompat.Type.ime()) == true
        }
    }

    private fun waitForTag(tag: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun waitForText(value: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("feedback131Screenshots") != "yes") return
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val directory = instrumentation.targetContext.cacheDir.resolve("feedback131-status")
        check(directory.mkdirs() || directory.isDirectory)
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            directory.resolve("$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
    }

    private fun withFixture(type: FeedbackType, test: (Fixture) -> Unit) {
        val fixture = Fixture(compose.activity, type)
        try {
            test(fixture)
        } finally {
            fixture.scope.cancel()
            fixture.directory.deleteRecursively()
        }
    }

    private data class MailLaunch(val body: String, val uris: List<Uri>, val files: Map<String, String>)

    private class Fixture(context: Context, val type: FeedbackType) {
        val directory = context.cacheDir.resolve("synthetic-feedback-${UUID.randomUUID()}").apply { mkdirs() }
        init {
            // FileProvider caches its roots per authority. Register the real app cache before wrapping it.
            val app = context.applicationContext
            FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", directory)
        }

        private val filesRoot = directory.resolve("files").apply { mkdirs() }
        private val isolated = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = filesRoot
            override fun getCacheDir(): File = directory
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val drafts = Drafts()
        val store = AndroidFeedbackAttachmentStore(isolated)
        val sender = ManualSender()
        val controller = FeedbackController(type, drafts, store, sender, scope)
        val mail = Channel<FeedbackContent>(Channel.UNLIMITED)

        fun mailFiles(): Map<String, String> = directory.resolve("feedback_mail").walkTopDown()
            .filter { it.isFile }.associate { it.name to feedbackSha256(it.readBytes()) }

        fun screenshot(index: Int): File {
            val bitmap = Bitmap.createBitmap(96, 64, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(listOf(0xff477a89.toInt(), 0xff866d93.toInt(), 0xffba845d.toInt())[index])
            return try {
                directory.resolve("synthetic-$index.png").apply {
                    outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                }
            } finally {
                bitmap.recycle()
            }
        }

        fun logFile(): FeedbackAttachment {
            val bytes = "Synthetic diagnostic log\nrecord 1\n".encodeToByteArray()
            val id = UUID.randomUUID().toString()
            val storageName = "$id.txt"
            filesRoot.resolve("feedback_attachments").apply { mkdirs() }.resolve(storageName).writeBytes(bytes)
            return FeedbackAttachment(
                id, FeedbackAttachmentKind.DEBUG_LOG, "debug-log.txt", "text/plain",
                bytes.size.toLong(), feedbackSha256(bytes), storageName,
            )
        }
    }

    private class Drafts : FeedbackDraftPersistence {
        var active = StoredFeedbackDraft()
        override suspend fun load(type: FeedbackType): StoredFeedbackDraft = active
        override suspend fun save(type: FeedbackType, draft: StoredFeedbackDraft): Boolean {
            active = draft
            return true
        }
    }

    private class ManualSender : FeedbackSender {
        private val requests = Channel<FeedbackSubmission>(Channel.UNLIMITED)
        private val results = Channel<FeedbackSendResult>(Channel.UNLIMITED)

        override suspend fun send(submission: FeedbackSubmission): FeedbackSendResult {
            requests.send(submission)
            return results.receive()
        }

        fun request(): FeedbackSubmission = runBlocking { withTimeout(5_000) { requests.receive() } }
        fun answer(result: FeedbackSendResult) {
            assertTrue(results.trySend(result).isSuccess)
        }
    }
}
