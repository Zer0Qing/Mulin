package io.zer0.muse.backup

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockk
import io.zer0.memory.fact.FactDb
import io.zer0.memory.fact.FactDbProvider
import io.zer0.memory.fact.FactStore
import io.zer0.memory.summary.MemoryDb
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.session.CARD_FAVORITE_SESSION_MARKER
import io.zer0.muse.data.session.LEGACY_MINI_FAVORITE_PREFIX
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.isLegacyMiniFavoriteContainer
import io.zer0.muse.data.session.MessageImageStore
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.data.stats.AutoBackupLogDao
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

/**
 * 恢复侧与迁移侧口径一致的守护：旧小手机的私信会话不进库。
 *
 * 121→122 迁移已经把库里的 `isMiniPhone = 1` 会话连同消息删掉，主列表也不再过滤它们；
 * 若恢复路径把旧备份里的这些行原样写回，用户会看到一堆"凭空冒出来的会话"。
 * 这里用两条真实恢复路径（NDJSON 流式 / 单 JSON）验证：写入前就被过滤，普通会话不受影响。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class BackupRestoreSkipsMiniPhoneTest {

    private lateinit var context: Context
    private lateinit var museDb: MuseDb
    private lateinit var memoryDb: MemoryDb
    private lateinit var factDb: FactDb
    private lateinit var imageStore: MessageImageStore
    private lateinit var tempDir: File

    private val normalSession = SessionEntity(id = "s-normal", title = "普通会话", createdAt = 1L, updatedAt = 1L)
    private val miniSession = SessionEntity(
        id = "s-mini",
        title = "旧小手机私信",
        createdAt = 1L,
        updatedAt = 1L,
        isMiniPhone = true,
    )
    private val normalMessage = MessageEntity(
        id = "m-normal",
        sessionId = "s-normal",
        role = "USER",
        content = "普通会话的消息",
        createdAt = 1L,
    )
    private val miniMessage = MessageEntity(
        id = "m-mini",
        sessionId = "s-mini",
        role = "USER",
        content = "旧小手机私信的消息",
        createdAt = 1L,
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        File(context.filesDir, "restore-journal.json").delete()
        File(context.filesDir, "restore-staging").deleteRecursively()
        museDb = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java)
            .allowMainThreadQueries()
            .build()
        memoryDb = Room.inMemoryDatabaseBuilder(context, MemoryDb::class.java)
            .allowMainThreadQueries()
            .build()
        factDb = Room.inMemoryDatabaseBuilder(context, FactDb::class.java)
            .allowMainThreadQueries()
            .build()
        tempDir = Files.createTempDirectory("backup-miniphone-restore").toFile()
        imageStore = MessageImageStore(tempDir)
    }

    @After
    fun tearDown() {
        museDb.close()
        memoryDb.close()
        factDb.close()
        tempDir.deleteRecursively()
        File(context.filesDir, "restore-journal.json").delete()
        File(context.filesDir, "restore-staging").deleteRecursively()
    }

    @Test
    fun `NDJSON 恢复跳过旧小手机会话与其消息`() = runBlocking {
        val service = newService()

        invokeNdJsonRecovery(
            service,
            sequenceOf(
                // meta 声明的是备份里的原始条数(2/2)，恢复后实际入库应为 1/1
                metaLine(sessions = 2, messages = 2),
                dataLine("session", SessionEntity.serializer(), normalSession),
                dataLine("session", SessionEntity.serializer(), miniSession),
                dataLine("message", MessageEntity.serializer(), normalMessage),
                dataLine("message", MessageEntity.serializer(), miniMessage),
            ),
        )

        assertOnlyNormalSessionRestored()
    }

    @Test
    fun `单 JSON 备份恢复跳过旧小手机会话与其消息`() = runBlocking {
        val service = newService()
        val backup = BackupService.Backup(
            exportedAt = 1L,
            sessions = listOf(normalSession, miniSession),
            messages = listOf(normalMessage, miniMessage),
        )

        invokeLegacyImport(service, backup)

        assertOnlyNormalSessionRestored()
    }

    @Test
    fun legacyJsonRecoveryPreservesSnapshotsWithAContainerCollision() = runBlocking {
        val service = newService()
        val legacy = miniSession.copy(inputDraft = "private draft", lastMessagePreview = "private preview")
        val existingId = LEGACY_MINI_FAVORITE_PREFIX + legacy.id
        val existing = SessionEntity(existingId, "", 0L, 0L, archived = true, ignoreMemory = true,
            folderId = CARD_FAVORITE_SESSION_MARKER)
        val saved = miniMessage.copy(id = "saved", favorite = false, sessionId = existing.id, superseded = true)
        val kept = miniMessage.copy(id = "kept", favorite = true, favoriteTag = "saved",
            parentMessageId = miniMessage.id, reasoning = "hidden reasoning", imageUrlsJson = """["https://example.invalid/image.png"]""")
        val removed = miniMessage.copy(id = "removed", favorite = true, deletedAt = 42L)

        assertEquals(2 to 2, invokeLegacyImport(service, BackupService.Backup(
            version = 5, exportedAt = 10L, sessions = listOf(legacy, existing),
            messages = listOf(kept, removed, miniMessage, saved),
        )))

        val savedRestored = checkNotNull(museDb.messageDao().getByMessageId(saved.id))
        val keptRestored = checkNotNull(museDb.messageDao().getByMessageId(kept.id))
        assertEquals(existingId, savedRestored.sessionId)
        assertTrue(!savedRestored.favorite && savedRestored.superseded)
        assertTrue(keptRestored.sessionId.startsWith(LEGACY_MINI_FAVORITE_PREFIX) && keptRestored.sessionId != existingId)
        assertTrue(keptRestored.sessionId.endsWith(":" + legacy.id))
        val container = checkNotNull(museDb.sessionDao().getById(keptRestored.sessionId))
        assertTrue(container.isLegacyMiniFavoriteContainer() && container.inputDraft.isEmpty())
        assertEquals(kept.content, keptRestored.content)
        assertEquals(kept.createdAt, keptRestored.createdAt)
        assertEquals(kept.favoriteTag, keptRestored.favoriteTag)
        assertEquals(kept.imageUrlsJson, keptRestored.imageUrlsJson)
        assertNull(keptRestored.parentMessageId)
        assertNull(keptRestored.reasoning)
        assertNull(museDb.messageDao().getByMessageId(removed.id))
        assertNull(museDb.messageDao().getByMessageId(miniMessage.id))
        assertNull(museDb.sessionDao().getById(legacy.id))
        assertTrue(museDb.sessionDao().conversationIdsForDeletion().isEmpty())
    }

    @Test
    fun ndjsonKeepsLegacyFavoritesAndRoundTripsFullBackup() = runBlocking {
        val service = newService()
        val miniFavorite = miniMessage.copy(id = "retained", favorite = true, favoriteTag = "kept",
            parentMessageId = normalMessage.id, replyToMessageId = miniMessage.id)
        assertEquals(2 to 2, invokeNdJsonRecovery(service, sequenceOf(
            metaLine(sessions = 2, messages = 3),
            dataLine("session", SessionEntity.serializer(), normalSession),
            dataLine("session", SessionEntity.serializer(), miniSession),
            dataLine("message", MessageEntity.serializer(), normalMessage),
            dataLine("message", MessageEntity.serializer(), miniMessage),
            dataLine("message", MessageEntity.serializer(), miniFavorite),
        )))
        val old = checkNotNull(museDb.messageDao().getByMessageId(miniFavorite.id))
        val container = checkNotNull(museDb.sessionDao().getById(old.sessionId))
        assertEquals(LEGACY_MINI_FAVORITE_PREFIX + miniSession.id, old.sessionId)
        assertTrue(old.favorite && old.superseded && container.isLegacyMiniFavoriteContainer())
        assertNull(old.parentMessageId)
        assertNull(old.replyToMessageId)
        val unstarred = old.copy(favorite = false)
        museDb.messageDao().upsert(unstarred)
        val archive = File(tempDir, "round-trip.json").apply { createNewFile() }
        service.exportStreaming(context, Uri.fromFile(archive))
        service.import(context, Uri.fromFile(archive), mode = BackupImportMode.OVERWRITE)
        assertEquals(unstarred, museDb.messageDao().getByMessageId(unstarred.id))
        assertEquals(container, museDb.sessionDao().getById(container.id))
        assertNull(museDb.messageDao().getByMessageId(miniMessage.id))
    }

    @Test
    fun ndjsonRejectsDuplicateMessageAndForgedSnapshotBeforeOverwrite() = runBlocking {
        museDb.sessionDao().insert(normalSession)
        museDb.messageDao().upsert(normalMessage)
        val service = newService()
        val favorite = miniMessage.copy(favorite = true)
        val duplicate = sequenceOf(
            metaLine(sessions = 1, messages = 2),
            dataLine("session", SessionEntity.serializer(), miniSession),
            dataLine("message", MessageEntity.serializer(), favorite),
            dataLine("message", MessageEntity.serializer(), favorite),
        )
        assertTrue(runCatching { invokeNdJsonRecovery(service, duplicate) }.isFailure)
        val forged = miniSession.copy(id = LEGACY_MINI_FAVORITE_PREFIX + "forged", folderId = CARD_FAVORITE_SESSION_MARKER)
        assertTrue(runCatching {
            invokeNdJsonRecovery(service, sequenceOf(
                metaLine(sessions = 1, messages = 0),
                dataLine("session", SessionEntity.serializer(), forged),
            ))
        }.isFailure)
        assertEquals(normalSession, museDb.sessionDao().getById(normalSession.id))
        assertEquals(normalMessage, museDb.messageDao().getByMessageId(normalMessage.id))
    }

    private suspend fun assertOnlyNormalSessionRestored() {
        assertEquals(
            "只应恢复普通会话，旧小手机私信会话不得进库",
            listOf("s-normal"),
            museDb.sessionDao().observeAll().first().map { it.id },
        )
        assertEquals(
            "普通会话的消息必须原样恢复",
            "普通会话的消息",
            museDb.messageDao().getByMessageId("m-normal")?.content,
        )
        assertNull(
            "旧小手机会话的消息不得进库",
            museDb.messageDao().getByMessageId("m-mini"),
        )
    }

    // ── 夹具 ────────────────────────────────────────────────────────────

    private fun newService(): BackupService {
        val settings = mockk<SettingsRepository>(relaxed = true)
        every { settings.cloudBackupConfigFlow } returns flowOf(CloudBackupConfig())
        val sessionRepository = mockk<SessionRepository>(relaxed = true)
        return BackupService(
            db = museDb,
            memoryDb = memoryDb,
            factDb = factDb,
            cloudBackupService = mockk(relaxed = true),
            settings = settings,
            autoBackupLogDao = mockk<AutoBackupLogDao>(relaxed = true),
            sessionRepository = sessionRepository,
            restoreJournal = RestoreJournal(context),
            restoreStagingStore = RestoreStagingStore(context),
            context = context,
            factStore = mockk<FactStore>(relaxed = true),
            factDbProvider = mockk<FactDbProvider>(relaxed = true),
            messageImageStore = imageStore,
        )
    }

    private fun metaLine(sessions: Int, messages: Int): String = buildJsonObject {
        put("type", "meta")
        put("version", 4)
        portableRequiredCounts(4).forEach { put(it, 0) }
        put("sessions", sessions)
        put("messages", messages)
    }.toString()

    private val backupJson = Json { encodeDefaults = true }

    private fun <T> dataLine(type: String, serializer: kotlinx.serialization.KSerializer<T>, value: T): String = buildJsonObject {
        put("type", type)
        put("data", backupJson.encodeToJsonElement(serializer, value))
    }.toString()

    /** 走真实的 NDJSON 恢复入口（含恢复账本与回滚包装）。 */
    private suspend fun invokeNdJsonRecovery(service: BackupService, lines: Sequence<String>): Pair<Int, Int> =
        withBackupImportWriteGate { service.importPortableRecords(lines, BackupImportMode.OVERWRITE) }

    /** 走真实的单 JSON 恢复落库路径。 */
    private suspend fun invokeLegacyImport(service: BackupService, backup: BackupService.Backup): Pair<Int, Int> {
        val archive = File(tempDir, "legacy-backup.json").apply {
            writeText(backupJson.encodeToString(BackupService.Backup.serializer(), backup))
        }
        return service.import(context, Uri.fromFile(archive), mode = BackupImportMode.OVERWRITE)
    }
}
