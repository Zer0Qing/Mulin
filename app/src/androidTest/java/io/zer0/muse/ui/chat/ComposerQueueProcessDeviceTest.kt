package io.zer0.muse.ui.chat

import android.content.Context
import android.os.Process
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class ComposerQueueProcessDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun restoresQueuedContentAndNewDraftAfterProcessDeath() {
        val arguments = InstrumentationRegistry.getArguments()
        val phase = arguments.getString("composerQueuePhase")
        assumeTrue("The two phases run across an explicit force-stop", phase == "seed" || phase == "verify")
        val suffix = UUID.fromString(requireNotNull(arguments.getString("composerQueueFixture")))
        val sessionId = "composer-queue-process-$suffix"
        val context = ApplicationProvider.getApplicationContext<Context>()
        val ready = File(context.filesDir, "$sessionId.ready")
        if (phase == "verify") {
            check(ready.isFile) { "The seed phase did not persist this queue and draft" }
            assertNotEquals("Verification must run in a new process", ready.readText().toInt(), Process.myPid())
        }
        val koin = GlobalContext.get()
        val db = koin.get<MuseDb>()
        val repository = koin.get<SessionRepository>()
        val model = compose.runOnIdle { koin.get<ChatViewModel>() }
        val queuedText = "Queued before process exit"
        val newDraft = "Draft entered after queueing"
        val documentName = "queue-fixture.txt"
        val quote = "Reply source from the original conversation"
        val sourceId = kotlin.uuid.Uuid.parse(suffix.toString())
        val document = PendingDocument(documentName, "Attachment text", 15, persistWithDraft = true)
        println("Composer queue phase=$phase pid=${Process.myPid()}")

        if (phase == "seed") {
            runBlocking {
                check(!ready.exists() && db.sessionDao().getById(sessionId) == null) { "Use a fresh fixture ID" }
                db.sessionDao().insert(SessionEntity(sessionId, "Queue process fixture", 1, 1))
            }
        }
        compose.setContent { MuseTheme { ChatScreen(onOpenProviderSettings = {}, viewModel = model) } }
        compose.runOnIdle { model.switchSession(sessionId) }
        compose.waitUntil(15_000) { effectiveChatSessionId(model.snapshot) == sessionId && !model.snapshot.isSwitchingSession }
        if (phase == "seed") {
            compose.runOnIdle {
                model.updateInput(queuedText)
                model.setReplyingTo(UIMessage(id = sourceId, role = MessageRole.ASSISTANT, content = quote))
                model.update {
                    it.copy(
                        isStreaming = true,
                        pendingDocuments = listOf(document),
                    )
                }
            }
            compose.onNodeWithContentDescription(context.getString(R.string.chat_draft_actions)).performClick()
            compose.onNodeWithText(context.getString(R.string.chat_draft_store)).performClick()
            compose.waitUntil(15_000) {
                !model.isComposerQueueChanging && model.snapshot.visiblePendingMessages().singleOrNull()?.text == queuedText
            }
            assertEquals("", model.snapshot.input)
            compose.runOnIdle { model.updateInput(newDraft) }
            compose.waitUntil(15_000) {
                runBlocking { ChatInputDraft.decode(repository.readComposerDraft(sessionId)).text == newDraft }
            }
            val stored = runBlocking { repository.getComposerQueue(sessionId).single() }
            assertEquals(model.snapshot.visiblePendingMessages().single().id.toString(), stored.id)
            assertEquals(sourceId.toString(), stored.replyToMessageId)
            assertTrue(runBlocking { repository.getPendingOutbox(sessionId).isEmpty() })
            ready.writeText(Process.myPid().toString())
            if (arguments.getString("composerQueueHold") == "true") {
                assertTrue("Host must force-stop after the seed is durable", CountDownLatch(1).await(90, TimeUnit.SECONDS))
            }
        } else {
            try {
                val restored = model.snapshot.visiblePendingMessages().single()
                assertEquals(queuedText, restored.text)
                val stored = runBlocking { repository.getComposerQueue(sessionId).single() }
                assertEquals(stored.id, restored.id.toString())
                assertEquals(requireNotNull(stored.queueOrder), restored.queueOrder)
                assertEquals(document, restored.documents.single())
                assertEquals(sourceId, restored.replySource?.id)
                assertEquals(quote, restored.replySource?.content)
                assertEquals(newDraft, model.snapshot.input)
                assertFalse(restored.autoSteer)
                assertTrue(runBlocking { repository.getPendingOutbox(sessionId).isEmpty() })
                compose.onNodeWithText(context.getString(R.string.chat_draft_unsent)).assertIsDisplayed()
                compose.waitUntil(15_000) { compose.onNodeWithText(queuedText).isDisplayed() }
                compose.onNodeWithText(queuedText).assertIsDisplayed()
                compose.onNodeWithText(documentName).assertIsDisplayed()
            } finally {
                compose.runOnIdle { model.deleteSession(sessionId) }
                compose.waitUntil(15_000) {
                    effectiveChatSessionId(model.snapshot) != sessionId && !model.snapshot.isSwitchingSession
                }
                runBlocking { db.sessionDao().deleteById(sessionId) }
                check(ready.delete())
            }
        }
    }
}
