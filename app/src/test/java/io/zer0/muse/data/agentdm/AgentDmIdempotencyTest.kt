package io.zer0.muse.data.agentdm

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.subagent.SubagentThreadEntity
import io.zer0.muse.tools.TeamReplyKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AgentDmIdempotencyTest {

    private lateinit var db: MuseDb
    private lateinit var repository: AgentDmRepository

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), MuseDb::class.java)
            .allowMainThreadQueries()
            .build()
        repository = AgentDmRepository(db.agentMessageDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun aFullRetiredPageStillLeadsToOlderUserMail() = runBlocking {
        val mail = AgentDmRepository(db.agentMessageDao(), db)
        val first = AgentMessageEntity(
            id = "visible",
            fromAgentId = "a",
            toAgentId = LOCAL_USER_INBOX_RECIPIENT,
            createdAt = 1L,
            content = "reply",
            sourceMessageId = "first",
            localUserDelivery = true,
        )
        db.agentMessageDao().upsert(first)
        repeat(51) { index ->
            val id = "retired-" + index
            db.agentMessageDao().upsert(first.copy(id = id, sourceMessageId = id, createdAt = index + 2L))
            db.proactiveOutcomeDao().upsert(
                io.zer0.muse.data.proactive.ProactiveOutcomeEntity(
                    id = id,
                    messageId = id,
                    kind = "MILESTONE",
                    notificationPreview = "相伴第 10 天",
                ),
            )
        }
        for (unread in listOf(false, true)) {
            val page = mail.observeUserInbox("a", unread, 50).first()
            assertEquals(emptyList<AgentMessageEntity>(), page.messages)
            assertEquals(true, page.hasMore)
            assertEquals(false, page.isEmpty)
            assertEquals(first, mail.observeUserInbox("a", unread, 100).first().messages.single())
        }
    }

    @Test
    fun sameRequestIdOnlyWritesOneMessage() = runBlocking {
        val first = repository.sendMessageOnce(
            fromAgentId = "writer",
            toAgentId = "main",
            content = "[delegation_result] taskId=req-1\n第一版",
            requestId = "req-1",
            taskId = "task-1",
        )
        val replay = repository.sendMessageOnce(
            fromAgentId = "writer",
            toAgentId = "main",
            content = "[delegation_result] taskId=req-1\n迟到重放",
            requestId = "req-1",
            taskId = "task-1",
        )

        assertEquals(first.id, replay.id)
        assertEquals("第一版", replay.content.substringAfter("\n"))
        assertEquals(1, db.agentMessageDao().getAll().size)
        assertEquals("task-1", replay.taskId)
    }

    @Test
    fun inboxCountsUnreadBeyondTheCurrentPageAndShowsNewArrivals() = runBlocking {
        repeat(4) { index ->
            db.agentMessageDao().upsert(
                AgentMessageEntity(
                    "row-$index",
                    fromAgentId = "writer",
                    toAgentId = "retired-assistant",
                    content = "reply",
                    createdAt = 10,
                ),
            )
        }
        val first = repository.observeInbox(2).first()
        assertEquals(listOf("row-3", "row-2"), first.messages.map { it.id })
        assertEquals(4, first.unread)
        assertEquals(true, first.hasMore)
        repository.markInboxRead()
        assertEquals(0, repository.observeInbox(2).first().unread)
        val arrived = repository.sendMessage("writer", "main", "new reply")
        assertEquals(arrived.id, repository.observeInbox(2).first().messages.first().id)
        assertEquals(1, repository.observeInbox(2).first().unread)
    }

    @Test
    fun linkingAReceiptToTheRealTaskPreservesReplayByRequestId() = runBlocking {
        repository.sendMessageOnce(
            "writer",
            "main",
            TeamReplyKey.body("run/node", "Whole reply"),
            TeamReplyKey.mailbox("run/node"),
            taskId = "parent",
        )

        assertEquals("Whole reply", repository.getTeamReply("run/node", "writer", "main"))
        assertNull(repository.getTeamReply("run/node", "other", "main"))
    }

    @Test
    fun legacyReceiptUsesAnExactThreadRequestAndAssistantToFindItsParent() = runBlocking {
        val receipt = repository.sendMessageOnce(
            "writer",
            "main",
            TeamReplyKey.body("run/node", "Whole reply"),
            TeamReplyKey.mailbox("run/node"),
            taskId = "run/node",
        )
        assertNull(repository.legacyParentTaskId(receipt))
        db.subagentThreadDao().upsert(
            SubagentThreadEntity(
                threadId = "old-thread",
                parentSessionId = "old-room",
                childSessionPath = "unused",
                assistantId = "writer",
                parentTaskId = "parent",
                parentRequestId = "run",
                lastRequestId = "run/node",
            ),
        )
        assertEquals("parent", repository.legacyParentTaskId(receipt))
        assertNull(repository.legacyParentTaskId(receipt.copy(fromAgentId = "other")))
    }
}
