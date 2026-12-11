package io.zer0.muse.ui.chat

import android.content.Context
import android.os.Process
import androidx.compose.ui.test.assertIsDisplayed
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
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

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
        val koin = GlobalContext.get()
        val db = koin.get<MuseDb>()
        val repository = koin.get<SessionRepository>()
        val model = koin.get<ChatViewModel>()
        val queuedText = "Queued before process exit"
        val newDraft = "Draft entered after queueing"
        val documentName = "queue-fixture.txt"
        val quote = "Reply source from the original conversation"
        println("Composer queue phase=$phase pid=${Process.myPid()}")

        if (phase == "seed") {
            runBlocking {
                db.sessionDao().insert(SessionEntity(sessionId, "Queue process fixture", 1, 1))
            }
        }
        compose.setContent { MuseTheme { ChatScreen(onOpenProviderSettings = {}, viewModel = model) } }
        compose.runOnIdle { model.switchSession(sessionId) }
        compose.waitUntil(15_000) { effectiveChatSessionId(model.snapshot) == sessionId && !model.snapshot.isSwitchingSession }
        if (phase == "seed") {
            compose.runOnIdle {
                model.updateInput(queuedText)
                model.setReplyingTo(UIMessage(role = MessageRole.ASSISTANT, content = quote))
                model.update {
                    it.copy(
                        isStreaming = true,
                        pendingDocuments = listOf(PendingDocument(documentName, "Attachment text", 15, persistWithDraft = true)),
                    )
                }
            }
            compose.onNodeWithContentDescription(context.getString(R.string.chat_pending_enqueue_cd)).performClick()
            compose.waitUntil(15_000) { model.snapshot.visiblePendingMessages().singleOrNull()?.text == queuedText }
            assertEquals("", model.snapshot.input)
            compose.runOnIdle { model.updateInput(newDraft) }
            compose.waitUntil(15_000) {
                runBlocking { ChatInputDraft.decode(repository.readComposerDraft(sessionId)).text == newDraft }
            }
        } else {
            try {
                val restored = model.snapshot.visiblePendingMessages().single()
                assertEquals(queuedText, restored.text)
                assertEquals(documentName, restored.documents.single().name)
                assertEquals(quote, restored.replySource?.content)
                assertEquals(newDraft, model.snapshot.input)
                assertFalse(restored.autoSteer)
                assertTrue(runBlocking { repository.getPendingOutbox(sessionId).isEmpty() })
                compose.onNodeWithText(context.getString(R.string.chat_pending_count, 1)).assertIsDisplayed().performClick()
                compose.onNodeWithText(queuedText).assertIsDisplayed()
                compose.onNodeWithText(documentName).assertIsDisplayed()
            } finally {
                compose.runOnIdle { model.deleteSession(sessionId) }
                compose.waitUntil(15_000) {
                    effectiveChatSessionId(model.snapshot) != sessionId && !model.snapshot.isSwitchingSession
                }
                runBlocking { db.sessionDao().deleteById(sessionId) }
            }
        }
    }
}
