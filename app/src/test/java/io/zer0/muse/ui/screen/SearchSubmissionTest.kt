package io.zer0.muse.ui.screen

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SearchSubmissionTest {
    @Test
    fun submitReleasesBothSourcesImmediatelyWithoutASecondDispatchAfterDebounce() = runTest {
        val submitSignal = CompletableDeferred<Unit>()
        var dispatches = 0
        repeat(2) {
            launch {
                awaitSearchSubmission(submitSignal)
                dispatches++
            }
        }
        advanceTimeBy(100)
        assertEquals(0, dispatches)
        submitSignal.complete(Unit)
        runCurrent()
        assertEquals(2, dispatches)
        advanceTimeBy(500)
        assertEquals(2, dispatches)
    }

    @Test
    fun timeoutStartsOnlyTheCurrentQuery() = runTest {
        val dispatched = mutableListOf<String>()
        val old = launch {
            awaitSearchSubmission(CompletableDeferred())
            dispatched += "old"
        }
        advanceTimeBy(100)
        old.cancel()
        launch {
            awaitSearchSubmission(CompletableDeferred())
            dispatched += "current"
        }
        advanceTimeBy(299)
        assertEquals(emptyList<String>(), dispatched)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf("current"), dispatched)
    }
}
