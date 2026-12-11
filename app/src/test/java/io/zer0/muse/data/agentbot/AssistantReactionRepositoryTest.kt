package io.zer0.muse.data.agentbot

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.mockk.mockk
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.groupchat.GroupChatEntity
import io.zer0.muse.data.groupchat.GroupChatGenerationLedgerEntity
import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import io.zer0.muse.data.groupchat.GroupChatRepository
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MessageImageStore
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AssistantReactionRepositoryTest {
    private lateinit var context: Context
    private lateinit var db: MuseDb

    @Before
    fun openDatabase() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).allowMainThreadQueries().build()
    }

    @After
    fun closeDatabase() {
        db.close()
    }

    @Test
    fun ordinaryRetryUpsertsTheSameTargetAndKeepsTheManualLikeIndependent() = runBlocking {
        val generation = ProcessWriteGate.generation
        db.sessionDao().insert(SessionEntity("first", "Fixture", 1, 1, assistantId = "one"))
        db.sessionDao().insert(SessionEntity("second", "Fixture", 1, 1, assistantId = "one"))
        val original = MessageEntity("input", "first", "USER", "Earlier", createdAt = 1)
        val edited = original.copy(id = "edit", content = "Edited")
        val answer = MessageEntity("answer", "first", "ASSISTANT", "Reply", createdAt = 2, reaction = "like")
        db.messageDao().upsertAll(listOf(original, answer, edited))
        val response = AssistantReaction(original.id, BotAnnotationService.hashOf(original.content), "one", "👌")
        val repository = sessionRepository()

        assertFalse(repository.recordAssistantReaction("second", response, generation) { true })
        val replyTarget = response.copy(messageId = answer.id, contentHash = BotAnnotationService.hashOf(answer.content))
        assertFalse(repository.recordAssistantReaction("first", replyTarget, generation) { true })
        assertFalse(repository.recordAssistantReaction("first", response.copy(messageId = edited.id), generation) { true })
        assertFalse(repository.recordAssistantReaction("first", response, generation) { false })
        assertFalse(repository.recordAssistantReaction("first", response, generation - 1) { true })
        assertTrue(repository.recordAssistantReaction("first", response, generation) { true })
        assertTrue(repository.recordAssistantReaction("first", response.copy(emoji = "🎉"), generation) { true })

        val onReopen = sessionRepository().observeAssistantReactions("first").first().single()
        assertEquals(original.id, onReopen.targetMessageId)
        assertEquals("one", onReopen.botId)
        assertEquals("🎉", onReopen.assetRef)
        assertEquals("like", db.messageDao().getById("first", answer.id)?.reaction)
        assertTrue(sessionRepository().observeAssistantReactions("second").first().isEmpty())
        assertTrue("普通聊天里的表情回应不能创建委派任务", db.botTaskDao().getAll().isEmpty())
    }

    @Test
    fun groupRoundBindsEachMemberToItsPublicInputAndRejectsLateOrDeletedTargets() = runBlocking {
        val generation = ProcessWriteGate.generation
        val group = GroupChatEntity("room", "Fixture", memberIdsJson = """["one","two"]""")
        db.groupChatDao().upsert(group)
        db.groupChatDao().upsert(group.copy(id = "other-room"))
        db.assistantDao().upsert(AssistantEntity(id = "one", name = "One"))
        db.assistantDao().upsert(AssistantEntity(id = "two", name = "Two"))
        val input = GroupChatMessageEntity("input", group.id, "user", "local", "Me", "Earlier")
        db.groupChatMessageDao().upsert(input)
        db.groupChatMessageDao().upsert(input.copy(id = "later"))
        db.groupChatMessageDao().upsert(input.copy(id = "private", whisperTargetId = "one"))
        val first = GroupChatGenerationLedgerEntity("gc-round-run_input", group.id, "round_robin", 1, 0, group.memberIdsJson)
        val ledger = db.groupChatGenerationLedgerDao()
        ledger.upsert(first)
        val repository = groupRepository()
        val reaction = AssistantReaction(input.id, BotAnnotationService.hashOf(input.body), "one", "👀")

        assertFalse(repository.recordRoundReaction(first, reaction.copy(messageId = "later"), generation))
        assertFalse(repository.recordRoundReaction(first, reaction.copy(assistantId = "two"), generation))
        assertTrue(repository.recordRoundReaction(first, reaction, generation))
        assertTrue(repository.recordRoundReaction(first, reaction.copy(emoji = "👍"), generation))
        val second = first.copy(memberIndex = 1)
        ledger.upsert(second)
        assertFalse(repository.recordRoundReaction(first, reaction.copy(emoji = "🤔"), generation))
        assertTrue(repository.recordRoundReaction(second, reaction.copy(assistantId = "two"), generation))
        val privateRound = first.copy(id = "gc-round-run_private")
        ledger.upsert(privateRound)
        assertFalse(repository.recordRoundReaction(privateRound, reaction.copy(messageId = "private"), generation))

        val onReopen = groupRepository().observeAssistantReactions(group.id).first()
        assertEquals(mapOf("one" to "👍", "two" to "👀"), onReopen.associate { it.botId to it.assetRef })
        assertTrue(onReopen.all { it.targetMessageId == input.id })
        assertTrue(groupRepository().observeAssistantReactions("other-room").first().isEmpty())
        db.groupChatDao().upsert(group.copy(memberIdsJson = """["one"]"""))
        assertFalse(repository.recordRoundReaction(second, reaction.copy(assistantId = "two", emoji = "🤔"), generation))
        db.groupChatDao().upsert(group)
        assertTrue(repository.deleteMessages(group.id, setOf(input.id), generation))
        assertFalse(repository.recordRoundReaction(second, reaction.copy(assistantId = "two"), generation))
        assertTrue(groupRepository().observeAssistantReactions(group.id).first().isEmpty())
        assertTrue("公开群聊里的表情回应不能创建委派任务", db.botTaskDao().getAll().isEmpty())
    }

    private fun sessionRepository() =
        SessionRepository(db.sessionDao(), db.messageDao(), db, context, MessageImageStore(context.cacheDir))

    private fun groupRepository() =
        GroupChatRepository(db, db.groupChatDao(), db.groupChatMessageDao(), mockk(), MessageImageStore(context.cacheDir), context, mockk())
}
