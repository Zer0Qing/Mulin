package io.zer0.muse.data.session

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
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
import java.io.File
import java.util.UUID

/**
 * 删会话时「FTS 索引必须排在 messages 级联删之前」这条顺序的守卫与实验。
 *
 * 结论（本轮做实验得出，之前只有一句注释）：
 *
 *  - **fts5 模式下顺序无所谓**：`MessageFtsRuntime.useFts5 = true` 时所有 `syncFts*` 都是空操作，
 *    索引由 DDL 里的 `messages_fts_ad`（AFTER DELETE ON messages）触发器维护；
 *  - **fts4 模式下顺序是必须的**，而 `MessageFtsRuntime.useFts5` 的**默认值就是 false** ——
 *    也就是说这是生产默认路径。`deleteFtsBySession` 的 SQL 是
 *    `DELETE FROM messages_fts WHERE message_id IN (SELECT id FROM messages WHERE sessionId = :s)`：
 *    等 messages 被级联删完再跑，子查询为空，**索引一行都删不掉**。
 *
 * 表现不是崩溃，是「会话已经删了，搜索还能搜到它的消息」——
 * 点进去要么空白、要么打开一个不存在的会话。所以这条值得钉住。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SessionFtsDeleteOrderTest {

    private lateinit var context: Context
    private lateinit var database: MuseDb
    private lateinit var repository: SessionRepository
    private var previousFtsMode = false
    private lateinit var imageDirectory: File
    private val sessionId = "fts-order-session"

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        previousFtsMode = MessageFtsRuntime.useFts5
        // 生产默认就是 fts4（useFts5=false），这里显式写死，避免以后默认值变了这条测试悄悄失效
        MessageFtsRuntime.useFts5 = false
        database = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java)
            .addCallback(
                object : RoomDatabase.Callback() {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(MessageFtsDdl.createSql(useFts5 = false))
                    }

                    override fun onOpen(db: SupportSQLiteDatabase) {
                        db.setForeignKeyConstraintsEnabled(true)
                    }
                },
            )
            .build()
        imageDirectory = File(context.cacheDir, "fts-order-${UUID.randomUUID()}")
        repository = SessionRepository(
            sessionDao = database.sessionDao(),
            messageDao = database.messageDao(),
            database = database,
            context = context,
            messageImageStore = MessageImageStore(imageDirectory),
        )
    }

    @After
    fun tearDown() {
        database.close()
        runCatching { imageDirectory.deleteRecursively() }
        MessageFtsRuntime.useFts5 = previousFtsMode
    }

    private fun countRows(table: String): Int = database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $table").use { c ->
        if (c.moveToFirst()) c.getInt(0) else -1
    }

    @Test
    fun assistantRecallFiltersBeforeLimitWithoutChangingUserSearch() = runBlocking {
        val now = System.currentTimeMillis()
        for ((index, id) in listOf("allowed", "off", "other").withIndex()) {
            database.sessionDao().insert(
                SessionEntity(
                    id,
                    id,
                    now,
                    now,
                    assistantId = if (id == "other") "b" else "a",
                    ignoreMemory = id == "off",
                ),
            )
            repository.appendMessage(id, UIMessage(role = MessageRole.USER, content = "蓝鲸计划", createdAt = now + index))
        }
        for (query in listOf("蓝鲸计划", "鲸")) {
            assertEquals(listOf("allowed"), repository.searchRecallMessages("a", query, 1).map { it.sessionId })
            assertEquals(3, repository.searchMessages(query).size)
            assertTrue(repository.searchMessagesInSession("off", query).isEmpty())
        }
        database.sessionDao().setIgnoreMemory("allowed", true)
        assertTrue(repository.searchRecallMessages("a", "鲸", 1).isEmpty())
    }

    private fun seed(): String {
        val now = System.currentTimeMillis()
        runBlocking {
            database.sessionDao().insert(
                SessionEntity(id = sessionId, title = "fts order", createdAt = now, updatedAt = now),
            )
            repository.appendMessage(
                sessionId,
                UIMessage(role = MessageRole.USER, content = "蓝鲸计划的第一条备注", createdAt = now),
            )
            repository.appendMessage(
                sessionId,
                UIMessage(role = MessageRole.ASSISTANT, content = "已记录蓝鲸计划", createdAt = now + 1),
            )
        }
        return sessionId
    }

    @Test
    fun `global search omits removed messages and saved card snapshots in both query paths`() = runBlocking {
        val now = System.currentTimeMillis()
        val removed = UIMessage(role = MessageRole.USER, content = "蓝鲸计划", createdAt = now)
        val live = UIMessage(role = MessageRole.ASSISTANT, content = "写入蓝鲸计划", createdAt = now + 1)
        database.sessionDao().insert(SessionEntity(sessionId, "Local chat", now, now, archived = true))
        database.sessionDao().insert(
            SessionEntity("cards", "Saved cards", now, now, folderId = CARD_FAVORITE_SESSION_MARKER, archived = true),
        )
        repository.appendMessage(sessionId, removed)
        repository.appendMessage(sessionId, live)
        repository.appendMessage("cards", UIMessage(role = MessageRole.ASSISTANT, content = "蓝鲸计划", createdAt = now + 2))
        database.openHelper.writableDatabase.compileStatement("UPDATE messages SET deletedAt = ? WHERE id = ?").use { write ->
            write.bindLong(1, now)
            write.bindString(2, removed.id.toString())
            assertEquals(1, write.executeUpdateDelete())
        }
        assertEquals(3, countRows("messages_fts"))

        for (query in listOf("蓝鲸计划", "鲸")) {
            assertEquals(listOf(live.id.toString()), repository.searchMessages(query).map { it.messageId })
            assertEquals(listOf(live.id.toString()), repository.searchMessagesInSession(sessionId, query).map { it.messageId })
        }
        assertEquals(sessionId, repository.getSearchConversation(sessionId, live.id.toString())?.id)
        assertEquals(null, repository.getSearchConversation(sessionId, removed.id.toString()))
        assertEquals(null, repository.getSearchConversation("cards"))
        assertEquals(null, repository.getTaskConversation(sessionId))
    }

    @Test
    fun bulkDeleteRemovesConversationIndexButPreservesCardIndex() = runBlocking {
        seed()
        repository.favoriteCard("independent", "html", "<html>saved</html>")
        assertEquals(3, countRows("messages_fts"))
        assertEquals(listOf(sessionId), repository.hardDeleteAllSessions())
        assertEquals(1, countRows("messages_fts"))
        assertEquals(1, countRows("messages"))
        assertTrue(repository.searchMessages("蓝鲸计划").isEmpty())
    }

    @Test
    fun `fts4 模式下写入消息会同步进索引（否则后面的断言都是空的）`() {
        seed()

        // 这条是"实验装置自检"：如果索引压根没被写过，那"删完应为 0"就是恒真断言
        assertTrue(
            "前置条件不成立：fts4 索引没被写入，这条测试将什么都测不到",
            countRows("messages_fts") >= 1,
        )
        assertEquals(2, countRows("messages"))
    }

    @Test
    fun `删会话不留孤儿索引 —— FTS 必须排在级联删之前`() {
        seed()
        val indexedBefore = countRows("messages_fts")
        assertTrue(indexedBefore >= 1)

        runBlocking { repository.deleteSession(sessionId) }

        assertEquals("messages 应已被级联删掉", 0, countRows("messages"))
        assertEquals(
            "messages_fts 留了孤儿行：会话删了但搜索还能搜到它的消息，" +
                "点进去是一个不存在的会话。原因是 deleteFtsBySession 依赖 messages 子查询，" +
                "必须排在 messages 被级联删之前",
            0,
            countRows("messages_fts"),
        )
    }

    @Test
    fun `deleted text stays out of both search paths and restoring repairs a missing legacy index`() = runBlocking {
        seed()
        assertEquals(2, repository.searchMessages("蓝鲸计划").size)

        repository.softDeleteSession(sessionId)
        assertEquals(2, countRows("messages_fts"))
        assertTrue(repository.searchMessages("蓝鲸计划").isEmpty())
        assertTrue(repository.searchMessages("蓝").isEmpty())
        assertTrue(database.messageDao().searchMessageContentLikeInSession(sessionId, "%蓝鲸%").isEmpty())

        database.messageFtsDao().deleteFtsBySession(sessionId)
        assertEquals(SessionRepository.RestoreDestination.Chats, repository.restoreSession(sessionId))
        assertEquals(2, repository.searchMessages("蓝鲸计划").size)
        assertEquals(null, repository.restoreSession(sessionId))
        assertEquals(2, countRows("messages_fts"))
        assertFalse(repository.deleteRecentlyDeletedSession(sessionId))
        assertEquals(2, countRows("messages"))
    }

    @Test
    fun `an earlier deletion cannot act on a new trash record and folder counts follow visibility`() = runBlocking {
        val folder = "trash-folder"
        database.folderDao().insert(FolderEntity(folder, "Trash folder"))
        val id = repository.createSession(folderId = folder)
        val discarded = requireNotNull(database.sessionDao().getById(id))
        assertEquals(1, database.folderDao().getById(folder)?.sessionCount)

        repository.softDeleteSession(id)
        val first = requireNotNull(database.sessionDao().getById(id)?.deletedAt)
        assertEquals(0, database.folderDao().getById(folder)?.sessionCount)
        assertEquals(SessionRepository.RestoreDestination.Chats, repository.restoreSession(id, expectedDeletedAt = first))
        assertEquals(1, database.folderDao().getById(folder)?.sessionCount)

        database.sessionDao().softDelete(id, first + 1)
        assertFalse(repository.deleteRecentlyDeletedSession(id, expectedDeletedAt = first))
        assertEquals(null, repository.restoreSession(id, expectedDeletedAt = first))
        assertEquals(discarded.id, database.sessionDao().getById(id)?.id)
        assertTrue(repository.deleteRecentlyDeletedSession(id, expectedDeletedAt = first + 1))
        assertEquals(0, database.folderDao().getById(folder)?.sessionCount)
    }

    @Test
    fun `expired conversations cannot be restored before cleanup and failed cleanup leaves other conversations alone`() = runBlocking {
        val folder = "expiry-folder"
        database.folderDao().insert(FolderEntity(folder, "Expiry folder"))
        val live = repository.createSession(folderId = folder)
        val expired = repository.createSession(folderId = folder)
        val blocked = repository.createSession(folderId = folder)
        val now = System.currentTimeMillis()
        val expiredAt = now - 8L * 24 * 60 * 60 * 1000
        database.sessionDao().softDelete(expired, expiredAt)
        database.sessionDao().softDelete(blocked, now - 9L * 24 * 60 * 60 * 1000)
        assertEquals(null, repository.restoreSession(expired, expectedDeletedAt = expiredAt))
        assertEquals(expiredAt, repository.getSessionById(expired)?.deletedAt)
        database.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER prevent_expiry BEFORE DELETE ON sessions WHEN OLD.id = '$blocked' BEGIN SELECT RAISE(IGNORE); END",
        )
        repository.purgeOldDeletedSessions()
        assertEquals(null, repository.getSessionById(expired))
        assertTrue(repository.getSessionById(blocked)?.deletedAt != null)
        assertTrue(repository.getSessionById(live)?.deletedAt == null)
        assertEquals(1, database.folderDao().getById(folder)?.sessionCount)
    }

    @Test
    fun `purging the trash leaves unrelated FTS rows alone and restoring an archive retains its destination`() = runBlocking {
        seed()
        repository.purgeOldDeletedSessions()
        assertEquals(2, countRows("messages_fts"))

        val now = System.currentTimeMillis()
        val expired = "expired-fts-chat"
        database.sessionDao().insert(SessionEntity(expired, "Expired", now, now))
        repository.appendMessage(expired, UIMessage(role = MessageRole.USER, content = "独有的过期会话内容", createdAt = now))
        database.sessionDao().softDelete(expired, now - 8L * 24 * 60 * 60 * 1000)
        assertEquals(3, countRows("messages_fts"))

        repository.purgeOldDeletedSessions()
        assertEquals(2, countRows("messages_fts"))
        assertEquals(2, repository.searchMessages("蓝鲸计划").size)
        assertEquals(null, repository.getSessionById(expired))

        repository.setArchived(sessionId, archived = true)
        repository.softDeleteSession(sessionId)
        assertEquals(SessionRepository.RestoreDestination.Archive, repository.restoreSession(sessionId))
        assertTrue(repository.getSessionById(sessionId)?.archived == true)
    }
}
