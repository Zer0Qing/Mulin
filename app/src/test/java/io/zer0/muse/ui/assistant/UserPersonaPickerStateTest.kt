package io.zer0.muse.ui.assistant

import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import io.zer0.muse.data.assistant.UserPersona
import io.zer0.muse.data.assistant.UserPersonaStore
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class UserPersonaPickerStateTest {
    private val existing = UserPersona("existing", "Learning", "Original background")
    private val updated = existing.copy(name = "Study", text = "New background")
    private val store = mockk<UserPersonaStore>()

    @Test
    fun pendingSelectionCannotBeReplacedAndIsScopedToTheCurrentAssistant() = runTest {
        val finish = CompletableDeferred<Unit>()
        coEvery { store.select("active", existing.id) } coAnswers {
            finish.await()
            true
        }
        val state = UserPersonaPickerState(store, "active", this)

        state.select(existing.id)
        state.select(null)
        state.openCreate()
        runCurrent()
        assertTrue(state.busy)
        assertNull(state.panel)

        finish.complete(Unit)
        runCurrent()
        assertFalse(state.busy)
        assertNull(state.error)
        coVerify(exactly = 1) { store.select("active", existing.id) }
        coVerify(exactly = 0) { store.select(any(), null) }
    }

    @Test
    fun creatingAProfileSavesTrimmedFieldsWithoutChangingTheSelection() = runTest {
        val recorded = slot<UserPersona>()
        coEvery { store.upsert(capture(recorded)) } just Runs
        val state = UserPersonaPickerState(store, "active", this)
        state.openCreate()

        state.save(null, " New profile ", " Context for the assistant ")
        runCurrent()

        assertEquals("New profile", recorded.captured.name)
        assertEquals("Context for the assistant", recorded.captured.text)
        assertTrue(recorded.captured.id.isNotBlank())
        assertNull(state.panel)
        assertEquals(PersonaPickerFocus.Create, state.returnFocus)
        coVerify(exactly = 0) { store.select(any(), any()) }
    }

    @Test
    fun staleEditKeepsTheFormAndNeverUpsertsOrSelects() = runTest {
        coEvery { store.updateIfCurrent(existing, updated) } returns false
        val state = UserPersonaPickerState(store, "active", this)
        state.openForm(existing)

        state.save(existing, " Study ", " New background ")
        runCurrent()

        assertEquals(PersonaPickerPanel.Form(existing), state.panel)
        assertEquals(PersonaPickerError.Conflict, state.error)
        assertFalse(state.busy)
        coVerify(exactly = 1) { store.updateIfCurrent(existing, updated) }
        coVerify(exactly = 0) { store.upsert(any()) }
        coVerify(exactly = 0) { store.select(any(), any()) }
    }

    @Test
    fun saveExceptionKeepsTheFormAndSuccessfulRetryRestoresTheRowAction() = runTest {
        var fail = true
        coEvery { store.updateIfCurrent(existing, updated) } coAnswers {
            if (fail) throw IOException("write unavailable")
            true
        }
        val state = UserPersonaPickerState(store, "active", this)
        state.openForm(existing)

        state.save(existing, updated.name, updated.text)
        runCurrent()
        assertEquals(PersonaPickerPanel.Form(existing), state.panel)
        assertEquals(PersonaPickerError.Save, state.error)
        assertFalse(state.busy)

        fail = false
        state.save(existing, updated.name, updated.text)
        runCurrent()
        assertNull(state.panel)
        assertNull(state.error)
        assertEquals(PersonaPickerFocus.Actions(existing.id), state.returnFocus)
        coVerify(exactly = 2) { store.updateIfCurrent(existing, updated) }
        coVerify(exactly = 0) { store.select(any(), any()) }
    }

    @Test
    fun selectingARemovedProfileShowsTheUnavailableFeedback() = runTest {
        coEvery { store.select("active", existing.id) } returns false
        val state = UserPersonaPickerState(store, "active", this)

        state.select(existing.id)
        runCurrent()

        assertEquals(PersonaPickerError.SelectionUnavailable, state.error)
        assertNull(state.panel)
        assertFalse(state.busy)
        coVerify(exactly = 1) { store.select("active", existing.id) }
        coVerify(exactly = 0) { store.select("active", null) }
    }

    @Test
    fun staleDeleteUsesTheConfirmedSnapshotAndCannotBeSubmittedAgain() = runTest {
        coEvery { store.deleteIfCurrent(existing) } returns false
        val state = UserPersonaPickerState(store, "active", this)
        state.openDelete(existing)

        state.confirmDelete()
        runCurrent()
        assertEquals(PersonaPickerError.Conflict, state.error)
        assertEquals(PersonaPickerPanel.Delete(existing), state.panel)
        assertFalse(state.busy)
        assertNull(state.returnFocus)

        state.confirmDelete()
        runCurrent()
        assertEquals(PersonaPickerError.Conflict, state.error)
        coVerify(exactly = 1) { store.deleteIfCurrent(existing) }
        coVerify(exactly = 0) { store.delete(any()) }
    }

    @Test
    fun canceledDeleteWriteDoesNotReportAnErrorOrCloseTheConfirmation() = runTest {
        coEvery { store.deleteIfCurrent(existing) } throws CancellationException()
        val state = UserPersonaPickerState(store, "active", this)
        state.openDelete(existing)

        state.confirmDelete()
        runCurrent()
        assertFalse(state.busy)
        assertEquals(PersonaPickerPanel.Delete(existing), state.panel)
        assertNull(state.error)

        state.closePanel()
        assertNull(state.panel)
        assertEquals(PersonaPickerFocus.Actions(existing.id), state.returnFocus)
        coVerify(exactly = 1) { store.deleteIfCurrent(existing) }
    }
}
