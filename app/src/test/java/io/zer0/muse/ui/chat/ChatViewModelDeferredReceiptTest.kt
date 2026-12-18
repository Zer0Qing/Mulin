package io.zer0.muse.ui.chat

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatViewModelDeferredReceiptTest {
    @Test
    fun failedWriteLeavesReceiptPendingAndReplayAcknowledgesExistingRow() = runBlocking {
        var owner: String? = null
        var writes = 0
        var acknowledgements = 0
        commitDeferredReceipt("session", false, owner, { false }) { acknowledgements++ }
        assertEquals(0, acknowledgements)

        commitDeferredReceipt("session", false, owner, {
            writes++
            owner = "session"
            true
        }) {
            // 模拟消息提交后、签收前进程退出。
        }

        commitDeferredReceipt("session", false, owner, { error("Receipt already exists") }) { acknowledgements++ }
        assertEquals(1, writes)
        assertEquals(1, acknowledgements)
    }

    @Test
    fun unownedReplayKeepsTheFirstTargetAndOwnedReceiptRejectsAConflictingTarget() = runBlocking {
        var acknowledgements = 0
        commitDeferredReceipt("current", false, "previous", { error("Receipt already exists") }) { acknowledgements++ }
        assertEquals(0, acknowledgements)
        commitDeferredReceipt("current", true, "previous", { error("Receipt already exists") }) { acknowledgements++ }
        assertEquals(1, acknowledgements)
    }
}
