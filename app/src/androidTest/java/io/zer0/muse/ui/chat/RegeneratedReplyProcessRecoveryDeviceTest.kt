package io.zer0.muse.ui.chat

import android.content.Context
import android.os.Process
import android.util.Log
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
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.session.MessageMarkers
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.theme.MuseTheme
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class RegeneratedReplyProcessRecoveryDeviceTest {
    @get:Rule val compose = createComposeRule()

    private fun fixtureId(): String {
        val argument = InstrumentationRegistry.getArguments().getString("regenerationRecoveryFixture")
        assumeTrue(argument != null)
        return UUID.fromString(requireNotNull(argument)).toString()
    }

    @Test
    fun writeDurableFixturesThenWaitForForceStop() {
        val fixture = fixtureId()
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val repository = koin.get<SessionRepository>()
        runBlocking {
            for ((stage, hasText) in listOf("empty" to false, "partial" to true)) {
                val sessionId = "$fixture-$stage"
                val question = UIMessage(role = MessageRole.USER, content = "Explain process recovery")
                val original = UIMessage(role = MessageRole.ASSISTANT, content = ORIGINAL)
                val next = UIMessage(
                    role = MessageRole.ASSISTANT,
                    content = "",
                    variantGroupId = original.id.toString(),
                    variantIndex = 1,
                    variantCount = 2,
                    parentGroupId = question.id.toString(),
                )
                database.sessionDao().insert(SessionEntity(sessionId, "Recovery fixture $stage", 1, 1))
                repository.appendMessage(sessionId, question)
                repository.appendMessage(sessionId, original)
                assertTrue(repository.prepareRegeneratedReply(sessionId, next, ProcessWriteGate.generation))
                val checkpoint = database.generationCheckpointDao().getBySession(sessionId).single()
                if (hasText) {
                    repository.upsertMessage(sessionId, next.copy(content = PARTIAL), skipFts = true)
                    repository.upsertGenerationCheckpoint(
                        sessionId, question.id.toString(), next.id.toString(), PARTIAL, checkpoint.createdAt, isRegeneratedReply = true,
                    )
                }
            }
        }
        Log.i("MuseRegenCrashTest", "READY $fixture ${Process.myPid()}")
        CountDownLatch(1).await(120, TimeUnit.SECONDS)
        error("Test harness did not force-stop the fixture process")
    }

    @Test
    fun reopensOldReplyAndRestoresPartialDraft() {
        val fixture = fixtureId()
        val previousPid = requireNotNull(InstrumentationRegistry.getArguments().getString("regenerationPreviousPid")).toInt()
        assertNotEquals(previousPid, Process.myPid())
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val viewModel = koin.get<ChatViewModel>()
        val previous = viewModel.snapshot.currentSessionId
        val context = ApplicationProvider.getApplicationContext<Context>()
        val emptySession = "$fixture-empty"
        val partialSession = "$fixture-partial"
        try {
            compose.setContent { MuseTheme { ChatScreen(onOpenProviderSettings = {}, viewModel = viewModel) } }
            compose.runOnIdle { viewModel.switchSession(emptySession) }
            compose.waitUntil(15_000) {
                effectiveChatSessionId(viewModel.snapshot) == emptySession &&
                    viewModel.messages.value.lastOrNull()?.content == ORIGINAL
            }
            compose.onNodeWithText(ORIGINAL).assertIsDisplayed()
            compose.onNodeWithContentDescription(context.getString(R.string.branch_previous)).assertDoesNotExist()
            assertEquals(2, runBlocking { database.messageDao().countBySession(emptySession) })

            compose.runOnIdle { viewModel.switchSession(partialSession) }
            compose.waitUntil(15_000) {
                effectiveChatSessionId(viewModel.snapshot) == partialSession &&
                    viewModel.messages.value.lastOrNull()?.content == MessageMarkers.markInterrupted(PARTIAL)
            }
            compose.onNodeWithText(context.getString(R.string.chat_tool_resume_action)).assertIsDisplayed()
            compose.onNodeWithContentDescription(context.getString(R.string.branch_previous)).performClick()
            compose.onNodeWithText(ORIGINAL).assertIsDisplayed()
            assertEquals(3, runBlocking { database.messageDao().countBySession(partialSession) })
            for (sessionId in listOf(emptySession, partialSession)) {
                assertTrue(runBlocking { database.generationCheckpointDao().getBySession(sessionId).isEmpty() })
            }
        } finally {
            compose.runOnIdle { previous?.takeIf { it != emptySession && it != partialSession }?.let(viewModel::switchSession) }
            runBlocking {
                for (sessionId in listOf(emptySession, partialSession)) {
                    database.messageDao().deleteBySession(sessionId)
                    database.sessionDao().deleteById(sessionId)
                }
            }
        }
    }

    private companion object {
        const val ORIGINAL = "The original version remains available."
        const val PARTIAL = "This much of the new reply was saved."
    }
}
