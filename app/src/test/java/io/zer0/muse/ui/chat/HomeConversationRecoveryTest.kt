package io.zer0.muse.ui.chat

import io.zer0.muse.data.quicknote.QuickNoteEntity
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.ui.quicknotes.withReminderTarget
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HomeConversationRecoveryTest {
    @Test
    fun retryResubscribesAndContinuesReceivingChangesWithoutDuplicateCollectors() = runTest {
        var active = 0
        var maxActive = 0
        var tries = 0
        var failures = 0
        val titles = mutableListOf<String>()
        val observer = ConversationListObserver()
        backgroundScope.launch {
            observer.collect(
                sessions = {
                    flow {
                        active++
                        maxActive = maxOf(maxActive, active)
                        try {
                            if (++tries == 1) error("read failed")
                            emit(listOf(SessionEntity("a", "initial", 1, 1)))
                            emit(listOf(SessionEntity("a", "renamed", 1, 2)))
                            awaitCancellation()
                        } finally {
                            active--
                        }
                    }
                },
                onLoading = {},
                onNext = { titles += it.single().title },
                onError = { failures++ },
            )
        }
        runCurrent()
        assertEquals(1, failures)
        observer.retry()
        runCurrent()
        assertEquals(listOf("initial", "renamed"), titles)
        observer.retry()
        runCurrent()
        assertEquals(1, maxActive)
        assertEquals(1, active)
        assertEquals(1, failures)
        assertEquals(4, titles.size)
    }

    @Test
    fun movingAcrossDatesInFilteredPinsPreservesHiddenPositions() {
        val all = listOf("yesterday", "hidden", "today", "last")
        val reordered = swapVisiblePins(all, "today", "yesterday")
        assertEquals(listOf("today", "hidden", "yesterday", "last"), reordered)
        assertEquals(all, swapVisiblePins(reordered, "yesterday", "today"))
    }

    @Test
    fun reminderCanReachTheFiveHundredAndFirstNoteWithoutDuplicatingOrRevivingIt() {
        val recent = List(500) { QuickNoteEntity(it.toString(), "title", "body", emptyList(), pinned = it < 5) }
        val older = QuickNoteEntity("older", "title", "body", emptyList())
        assertEquals(older, withReminderTarget(recent, older)[500])
        assertSame(recent, withReminderTarget(recent, recent.last()))
        assertSame(recent, withReminderTarget(recent, older.copy(deleted = true)))
        assertSame(recent, withReminderTarget(recent, null))
    }
}
