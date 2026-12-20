package io.zer0.muse.channel

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantDao
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.assistant.openingOwner
import io.zer0.muse.data.channelChoice
import io.zer0.muse.ui.channel.ChannelChoiceFeedback
import io.zer0.muse.ui.channel.channelHubSelection
import io.zer0.muse.ui.common.feedback.MuseToast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class ChannelHubPreferenceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val settings = SettingsRepository(context, mockk(relaxed = true))
    private val a = AssistantEntity("a", "Twin", createdAt = 1)
    private val b = AssistantEntity("b", "Twin", createdAt = 2)
    private val dao = mockk<AssistantDao> {
        every { observeAll() } returns flowOf(listOf(a, b))
        coEvery { getById(a.id) } returns a
        coEvery { getById(b.id) } returns b
    }
    private val assistants = AssistantRepository(dao, context, settings)

    @After fun close() = settings.shutdown()

    @Test fun savedIdentityTakesPriorityOnlyOnOrdinaryEntry() {
        val ids = linkedSetOf(a.id, "default", b.id)
        assertEquals(b.id, channelHubSelection(null, "default", ids, true, lastAssistantId = b.id))
        assertEquals(a.id, channelHubSelection(null, "default", ids, true, a.id, b.id))
        assertNull(channelHubSelection(null, "default", ids, true, "missing", b.id))
        assertEquals("default", channelHubSelection("default", a.id, ids, true, a.id, b.id))
        assertEquals(a.id, channelHubSelection(null, "disabled", ids, true, lastAssistantId = "removed"))
    }

    @Test fun orderedChoicesSurviveReopenWithoutChangingDefaultOrEnteringBackup() = runBlocking {
        val delayed = CompletableDeferred<Unit>()
        coEvery { dao.getById(a.id) } coAnswers {
            delayed.await()
            a
        }
        settings.saveDefaultAssistantId(a.id)
        val scope = preferences().scope
        val first = save(scope, a)
        val second = save(scope, b)
        delayed.complete(Unit)
        joinAll(first, second)
        val reopened = SettingsRepository(context, mockk(relaxed = true))
        try {
            assertEquals(b.openingOwner.channelChoice, reopened.channelHubPreferences.first().lastChoice)
            assertEquals(a.id, reopened.getDefaultAssistantId())
            assertFalse(reopened.exportSettingsSnapshot().containsKey(scope.choiceKey.name))
        } finally {
            reopened.shutdown()
        }
    }

    @Test fun fullRestoreDoesNotReuseLocalChannelView() = runBlocking {
        val snapshot = settings.exportSettingsSnapshot()
        save(preferences().scope, a).join()
        assertEquals(a.openingOwner.channelChoice, preferences().lastChoice)
        settings.restoreSettingsSnapshot(snapshot)
        assertNull(preferences().lastChoice)
    }

    @Test fun staleOwnerSessionSpaceAndRestoreCannotReplaceTheLastValidChoice() = runBlocking {
        val scope = preferences().scope
        save(scope, b).join()
        coEvery { dao.getById(a.id) } returns a.copy(createdAt = 3)
        save(scope, a).join()
        assertEquals(b.openingOwner.channelChoice, preferences().lastChoice)
        coEvery { dao.getById(a.id) } returns a.copy(enabled = false)
        save(scope, a).join()
        assertEquals(b.openingOwner.channelChoice, preferences().lastChoice)
        coEvery { dao.getById(a.id) } returns a
        save(scope, a, ProcessWriteGate.generation - 1).join()
        assertEquals(b.openingOwner.channelChoice, preferences().lastChoice)
        settings.saveCurrentSpaceId("other")
        save(scope, a).join()
        assertNull(preferences().lastChoice)
        settings.saveCurrentSpaceId(scope.spaceId)
        save(scope, a).join()
        assertEquals(b.openingOwner.channelChoice, preferences().lastChoice)
        settings.enterGuestMode()
        assertNull(preferences().lastChoice)
        val guest = preferences().scope
        save(guest, b).join()
        settings.enterGuestMode()
        save(guest, a).join()
        assertNull(preferences().lastChoice)
    }

    @Test fun absentDefaultAndInvalidExplicitDefaultUseDifferentFallbacks() = runBlocking {
        val ids = linkedSetOf(a.id, "default")
        assertEquals(settings.getDefaultAssistantId(), preferences().defaultId)
        assertEquals("default", channelHubSelection(null, preferences().defaultId, ids, false))
        settings.saveDefaultAssistantId("disabled")
        assertEquals(a.id, channelHubSelection(null, preferences().defaultId, ids, false))
        assertNull(channelHubSelection(null, preferences().defaultId, emptySet(), false))
    }

    @Test fun reentrySeesLatestChoiceBeforeEitherWriteCompletesAndIgnoresOlderFailure() = runBlocking {
        val scope = preferences().scope
        save(scope, a).join()
        val c = b.copy(id = "c", createdAt = 3)
        val delayed = CompletableDeferred<Unit>()
        val last = CompletableDeferred<Unit>()
        val checkingLast = CompletableDeferred<Unit>()
        coEvery { dao.getById(b.id) } coAnswers { delayed.await(); error("synthetic failure") }
        coEvery { dao.getById(c.id) } coAnswers { checkingLast.complete(Unit); last.await(); c }
        var staleError = false
        val first = settings.rememberChannelAssistant(scope, b.openingOwner, assistants, ProcessWriteGate.generation) { staleError = true }
        val second = save(scope, c)
        try {
            assertEquals(a.openingOwner.channelChoice, preferences().lastChoice)
            assertEquals(c.openingOwner.channelChoice, settings.channelHubView.first().lastChoice)
            delayed.complete(Unit)
            kotlinx.coroutines.withTimeout(5_000) { checkingLast.await() }
            first.join()
            assertFalse(staleError)
            assertEquals(a.openingOwner.channelChoice, preferences().lastChoice)
            assertEquals(c.openingOwner.channelChoice, settings.channelHubView.first().lastChoice)
        } finally {
            delayed.complete(Unit)
            last.complete(Unit)
            joinAll(first, second)
        }
        assertEquals(c.openingOwner.channelChoice, preferences().lastChoice)
    }

    @Test fun pendingChoiceAndErrorCannotCrossAccountSpaceOrRecovery() = runBlocking {
        settings.mockLogin("fixture-one")
        val originalSpace = preferences().scope.spaceId
        save(preferences().scope, a).join()
        suspend fun verifyChange(change: suspend () -> Unit) {
            val delayed = CompletableDeferred<Unit>()
            coEvery { dao.getById(b.id) } coAnswers { delayed.await(); error("synthetic failure") }
            var staleError = false
            val job = settings.rememberChannelAssistant(preferences().scope, b.openingOwner, assistants, ProcessWriteGate.generation) {
                staleError = true
            }
            try {
                change()
                assertFalse(settings.channelHubView.first().lastChoice == b.openingOwner.channelChoice)
            } finally {
                delayed.complete(Unit)
                job.join()
            }
            assertFalse(staleError)
        }
        verifyChange { settings.saveCurrentSpaceId("other") }
        assertNull(preferences().lastChoice)
        verifyChange { assertTrue(ProcessWriteGate.begin()); ProcessWriteGate.end() }
        verifyChange { settings.mockLogin("fixture-two") }
        assertTrue(settings.channelChoicesForLocalRecovery().isEmpty())
        settings.saveCurrentSpaceId(originalSpace)
        assertNull(preferences().lastChoice)
    }

    @Test fun currentFailureStillReachesTheCallerWithoutReplacingTheSavedValue() = runBlocking {
        val scope = preferences().scope
        save(scope, a).join()
        coEvery { dao.getById(b.id) } throws IllegalStateException("fixture")
        var notified = false
        settings.rememberChannelAssistant(scope, b.openingOwner, assistants, ProcessWriteGate.generation) { notified = true }.join()
        assertTrue(notified)
        assertEquals(a.openingOwner.channelChoice, settings.channelHubView.first().lastChoice)
    }

    @Test fun queuedFailureMustStillMatchTheLatestClickAndVisibleCreationIdentity() {
        val queue = java.util.ArrayDeque<Runnable>()
        val page = CoroutineScope(java.util.concurrent.Executor { queue.add(it) }.asCoroutineDispatcher())
        val choice = b.openingOwner.channelChoice
        var visible = choice
        val feedback = ChannelChoiceFeedback(page) { visible }
        fun select() = feedback.forSelection(choice) { MuseToast.show("failed") }
        try {
            MuseToast.show("previous")
            select().invoke()
            visible = a.openingOwner.channelChoice
            queue.remove().run()
            assertEquals("previous", MuseToast.message.value?.text)
            visible = choice
            select().invoke()
            val latest = select()
            queue.remove().run()
            assertEquals("previous", MuseToast.message.value?.text)
            latest()
            queue.remove().run()
            assertEquals("failed", MuseToast.message.value?.text)
            select().invoke()
            visible = b.copy(createdAt = 99).openingOwner.channelChoice
            MuseToast.show("replacement")
            queue.remove().run()
            assertEquals("replacement", MuseToast.message.value?.text)
            visible = choice
            select().invoke()
            page.cancel()
            queue.remove().run()
            assertEquals("replacement", MuseToast.message.value?.text)
        } finally {
            page.cancel()
            MuseToast.clear()
        }
    }

    private suspend fun preferences() = settings.channelHubPreferences.first()

    private fun save(scope: SettingsRepository.ChannelHubScope, assistant: AssistantEntity, generation: Long = ProcessWriteGate.generation) =
        settings.rememberChannelAssistant(scope, assistant.openingOwner, assistants, generation) { error("Save failed") }
}
