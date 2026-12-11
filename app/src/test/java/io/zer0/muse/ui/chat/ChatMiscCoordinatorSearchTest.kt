package io.zer0.muse.ui.chat

import io.mockk.coEvery
import io.mockk.mockk
import io.zer0.muse.data.session.SearchResult
import io.zer0.muse.data.session.SessionRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatMiscCoordinatorSearchTest {
    @Test
    fun `changing the keyword cancels the old query and clears its rows before the next search`() = runTest {
        val oldResult = SearchResult("message", "session", "Trip", "boots", "user", 1L)
        val accessor = InMemoryChatStateAccessor(
            initial = ChatUiState(
                searchQuery = "boots",
                searchResults = listOf(oldResult),
                messageResults = listOf(oldResult),
                searchTab = 1,
            ),
            scope = this,
        )
        val cancellation = CompletableDeferred<Unit>()
        val repository = mockk<SessionRepository>()
        coEvery { repository.searchMessages("boots") } coAnswers {
            try {
                awaitCancellation()
            } finally {
                cancellation.complete(Unit)
            }
        }
        val coordinator = ChatMiscCoordinator(
            accessor = accessor,
            sessionRepository = repository,
            folderRepository = mockk(),
            assistantRepository = mockk(),
            appContext = mockk(),
        )

        coordinator.search()
        runCurrent()
        assertTrue(accessor.snapshot.isSearching)

        coordinator.updateSearchQuery("raincoat")
        assertEquals("raincoat", accessor.snapshot.searchQuery)
        assertEquals(1, accessor.snapshot.searchTab)
        assertTrue(accessor.snapshot.searchResults.isEmpty())
        assertTrue(accessor.snapshot.messageResults.isEmpty())
        assertFalse(accessor.snapshot.isSearching)
        assertNull(accessor.snapshot.searchError)
        runCurrent()
        assertTrue(cancellation.isCompleted)
    }
}
