package io.zer0.muse.backup

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockk
import io.zer0.ai.core.MessageRole
import io.zer0.memory.fact.FactDb
import io.zer0.memory.fact.FactDbProvider
import io.zer0.memory.fact.FactStore
import io.zer0.memory.summary.MemoryDb
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.session.CARD_FAVORITE_SESSION_MARKER
import io.zer0.muse.data.session.LEGACY_MINI_FAVORITE_PREFIX
import io.zer0.muse.data.session.ConversationTurnEntity
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MessageImageStore
import io.zer0.muse.data.session.MessagePartEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.data.stats.AutoBackupLogDao
import io.zer0.muse.ui.chat.ChatInputDraft
import io.zer0.muse.ui.chat.ChatReplyDraft
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import kotlin.uuid.Uuid

/**
 * 叠加导入（[BackupImportMode.MERGE]）的契约。
 *
 * 三条不能被改掉的承诺：
 *  1. 本机原有会话与消息一条都不少；
 *  2. 备份里的对话以**新 id** 落库，引用关系（消息→会话、轮次→消息）整体重映射；
 *  3. 同一份备份导两次得到两份副本，而不是互相覆盖。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class BackupMergeImporterTest {

    private lateinit var context: Context
    private lateinit var db: MuseDb
    private lateinit var memoryDb: MemoryDb
    private lateinit var factDb: FactDb
    private lateinit var service: BackupService
    private lateinit var tempDir: File

    private val json = Json { encodeDefaults = true }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        File(context.filesDir, "restore-journal.json").delete()
        File(context.filesDir, "restore-staging").deleteRecursively()
        db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java)
            .allowMainThreadQueries()
            .addCallback(
                object : RoomDatabase.Callback() {
                    override fun onOpen(db: SupportSQLiteDatabase) {
                        // 生产库在 onOpen 启用外键：合并必须同样成立，否则真机才会炸。
                        db.setForeignKeyConstraintsEnabled(true)
                    }
                },
            )
            .build()
        memoryDb = Room.inMemoryDatabaseBuilder(context, MemoryDb::class.java)
            .allowMainThreadQueries()
            .build()
        factDb = Room.inMemoryDatabaseBuilder(context, FactDb::class.java)
            .allowMainThreadQueries()
            .build()
        tempDir = Files.createTempDirectory("backup-merge").toFile()
        val settings = mockk<SettingsRepository>(relaxed = true)
        every { settings.cloudBackupConfigFlow } returns flowOf(CloudBackupConfig())
        service = BackupService(
            db = db,
            memoryDb = memoryDb,
            factDb = factDb,
            cloudBackupService = mockk(relaxed = true),
            settings = settings,
            autoBackupLogDao = mockk<AutoBackupLogDao>(relaxed = true),
            sessionRepository = mockk<SessionRepository>(relaxed = true),
            restoreJournal = RestoreJournal(context),
            restoreStagingStore = RestoreStagingStore(context),
            context = context,
            factStore = mockk<FactStore>(relaxed = true),
            factDbProvider = mockk<FactDbProvider>(relaxed = true),
            messageImageStore = MessageImageStore(tempDir),
        )
    }

    @After
    fun tearDown() {
        db.close()
        memoryDb.close()
        factDb.close()
        tempDir.deleteRecursively()
        File(context.filesDir, "restore-journal.json").delete()
        File(context.filesDir, "restore-staging").deleteRecursively()
    }

    @Test
    fun incompleteTaskMergeRevertsOnlyTheUncommittedFiles() = runBlocking {
        val path = BackupStreamFiles.inboxPrefix + "d".repeat(64)
        val file = File(context.filesDir, path)
        file.parentFile?.mkdirs()
        val journal = RestoreJournal(context)
        val staging = RestoreStagingStore(context)
        for (committed in listOf(false, true)) {
            val id = "merged-$committed"
            val tasks = io.zer0.muse.quicktask.QuickTaskStore(context)
            val entry = journal.begin("merge", "fixture", 7, RestoreJournal.RecoveryFormat.TASK_MERGE)
            staging.writeTaskMerge(entry, RestoreStagingStore.TaskMergeRecovery(tasks.backupSnapshot(), listOf(path), id))
            journal.advance(entry, RestoreJournal.Phase.COMMITTING)
            file.writeText("fixture")
            if (committed) db.sessionDao().insert(SessionEntity(id, id, 1, 1))
            assertTrue(service.recoverIncompleteRestore())
            assertEquals(committed, file.exists())
            assertTrue(!journal.hasIncompleteRestore())
        }
        file.delete()
        Unit
    }

    @Test
    fun `merge keeps existing sessions and adds backup chats with fresh ids`() = runBlocking {
        val mine = SessionEntity(id = "mine-s1", title = "我的会话", createdAt = 10L, updatedAt = 20L)
        db.sessionDao().insert(mine)
        db.messageDao().upsert(
            MessageEntity(
                id = "mine-m1",
                sessionId = mine.id,
                role = "USER",
                content = "本机旧消息",
                createdAt = 11L,
            ),
        )

        val backupLines = ndjson(
            session("src-s1", "备份会话"),
            message("src-m1", "src-s1", "备份里的旧消息"),
        )

        val (sessions, messages) = invokeMerge(backupLines)

        assertEquals(1, sessions)
        assertEquals(1, messages)
        val allSessions = db.sessionDao().observeAll().first()
        assertEquals("本机会话必须原样保留", 2, allSessions.size)
        assertTrue(allSessions.any { it.id == mine.id })
        assertTrue(allSessions.any { it.title == "备份会话" })
        // 新会话不能沿用备份里的 id：否则再导一次会撞主键。
        assertTrue(allSessions.none { it.id == "src-s1" })
        assertEquals("合并进来的会话要重建上下文", true, allSessions.first { it.title == "备份会话" }.warmupPending)
        assertEquals("本机消息不能被删", 1, db.messageDao().observeBySession(mine.id).first().size)
    }

    @Test
    fun `merge remaps message ids and foreign keys so references stay intact`() = runBlocking {
        val backupLines = ndjson(
            session("src-s1", "备份会话"),
            message("src-m1", "src-s1", "第一条"),
            message("src-m2", "src-s1", "第二条"),
        )

        invokeMerge(backupLines)

        val merged = db.sessionDao().observeAll().first().single()
        val mergedMessages = db.messageDao().observeBySession(merged.id).first()
        assertEquals(2, mergedMessages.size)
        // 消息必须挂到新会话 id 上，且自身 id 也换新。
        assertTrue(mergedMessages.all { it.sessionId == merged.id })
        assertTrue(mergedMessages.none { it.id == "src-m1" || it.id == "src-m2" })
        assertEquals(setOf("第一条", "第二条"), mergedMessages.map { it.content }.toSet())
    }

    @Test
    fun `merge rekeys sent replies and quoted drafts to the same imported source`() = runBlocking {
        val sourceId = Uuid.random()
        val sessionId = "source-session"
        val draft = ChatInputDraft(reply = ChatReplyDraft(sourceId, MessageRole.ASSISTANT, "Original"))
        val session = SessionEntity(sessionId, "Imported quote", 1, 1, inputDraft = draft.encode())
        val origin = MessageEntity(sourceId.toString(), sessionId, "ASSISTANT", "Original", createdAt = 1)
        val reply = MessageEntity("reply", sessionId, "USER", "> Original\n\nFollow up", createdAt = 2, replyToMessageId = origin.id)

        invokeMerge(
            ndjson(
                typeLine("session", SessionEntity.serializer(), session),
                typeLine("message", MessageEntity.serializer(), reply),
                typeLine("message", MessageEntity.serializer(), origin),
            ),
        )

        val merged = db.sessionDao().observeAll().first().single()
        val messages = db.messageDao().observeBySession(merged.id).first()
        val remappedOrigin = messages.single { it.content == origin.content }
        val remappedReply = messages.single { it.content == reply.content }
        assertNotEquals(origin.id, remappedOrigin.id)
        assertEquals(remappedOrigin.id, remappedReply.replyToMessageId)
        assertEquals(Uuid.parse(remappedOrigin.id), ChatInputDraft.decode(merged.inputDraft).reply?.sourceId)
    }

    @Test
    fun `importing the same backup twice yields two independent copies`() = runBlocking {
        val backupLines = ndjson(
            session("src-s1", "备份会话"),
            message("src-m1", "src-s1", "内容"),
        )

        invokeMerge(backupLines)
        invokeMerge(backupLines)

        val allSessions = db.sessionDao().observeAll().first()
        assertEquals("同一份备份导两次应当得到两份副本", 2, allSessions.size)
        assertNotEquals("两次导入的会话 id 必须不同", allSessions[0].id, allSessions[1].id)
        val totalMessages = allSessions.sumOf { db.messageDao().observeBySession(it.id).first().size }
        assertEquals(2, totalMessages)
    }

    @Test
    fun `message referencing a session absent from the backup is skipped instead of orphaned`() = runBlocking {
        // 备份被手工裁剪：只剩消息、没有它所属的会话。
        val backupLines = ndjson(
            session("src-s1", "备份会话"),
            message("src-m1", "src-s1", "正常"),
            message("orphan-m", "missing-session", "孤儿"),
        )

        invokeMerge(backupLines)

        val merged = db.sessionDao().observeAll().first().single()
        val messages = db.messageDao().observeBySession(merged.id).first()
        assertEquals(1, messages.size)
        assertEquals("正常", messages.first().content)
        // 不允许留下指向不存在会话的消息。
        assertEquals(0, db.messageDao().observeBySession("missing-session").first().size)
    }

    @Test
    fun `merge does not import assistants from the backup`() = runBlocking {
        val backupLines = ndjson(
            session("src-s1", "备份会话"),
            message("src-m1", "src-s1", "内容"),
            typeLine(
                "assistant",
                AssistantEntity.serializer(),
                AssistantEntity(id = "src-assistant", name = "备份助手"),
            ),
        )

        invokeMerge(backupLines)

        assertEquals("合并不导入备份里的助手", 0, db.assistantDao().getAll().size)
    }

    @Test
    fun `conversation turn and message part follow the remapped session`() = runBlocking {
        val backupLines = ndjson(
            session("src-s1", "备份会话"),
            message("src-m1", "src-s1", "问题"),
            message("src-m2", "src-s1", "回答"),
            typeLine(
                "conversationTurn",
                ConversationTurnEntity.serializer(),
                ConversationTurnEntity(
                    turnId = "src-t1",
                    sessionId = "src-s1",
                    inputUserMessageId = "src-m1",
                    assistantMessageId = "src-m2",
                    phase = "DONE",
                    startedAt = 1L,
                    updatedAt = 2L,
                ),
            ),
            typeLine(
                "messagePart",
                MessagePartEntity.serializer(),
                MessagePartEntity(
                    messageId = "src-m1",
                    partIndex = 0,
                    kind = "TEXT",
                    text = "问题",
                    createdAt = 1L,
                ),
            ),
        )

        invokeMerge(backupLines)

        val merged = db.sessionDao().observeAll().first().single()
        val messages = db.messageDao().observeBySession(merged.id).first()
        val turns = db.conversationTurnDao().getAll()
        assertEquals(1, turns.size)
        assertEquals("轮次必须指向新会话", merged.id, turns.first().sessionId)
        val messageIds = messages.map { it.id }.toSet()
        assertTrue("轮次的输入消息要指向重映射后的消息", turns.first().inputUserMessageId in messageIds)
        assertTrue("轮次的回复消息要指向重映射后的消息", turns.first().assistantMessageId in messageIds)
        assertEquals(1, db.messagePartDao().getAll().size)
    }

    @Test
    fun mergeCountsOnlyLegacySessionsAndTheirOwnMessages() = runBlocking {
        val legacy = SessionEntity(id = "old", title = "旧会话", createdAt = 1L, updatedAt = 1L, isMiniPhone = true)
        val oldSession = typeLine("session", SessionEntity.serializer(), legacy)
        val orphan = message("orphan", "missing", "孤儿")
        invokeMerge(ndjson(session("normal", "普通"), oldSession, message("a", "old", "一"), message("b", "old", "二"), orphan))
        assertEquals(1, service.lastImportSummary?.skippedMiniPhoneSessions)
        assertEquals(2, service.lastImportSummary?.skippedMiniPhoneMessages)
        invokeMerge(ndjson(session("normal", "普通"), orphan))
        assertEquals(0, service.lastImportSummary?.skippedMiniPhoneSessions)
        assertEquals(0, service.lastImportSummary?.skippedMiniPhoneMessages)
        assertTrue(runCatching { invokeMerge(ndjson(oldSession, orphan)) }.isFailure)
        assertEquals(null, service.lastImportSummary)
    }

    private suspend fun invokeMerge(lines: Sequence<String>): Pair<Int, Int> = service.importPortableRecords(lines, BackupImportMode.MERGE)

    @Test
    fun `merge copies the packaged voice attachment and leaves the local file intact`() = runBlocking {
        val sourcePath = "voice_messages/fixture.ogg"
        val local = File(context.filesDir, sourcePath).apply {
            parentFile?.mkdirs()
            writeText("local bytes")
        }
        val inputMessage = MessageEntity(
            id = "old-msg",
            sessionId = "old-session",
            role = "USER",
            content = "voice",
            createdAt = 150,
            voiceUri = "file:///data/user/99/${context.packageName}/files/$sourcePath",
        )
        val binary = buildJsonObject {
            put("type", "binaryFile")
            put("path", sourcePath)
            put("content", java.util.Base64.getEncoder().encodeToString("packaged bytes".toByteArray()))
        }.toString()

        invokeMerge(ndjson(session("old-session", "Voice"), typeLine("message", MessageEntity.serializer(), inputMessage), binary))

        val session = db.sessionDao().observeAll().first().single()
        val imported = db.messageDao().observeBySession(session.id).first().single()
        val restored = File(checkNotNull(imported.voiceUri).removePrefix("file://"))
        assertEquals("packaged bytes", restored.readText())
        assertEquals("local bytes", local.readText())
        assertTrue(restored.canonicalPath.startsWith(context.filesDir.canonicalPath + File.separator))
    }

    @Test
    fun mergeKeepsOnlyValidFavoriteSnapshotContainersProtected() = runBlocking {
        val original = SessionEntity(
            "local-cards", "Cards", 1L, 2L, archived = true, folderId = CARD_FAVORITE_SESSION_MARKER,
        )
        val local = MessageEntity(
            "local-card", original.id, "ASSISTANT", "Local snapshot", createdAt = 3L,
            favorite = true, favoriteTag = "local",
        )
        db.sessionDao().insert(original)
        db.messageDao().upsert(local)
        val archivedSnapshot = local.copy(content = "Backup snapshot", favoriteTag = "backup", superseded = true)
        val ordinary = original.copy(id = "invalid-marker", title = "Invalid marker", archived = false)
        val external = original.copy(id = "external-marker", title = "External marker", externalA2aSession = true)

        assertEquals(3 to 1, invokeMerge(ndjson(
            typeLine("session", SessionEntity.serializer(), original),
            typeLine("session", SessionEntity.serializer(), ordinary),
            typeLine("session", SessionEntity.serializer(), external),
            typeLine("message", MessageEntity.serializer(), archivedSnapshot),
        )))

        val imported = db.messageDao().observeAllFavorites().first().map { it.entity }
            .single { it.content == archivedSnapshot.content }
        assertNotEquals(local.id, imported.id)
        assertNotEquals(original.id, imported.sessionId)
        assertEquals(archivedSnapshot.favoriteTag, imported.favoriteTag)
        assertEquals(archivedSnapshot.createdAt, imported.createdAt)
        assertTrue(imported.superseded)
        assertEquals(CARD_FAVORITE_SESSION_MARKER, db.messageDao().findFavoriteMessageSource(imported.id)?.folderId)
        assertEquals(local, db.messageDao().getByMessageId(local.id))
        val main = db.sessionDao().observeAll().first().associateBy { it.title }
        assertEquals(null, main.getValue(ordinary.title).folderId)
        assertEquals(null, main.getValue(external.title).folderId)
        val clearable = db.sessionDao().conversationIdsForDeletion()
        assertTrue(original.id !in clearable)
        assertTrue(imported.sessionId !in clearable)
    }

    @Test
    fun mergeKeepsOldFavoritesAndUnstarredCopiesAcrossRepeatedCollisions() = runBlocking {
        val source = SessionEntity("source-mini", "Private contact", 1L, 2L, isMiniPhone = true, inputDraft = "private draft")
        val canonical = LEGACY_MINI_FAVORITE_PREFIX + source.id
        val local = SessionEntity(canonical, "", 0L, 0L, archived = true, ignoreMemory = true,
            folderId = CARD_FAVORITE_SESSION_MARKER)
        val localMessage = MessageEntity("local", local.id, "USER", "On-device original", createdAt = 2L,
            superseded = true, favorite = true)
        db.sessionDao().insert(local)
        db.messageDao().upsert(localMessage)
        val raw = localMessage.copy(id = "raw", sessionId = source.id, favoriteTag = "kept",
            parentMessageId = "ignored", reasoning = "private thought", superseded = false)
        val unstarred = localMessage.copy(id = "unstarred", favorite = false, content = "Backup original")
        val records = arrayOf(
            typeLine("session", SessionEntity.serializer(), source),
            typeLine("session", SessionEntity.serializer(), local),
            typeLine("message", MessageEntity.serializer(), raw),
            typeLine("message", MessageEntity.serializer(), unstarred),
            message("ignored", source.id, "Private non-favorite"),
        )
        repeat(2) { assertEquals(2 to 2, invokeMerge(ndjson(*records))) }
        val copies = db.sessionDao().observeAll().first().filter { it.id != local.id }
        assertEquals(4, copies.size)
        assertTrue(copies.all { it.id.startsWith(LEGACY_MINI_FAVORITE_PREFIX) && it.id.endsWith(source.id) && it.inputDraft.isEmpty() })
        val copyMessages = db.messageDao().getByIds(db.messageDao().getAllMessageIds())
        assertEquals(2, copyMessages.count { !it.favorite && it.superseded && it.content == unstarred.content })
        assertEquals(2, copyMessages.count { it.favoriteTag == "kept" && it.superseded && it.parentMessageId == null })
        assertTrue(copyMessages.none { it.content == "Private non-favorite" })
        assertEquals(localMessage, db.messageDao().getByMessageId(localMessage.id))
    }

    @Test
    fun mergeRemapsTheSourceOfARetainedFavoriteWithoutUnhidingItsQuestion() = runBlocking {
        val source = SessionEntity("context-source", "Context source", 1L, 2L, isAgentSession = true)
        val parent = MessageEntity(
            "context-parent", source.id, "USER", "Question", createdAt = 3L, superseded = true, contextOnly = true,
        )
        val answer = MessageEntity(
            "context-answer", source.id, "ASSISTANT", "Answer", createdAt = 4L, favorite = true, superseded = true,
            parentMessageId = parent.id, parentGroupId = parent.id, replyToMessageId = parent.id,
        )
        db.sessionDao().insert(source)
        db.messageDao().upsert(parent)
        db.messageDao().upsert(answer)
        assertEquals(1 to 2, invokeMerge(ndjson(
            typeLine("session", SessionEntity.serializer(), source),
            typeLine("message", MessageEntity.serializer(), answer),
            typeLine("message", MessageEntity.serializer(), parent),
        )))

        val imported = db.sessionDao().observeAll().first().single { it.id != source.id }
        val copied = db.messageDao().observeAllFavorites().first().map { it.entity }.single { it.sessionId == imported.id }
        val question = checkNotNull(db.messageDao().getById(imported.id, checkNotNull(copied.parentMessageId)))
        assertNotEquals(parent.id, question.id)
        assertTrue(question.contextOnly && question.superseded && !question.favorite)
        assertEquals(question.id, copied.replyToMessageId)
        assertEquals(question.id, copied.parentGroupId)
        assertTrue(db.messageDao().getRecentBySession(imported.id, 10).isEmpty())
        assertTrue(db.messageDao().observeRetainedFavorites().first().isEmpty())
        assertEquals(parent, db.messageDao().getById(source.id, parent.id))
    }

    private fun session(id: String, title: String): String = typeLine(
        "session",
        SessionEntity.serializer(),
        SessionEntity(id = id, title = title, createdAt = 100L, updatedAt = 200L),
    )

    private fun message(id: String, sessionId: String, content: String): String = typeLine(
        "message",
        MessageEntity.serializer(),
        MessageEntity(
            id = id,
            sessionId = sessionId,
            role = "USER",
            content = content,
            createdAt = 150L,
        ),
    )

    private fun <T> typeLine(type: String, serializer: KSerializer<T>, value: T): String = buildJsonObject {
        put("type", type)
        put("data", json.encodeToJsonElement(serializer, value))
    }.toString()

    private fun ndjson(vararg lines: String): Sequence<String> {
        val counts = lines.map { decodeBackupRecord(it) }.groupingBy {
            ndjsonTypeToMetaKey.getValue(it.getValue("type").jsonPrimitive.content)
        }.eachCount()
        val meta = buildJsonObject {
            put("type", "meta")
            put("version", 4)
            (portableRequiredCounts(4) + counts.keys).forEach { put(it, counts[it] ?: 0) }
        }
        return sequenceOf(meta.toString()) + lines.asSequence()
    }
}
