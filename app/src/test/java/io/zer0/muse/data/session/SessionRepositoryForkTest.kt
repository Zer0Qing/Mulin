package io.zer0.muse.data.session

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.ai.core.MessageRole
import io.zer0.muse.data.chat.ConversationTree
import io.zer0.muse.data.chat.forChatRequest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import kotlin.uuid.Uuid

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SessionRepositoryForkTest {

    private lateinit var context: Context
    private lateinit var database: MuseDb
    private lateinit var imageStore: MessageImageStore
    private lateinit var imageDir: File
    private var previousFts5 = false

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        imageDir = Files.createTempDirectory("session-fork-images").toFile()
        database = Room.databaseBuilder(context, MuseDb::class.java, File(imageDir, "muse.db").absolutePath)
            .allowMainThreadQueries()
            .build()
        imageStore = MessageImageStore(imageDir)
        previousFts5 = MessageFtsRuntime.useFts5
    }

    @After
    fun tearDown() {
        database.close()
        imageDir.deleteRecursively()
        MessageFtsRuntime.useFts5 = previousFts5
    }

    @Test
    fun forkStopsAtAnchorWhenLaterMessagesShareItsTimestamp() = runBlocking {
        val source = SessionEntity(
            id = "source-session",
            title = "source",
            createdAt = 1_000L,
            updatedAt = 1_000L,
        )
        database.sessionDao().insert(source)
        database.messageDao().upsertAll(
            listOf(
                message(id = "u1", role = MessageRole.USER.name, content = "first", seq = 1, commitSeq = 1),
                message(id = "a1", role = MessageRole.ASSISTANT.name, content = "anchor", seq = 2, commitSeq = 2)
                    .copy(replyToMessageId = "u1", parentMessageId = "u1", parentGroupId = "u1"),
                message(id = "u2", role = MessageRole.USER.name, content = "later user", seq = 3, commitSeq = 3),
                message(id = "a2", role = MessageRole.ASSISTANT.name, content = "later answer", seq = 4, commitSeq = 4),
            ),
        )
        val repository = SessionRepository(
            sessionDao = database.sessionDao(),
            messageDao = database.messageDao(),
            database = database,
            context = context,
            messageImageStore = imageStore,
        )
        // Robolectric's FTS4 fallback can abort the surrounding transaction; this regression
        // isolates the fork's primary-data boundary and leaves derived-index coverage separate.
        MessageFtsRuntime.useFts5 = true

        val forkedId = repository.forkSession(source.id, "a1")
        assertNotNull(forkedId)
        val copied = database.messageDao().observeBySession(forkedId!!).first()

        assertEquals(listOf("first", "anchor"), copied.map { it.content })
        assertEquals(copied.first().id, copied.last().replyToMessageId)
        assertEquals(copied.first().id, copied.last().parentMessageId)
        assertEquals(copied.first().id, copied.last().parentGroupId)
    }

    /**
     * §11-11: fork 副本不继承收藏位。
     *
     * 以前 entity.copy 把 favorite 一并抄过去，同一句话在两个会话里各占一条收藏，
     * 在收藏夹取消其中一条时另一条还在，看起来像删除失败。
     * 原会话的收藏必须完好，副本必须干净。
     */
    @Test
    fun forkDoesNotDuplicateFavorites() = runBlocking {
        database.sessionDao().insert(
            SessionEntity(
                id = "source-session",
                title = "source",
                createdAt = 1_000L,
                updatedAt = 1_000L,
            ),
        )
        database.messageDao().upsertAll(
            listOf(
                message(id = "u1", role = MessageRole.USER.name, content = "first", seq = 1, commitSeq = 1),
                message(
                    id = "a1",
                    role = MessageRole.ASSISTANT.name,
                    content = "anchor",
                    seq = 2,
                    commitSeq = 2,
                ).copy(favorite = true, favoriteTag = "重点"),
            ),
        )
        val repository = SessionRepository(
            sessionDao = database.sessionDao(),
            messageDao = database.messageDao(),
            database = database,
            context = context,
            messageImageStore = imageStore,
        )
        // 同 forkStopsAtAnchorWhenLaterMessagesShareItsTimestamp: Robolectric 的 FTS4 回退会中断
        // 外围事务,这里只验证主数据边界。
        MessageFtsRuntime.useFts5 = true

        val forkedId = repository.forkSession("source-session", "a1")
        assertNotNull(forkedId)

        val allFavorites = database.messageDao().observeAllFavorites().first()
        assertEquals("分叉不得让同一句话变成两条收藏", 1, allFavorites.size)
        assertEquals("原会话的收藏必须保留", "a1", allFavorites.single().entity.id)

        val copied = database.messageDao().observeBySession(forkedId!!).first()
        assertTrue("副本不带收藏位", copied.none { it.favorite })
        assertTrue("副本也不带分组标签", copied.all { it.favoriteTag == null })
    }

    /** 构造一条源会话消息（收藏位由调用方 copy 覆盖）。 */
    @Test
    fun forkRebuildsBothTurnsAndPreservesGroupAliasesAndQuotes() = runBlocking {
        val source = SessionEntity("source-session", "Thread", 1, 1)
        database.sessionDao().insert(source)
        val q1 = Uuid.random().toString()
        val a1 = Uuid.random().toString()
        val q2 = Uuid.random().toString()
        val a2 = Uuid.random().toString()
        val rows = listOf(
            message(q1, MessageRole.USER.name, "first", 1, 1).copy(variantGroupId = q1),
            message(a1, MessageRole.ASSISTANT.name, "answer", 2, 2).copy(parentGroupId = q1),
            message(q2, MessageRole.USER.name, "second", 3, 3).copy(
                parentMessageId = a1,
                replyToMessageId = a1,
                variantGroupId = "question-group",
            ),
            message(a2, MessageRole.ASSISTANT.name, "final", 4, 4).copy(parentGroupId = "question-group"),
        )
        database.messageDao().upsertAll(rows)
        val repository = SessionRepository(
            sessionDao = database.sessionDao(),
            messageDao = database.messageDao(),
            database = database,
            context = context,
            messageImageStore = imageStore,
        )
        MessageFtsRuntime.useFts5 = true
        rows.forEachIndexed { index, anchor ->
            val fork = requireNotNull(repository.forkSession(source.id, anchor.id))
            val copied = repository.getAllMessagesForWarmup(fork)
            val display = ConversationTree.build(copied).displayMessages
            assertEquals(rows.take(index + 1).map { it.content }, display.forChatRequest().map { it.content })
            assertEquals(copied.first().id.toString(), copied.first().variantGroupId)
            if (index >= 1) assertEquals(copied.first().id.toString(), copied[1].parentGroupId)
            if (index >= 2) {
                assertEquals(copied[1].id.toString(), copied[2].parentMessageId)
                assertEquals(copied[1].id.toString(), copied[2].replyToMessageId)
            }
            if (index >= 3) assertEquals(copied[2].variantGroupId, copied[3].parentGroupId)
        }
        assertEquals(rows.map { it.id }, repository.getAllMessagesForWarmup(source.id).map { it.id.toString() })
    }

    @Test
    fun forkFromLaterRetryCopiesItsOwnBranchAndPreservesToolLinks() = runBlocking {
        val source = SessionEntity("source-session", "Thread", 1, 1)
        database.sessionDao().insert(source)
        val question = Uuid.random().toString()
        val oldReply = Uuid.random().toString()
        val otherQuestion = Uuid.random().toString()
        val tool = Uuid.random().toString()
        val retry = Uuid.random().toString()
        val toolPayload = io.zer0.common.AppJson.encodeToString(
            io.zer0.ai.core.ToolCallInfo.serializer(),
            io.zer0.ai.core.ToolCallInfo("local_fixture", "{}", "fixture result", true),
        )
        val attachmentPayload = """[{"id":"fixture","name":"local.txt","workspacePath":"attachments/local.txt"}]"""
        val rows = listOf(
            message(question, MessageRole.USER.name, "first", 1, 1).copy(attachmentsJson = attachmentPayload),
            message(oldReply, MessageRole.ASSISTANT.name, "unselected", 2, 2)
                .copy(parentGroupId = question, variantGroupId = oldReply),
            message(otherQuestion, MessageRole.USER.name, "other branch", 3, 3).copy(parentMessageId = oldReply),
            message(Uuid.random().toString(), MessageRole.ASSISTANT.name, "other answer", 4, 4).copy(parentGroupId = otherQuestion),
            message(tool, MessageRole.ASSISTANT.name, "", 5, 5)
                .copy(parentMessageId = retry, parentGroupId = retry, toolCallInfoJson = toolPayload),
            message(retry, MessageRole.ASSISTANT.name, "chosen retry", 6, 6)
                .copy(parentGroupId = question, replyToMessageId = question, variantGroupId = oldReply, variantIndex = 1),
        )
        database.messageDao().upsertAll(rows)
        val repository = SessionRepository(
            sessionDao = database.sessionDao(),
            messageDao = database.messageDao(),
            database = database,
            context = context,
            messageImageStore = imageStore,
        )
        MessageFtsRuntime.useFts5 = true

        val fork = requireNotNull(repository.forkSession(source.id, retry))
        val copied = database.messageDao().observeBySession(fork).first()
        val projected = ConversationTree.build(repository.getAllMessagesForWarmup(fork)).displayMessages.forChatRequest()
        assertEquals(listOf("first", "chosen retry"), projected.map { it.content })
        assertEquals(3, copied.size)
        assertEquals(attachmentPayload, copied[0].attachmentsJson)
        assertEquals(toolPayload, copied[1].toolCallInfoJson)
        assertEquals(copied[2].id, copied[1].parentMessageId)
        assertEquals(copied[2].id, copied[1].parentGroupId)
        assertEquals(copied[0].id, copied[2].replyToMessageId)
        assertEquals(copied[2].id, database.sessionBranchHeadDao().get(fork)?.headMessageId)
        assertEquals(rows.map { it.id }, database.messageDao().observeBySession(source.id).first().map { it.id })
    }

    private fun message(id: String, role: String, content: String, seq: Long, commitSeq: Long) = MessageEntity(
        id = id,
        sessionId = "source-session",
        role = role,
        content = content,
        createdAt = 1_000L,
        seq = seq,
        commitSeq = commitSeq,
    )
}
