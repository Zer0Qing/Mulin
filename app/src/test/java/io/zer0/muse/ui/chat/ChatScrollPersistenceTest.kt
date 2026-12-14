package io.zer0.muse.ui.chat

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatScrollPersistenceTest {
    @Test
    fun stoppingWithoutAnotherCoordinateChangeSavesTheLastPositionOnce() = runTest {
        val scrolling = mutableStateOf(false)
        val position = mutableStateOf(0 to 0)
        val observed = mutableListOf<Pair<Int, Int>>()
        val listener = launch {
            settledChatPositions({ scrolling.value }, { position.value }).collect { observed.add(it) }
        }
        runCurrent()
        scrolling.value = true
        Snapshot.sendApplyNotifications()
        runCurrent()
        position.value = 137 to 28
        Snapshot.sendApplyNotifications()
        runCurrent()
        assertEquals(listOf(0 to 0), observed)
        scrolling.value = false
        Snapshot.sendApplyNotifications()
        runCurrent()
        assertEquals(listOf(0 to 0, 137 to 28), observed)
        listener.cancel()
    }
}
