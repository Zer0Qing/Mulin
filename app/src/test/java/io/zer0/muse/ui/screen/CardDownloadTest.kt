package io.zer0.muse.ui.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CardDownloadTest {
    @Test
    fun failedWriteAndZeroRowPublishDiscardOnlyThePendingItem() {
        for (writeFailure in listOf(true, false)) {
            var published = false
            var discarded = 0
            val result = runCatching {
                publishCardDownload(
                    write = { if (writeFailure) throw java.io.IOException("test") },
                    publish = {
                        published = true
                        0
                    },
                    discard = { discarded++ },
                )
            }
            assertTrue(result.isFailure)
            assertEquals(!writeFailure, published)
            assertEquals(1, discarded)
        }
    }

    @Test
    fun completedDownloadIsKept() {
        val events = mutableListOf<String>()
        publishCardDownload(
            write = { events.add("write") },
            publish = {
                events.add("publish")
                1
            },
            discard = { events.add("delete") },
        )
        assertEquals(listOf("write", "publish"), events)
    }
}
