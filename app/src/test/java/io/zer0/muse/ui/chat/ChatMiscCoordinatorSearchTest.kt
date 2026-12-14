package io.zer0.muse.ui.chat

import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.data.session.SearchResult
import io.zer0.muse.data.session.SessionRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceTimeBy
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
    fun independentErrorsAndSuccessSurviveBothCompletionOrdersAndTabChanges() = runTest {
        val hit = SearchResult("message", "session", "Trip", "boots", "user", 1L)
        val accessor = InMemoryChatStateAccessor(ChatUiState(searchQuery = "boots"), this)
        val repo = mockk<SessionRepository>()
        val coordinator = ChatMiscCoordinator(accessor, repo, mockk(), mockk(), mockk(relaxed = true))
        coEvery { repo.searchMessages("boots") } coAnswers { awaitCancellation() }
        every { repo.searchMessageContentFlow("boots") } returns flowOf(listOf(hit))
        coordinator.search()
        coordinator.searchMessageContent()
        runCurrent()
        coordinator.switchSearchTab(1)
        advanceTimeBy(5_001)
        assertEquals(listOf(hit), accessor.snapshot.messageResults)
        assertTrue(accessor.snapshot.searchError != null)
        assertNull(accessor.snapshot.messageSearchError)
        every { repo.searchMessageContentFlow("boots") } returns flow { awaitCancellation() }
        coordinator.searchMessageContent()
        advanceTimeBy(5_001)
        coEvery { repo.searchMessages("boots") } returns listOf(hit)
        coordinator.switchSearchTab(0)
        coordinator.search()
        runCurrent()
        assertEquals(listOf(hit), accessor.snapshot.searchResults)
        assertNull(accessor.snapshot.searchError)
        assertTrue(accessor.snapshot.messageSearchError != null)
        coordinator.clearSearch()
        assertNull(accessor.snapshot.messageSearchError)
    }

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

    @Test
    fun locationIsConsumedBeforeItsHighlightExpires() = runTest {
        val accessor = InMemoryChatStateAccessor(ChatUiState(), this)
        val coordinator = ChatMiscCoordinator(accessor, mockk(), mockk(), mockk(), mockk())

        coordinator.setTargetMessage("message", "boots")
        assertEquals("message", accessor.snapshot.targetMessageId)
        assertNull(accessor.snapshot.highlightedMessageId)

        coordinator.consumeTargetMessage()
        assertNull(accessor.snapshot.targetMessageId)
        assertEquals("message", accessor.snapshot.highlightedMessageId)
        assertEquals("boots", accessor.snapshot.searchHighlightQuery)

        advanceTimeBy(2_501)
        assertNull(accessor.snapshot.highlightedMessageId)
        assertNull(accessor.snapshot.searchHighlightQuery)
    }

    @Test
    fun aNewLocationCancelsThePreviousHighlightExpiry() = runTest {
        val accessor = InMemoryChatStateAccessor(ChatUiState(), this)
        val coordinator = ChatMiscCoordinator(accessor, mockk(), mockk(), mockk(), mockk())

        coordinator.setTargetMessage("first", "old")
        coordinator.consumeTargetMessage()
        advanceTimeBy(1_000)
        coordinator.setTargetMessage("second", "new")
        coordinator.consumeTargetMessage()
        advanceTimeBy(1_501)

        assertNull(accessor.snapshot.targetMessageId)
        assertEquals("second", accessor.snapshot.highlightedMessageId)
        assertEquals("new", accessor.snapshot.searchHighlightQuery)

        advanceTimeBy(1_000)
        assertNull(accessor.snapshot.highlightedMessageId)
    }
}
