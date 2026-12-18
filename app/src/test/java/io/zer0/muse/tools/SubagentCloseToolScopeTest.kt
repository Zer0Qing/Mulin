package io.zer0.muse.tools

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.zer0.muse.data.subagent.SubagentThreadStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubagentCloseToolScopeTest {

    @Test
    fun `another conversation cannot close the thread`() = runBlocking {
        val store = mockk<SubagentThreadStore>(relaxed = true)
        val threadId = "thread-private"
        coEvery { store.getThread(threadId) } returns SubagentThreadStore.ThreadEntry(
            threadId = threadId,
            assistantId = "assistant-a",
            parentSessionId = "session-a",
            createdAt = 1L,
        )

        val response = SubagentCloseTool.execute(
            args = mapOf("thread_id" to threadId),
            threadStore = store,
            hostSessionId = "session-b",
        )

        assertEquals("Error: thread '$threadId' not found.", response)
        coVerify(exactly = 0) { store.close(threadId) }
    }

    @Test
    fun `close distinguishes closing the thread from stopping running work`() = runBlocking {
        val store = mockk<SubagentThreadStore>(relaxed = true)
        val threadId = "thread-owned"
        coEvery { store.getThread(threadId) } returns SubagentThreadStore.ThreadEntry(
            threadId = threadId,
            assistantId = "assistant-a",
            parentSessionId = "session-a",
            createdAt = 1L,
        )
        coEvery { store.close(threadId) } returns true

        val response = SubagentCloseTool.execute(
            args = mapOf("thread_id" to threadId, "reason" to "done"),
            threadStore = store,
            hostSessionId = "session-a",
        )

        assertTrue(response.contains("closed for new replies"))
        assertTrue(response.contains("Running work is not stopped"))
        assertTrue(response.endsWith("Reason: done"))
    }
}
