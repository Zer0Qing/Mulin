package io.zer0.muse.data.subagent

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.data.session.MuseDb
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SubagentThreadLinkTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var db: MuseDb
    private lateinit var store: SubagentThreadStore

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), MuseDb::class.java)
            .allowMainThreadQueries()
            .build()
        store = SubagentThreadStore(
            dao = db.subagentThreadDao(),
            sessionStore = SubagentSessionStore(tempFolder.newFolder("subagent-sessions")),
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun threadKeepsParentRunLinkAndCountsDuplicateRequestOnce() = runBlocking {
        val (threadId, created) = store.getOrCreateForDelegation(
            threadId = "thread-link-1",
            parentSessionId = "session-1",
            assistantId = "assistant-1",
            parentTaskId = "task-1",
            parentRunId = "run-1",
            parentRequestId = "delegation-1",
            taskRevision = 3,
            lastRequestId = "",
        )

        store.recordRun(
            threadId = threadId,
            status = "resolved",
            summary = "done",
            sessionPath = null,
            requestId = "delegation-1",
            taskRevision = 3,
        )
        store.recordRun(
            threadId = threadId,
            status = "failed",
            summary = "duplicate",
            sessionPath = null,
            requestId = "delegation-1",
            taskRevision = 3,
        )
        store.recordRun(
            threadId = threadId,
            status = "failed",
            summary = "stale",
            sessionPath = null,
            requestId = "delegation-2",
            taskRevision = 2,
        )

        val entity = db.subagentThreadDao().getById(threadId)
        assertNotNull(entity)
        assertEquals(true, created)
        assertEquals("task-1", entity?.parentTaskId)
        assertEquals("run-1", entity?.parentRunId)
        assertEquals("delegation-1", entity?.parentRequestId)
        assertEquals(3, entity?.taskRevision)
        assertEquals(1, entity?.runCount)
        assertEquals("resolved", entity?.lastRunStatus)
        assertEquals("delegation-1", entity?.lastRequestId)
    }
}
