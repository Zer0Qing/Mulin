package io.zer0.muse.data.session

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.agentbot.AgentBotRepository
import io.zer0.muse.data.agentbot.BotBindingEntity
import io.zer0.muse.data.agentbot.BotTaskEntity
import io.zer0.muse.data.agentbot.BotTaskStatus
import io.zer0.muse.data.agentbot.storedTaskSpace
import io.zer0.muse.data.agentbot.BotEventEntity
import io.zer0.muse.data.agentbot.BotEventKind
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class TaskNotesTest {
    @Test
    fun receiptAndCheckpointChangeAtomicallyAndReopenWithoutAWorkingGate() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val filename = "task-inquiry-" + UUID.randomUUID()
        val owner = TaskOrigin("session", "assistant", "space", "question", 3L)
        val generation = ProcessWriteGate.generation
        fun open() = Room.databaseBuilder(context, MuseDb::class.java, filename).allowMainThreadQueries().build()
        val db = open()
        try {
            db.sessionDao().insert(SessionEntity("session", "fixture", 1, 1, assistantId = "assistant", isAgentSession = true))
            db.messageDao().upsert(MessageEntity("question", "session", "USER", "fixture", createdAt = 1))
            db.botBindingDao().upsert(BotBindingEntity("assistant", "assistant", "session"))
            db.botEventDao().upsert(
                BotEventEntity("event", "assistant", "session", kind = BotEventKind.USER_INPUT_RECEIVED,
                    sequence = 3L, dedupeKey = "input:question"),
            )
            val checkpoint = GenerationCheckpointEntity("reply", "session", "question", "fixture", 2L, 2L)
            db.generationCheckpointDao().upsert(checkpoint)
            val notes = TaskNotes(db)
            suspend fun begin(storage: Long, current: () -> Boolean) = notes.change(owner, storage, "reply", current) {
                it.awaiting("action", true, 300_000L)
            }
            assertFalse(begin(generation + 1) { true })
            assertFalse(begin(generation) { false })
            assertEquals(checkpoint, db.generationCheckpointDao().getByAssistantMessageId("reply"))
            db.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER fail_note BEFORE UPDATE OF reasoningReceiptJson ON messages BEGIN SELECT RAISE(ABORT, 'fixture'); END",
            )
            assertFalse(begin(generation) { true })
            assertEquals(checkpoint, db.generationCheckpointDao().getByAssistantMessageId("reply"))
            db.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_note")
            assertTrue(begin(generation) { true })
            assertTrue(db.generationCheckpointDao().getBySession("session").isEmpty())
        } finally {
            db.close()
        }
        val reopened = open()
        try {
            val notes = TaskNotes(reopened)
            suspend fun read(space: String = "space") = notes.observe("session", "assistant", space, true, generation).first()
            assertEquals(ActionResult.WAITING, read().getValue("question").result)
            assertTrue(read("another").isEmpty())
            repeat(2) {
                assertTrue(notes.change(owner, generation, currentTurn = { true }) { it.copy(notificationMissed = true) })
            }
            assertTrue(read().values.single().notificationMissed)
            assertEquals(1, reopened.messageDao().countBySession("session"))
            assertFalse(notes.change(owner, generation, currentTurn = { true }) { it.settle("stale", ActionResult.CONFIRMED) })
            val repository = AgentBotRepository(
                reopened.botTaskDao(), reopened.taskRunDao(), reopened.taskStepDao(), reopened.botEventDao(),
                reopened.approvalRequestDao(), reopened.publicationOutboxDao(), reopened.botBindingDao(), reopened,
            )
            val first = BotTaskEntity(
                "one", "assistant", "session", "question", status = BotTaskStatus.WAITING_APPROVAL,
                scopedSkillSpaceId = storedTaskSpace("default"),
            )
            reopened.botTaskDao().upsert(first)
            reopened.botTaskDao().upsert(first.copy(taskId = "two", status = BotTaskStatus.RUNNING))
            val before = reopened.botTaskDao().listByOriginSession("session")
            suspend fun missions(selected: String?, branch: Set<String>? = null) =
                repository.inquiryMissions("assistant", "session", "default", generation, branch, selected, "question")
            assertEquals(2, missions(null)?.size)
            assertEquals(first, missions("one")?.single()?.task)
            assertTrue(missions("missing") == null)
            assertTrue(missions("one", setOf("another")) == null)
            assertEquals(before, reopened.botTaskDao().listByOriginSession("session"))
            reopened.botBindingDao().upsert(BotBindingEntity("assistant", "assistant", "other"))
            assertTrue(read().isEmpty())
            assertTrue(missions("one") == null)
            assertFalse(notes.change(owner, generation, currentTurn = { true }) { it.settle("action", ActionResult.CONFIRMED) })
        } finally {
            reopened.close()
        }
    }
}
