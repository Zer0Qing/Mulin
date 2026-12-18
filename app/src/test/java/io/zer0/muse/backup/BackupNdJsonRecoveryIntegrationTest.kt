package io.zer0.muse.backup

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.zer0.common.AppJson
import io.zer0.memory.fact.FactDb
import io.zer0.memory.fact.FactDbProvider
import io.zer0.memory.fact.FactEntity
import io.zer0.memory.fact.FactStore
import io.zer0.memory.summary.MemoryDb
import io.zer0.memory.summary.SessionSummaryEntity
import io.zer0.muse.data.AtomicFileStore
import io.zer0.muse.data.SecureKeyCipher
import io.zer0.muse.data.SecureKeyStore
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.assistant.AssistantRoleRevision
import io.zer0.muse.data.assistant.roleProfile
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.data.knowledge.KnowledgeStudyTopicEntity
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MessageFtsDdl
import io.zer0.muse.data.session.MessageFtsRuntime
import io.zer0.muse.data.session.MessageImageStore
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.data.stats.AutoBackupLogDao
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class BackupNdJsonRecoveryIntegrationTest {

    private lateinit var context: Context
    private lateinit var museDb: MuseDb
    private lateinit var memoryDb: MemoryDb
    private lateinit var factDb: FactDb
    private lateinit var imageStore: MessageImageStore
    private lateinit var tempDir: File
    private var originalFtsMode = false

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        File(context.filesDir, "restore-journal.json").delete()
        File(context.filesDir, "restore-staging").deleteRecursively()
        originalFtsMode = MessageFtsRuntime.useFts5
        MessageFtsRuntime.useFts5 = false
        museDb = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java)
            .allowMainThreadQueries()
            .addCallback(object : RoomDatabase.Callback() {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(MessageFtsDdl.createSql(useFts5 = false))
                }
            })
            .build()
        memoryDb = Room.inMemoryDatabaseBuilder(context, MemoryDb::class.java)
            .allowMainThreadQueries()
            .build()
        factDb = Room.inMemoryDatabaseBuilder(context, FactDb::class.java)
            .allowMainThreadQueries()
            .build()
        tempDir = Files.createTempDirectory("backup-recovery-images").toFile()
        imageStore = MessageImageStore(tempDir)
    }

    @After
    fun tearDown() {
        MessageFtsRuntime.useFts5 = originalFtsMode
        museDb.close()
        memoryDb.close()
        factDb.close()
        tempDir.deleteRecursively()
        File(context.filesDir, "restore-journal.json").delete()
        File(context.filesDir, "restore-staging").deleteRecursively()
    }

    @Test
    fun scopedArchiveCannotOverwriteAndRestoresOnlySelectedNotes() = runBlocking {
        val existing = SessionEntity("live-session", "Existing", 1, 1)
        museDb.sessionDao().insert(existing)
        val notes = listOf(
            io.zer0.muse.data.quicknote.QuickNoteEntity("one", "One", "text", emptyList()),
            io.zer0.muse.data.quicknote.QuickNoteEntity("two", "Two", "text", emptyList(), reminderAt = 123L),
        )
        val noteLines = notes.map { dataLine("quickNote", io.zer0.muse.data.quicknote.QuickNoteEntity.serializer(), it) }
        val chat = SessionEntity("incoming-session", "Incoming", 1, 1)
        val archive = scopedArchive(sessions = 1, notes = 2, data = noteLines + dataLine("session", SessionEntity.serializer(), chat))
        val service = newService(mockk(), mockk(relaxed = true))
        assertTrue(runCatching {
            service.prepareImport(context, Uri.fromFile(archive), null).use { unsafe ->
                service.importPrepared(context, unsafe, BackupImportMode.OVERWRITE)
            }
        }.isFailure)
        service.prepareImport(context, Uri.fromFile(archive), null).use { prepared ->
            assertTrue(prepared.preview.selectiveOnly)
            val differences = service.inspectSelectiveRestore(prepared)
            val selection = SelectiveRestore(differences.filterKeys { it == SelectiveBackupCategory.NOTES })
            assertEquals(0 to 0, service.importPrepared(context, prepared, BackupRestoreChoice(BackupImportMode.MERGE, selection)))
            assertEquals(2, service.lastImportSummary?.quickNotes)
        }
        assertEquals(existing, museDb.sessionDao().getById(existing.id))
        assertEquals(null, museDb.sessionDao().getById(selectiveRestoreId("session", chat.id)))
        assertEquals(0L, museDb.quickNoteDao().getById(selectiveRestoreId("note", "two"))?.reminderAt)
        service.prepareImport(context, Uri.fromFile(archive), null).use { prepared ->
            val diff = service.inspectSelectiveRestore(prepared).getValue(SelectiveBackupCategory.NOTES)
            assertEquals(0, diff.additions)
            assertEquals(2, diff.conflicts)
        }
    }

    @Test
    fun scopedRestoreRechecksConflictsAndDoesNotWriteWhenPreviewIsStale() = runBlocking {
        val note = io.zer0.muse.data.quicknote.QuickNoteEntity("incoming", "Incoming", "text", emptyList())
        val archive = scopedArchive(
            sessions = 0,
            notes = 1,
            data = listOf(dataLine("quickNote", io.zer0.muse.data.quicknote.QuickNoteEntity.serializer(), note)),
        )
        val service = newService(mockk(), mockk(relaxed = true))
        service.prepareImport(context, Uri.fromFile(archive), null).use { prepared ->
            val selection = SelectiveRestore(service.inspectSelectiveRestore(prepared))
            val local = note.copy(content = "edited locally")
            museDb.quickNoteDao().upsert(local)
            val error = runCatching {
                service.importPrepared(context, prepared, BackupRestoreChoice(BackupImportMode.MERGE, selection))
            }.exceptionOrNull()
            assertTrue(error is BackupRestoreChanged)
            assertEquals(local, museDb.quickNoteDao().getById(note.id))
            assertEquals(null, museDb.quickNoteDao().getById(selectiveRestoreId("note", note.id)))
        }
    }

    @Test
    fun scopedRestoreCanKeepBothSameNameNotesWithoutRepeatingTheCopy() = runBlocking {
        val note = io.zer0.muse.data.quicknote.QuickNoteEntity("archived", "Same name", "backup", emptyList())
        val local = note.copy(id = "local", content = "on device")
        museDb.quickNoteDao().upsert(local)
        val archive = scopedArchive(
            sessions = 0,
            notes = 1,
            data = listOf(dataLine("quickNote", io.zer0.muse.data.quicknote.QuickNoteEntity.serializer(), note)),
        )
        val service = newService(mockk(), mockk(relaxed = true))
        service.prepareImport(context, Uri.fromFile(archive), null).use { prepared ->
            val diff = service.inspectSelectiveRestore(prepared)
            assertEquals(1, diff.getValue(SelectiveBackupCategory.NOTES).copyable)
            assertEquals(0, diff.getValue(SelectiveBackupCategory.NOTES).additions)
            service.importPrepared(context, prepared, BackupRestoreChoice(BackupImportMode.MERGE, SelectiveRestore(diff, keepBoth = true)))
        }
        assertEquals(local, museDb.quickNoteDao().getById(local.id))
        assertEquals("backup", museDb.quickNoteDao().getById(selectiveRestoreId("note", note.id))?.content)
        service.prepareImport(context, Uri.fromFile(archive), null).use { prepared ->
            val diff = service.inspectSelectiveRestore(prepared).getValue(SelectiveBackupCategory.NOTES)
            assertEquals(0, diff.copyable)
            assertEquals(0, diff.additions)
        }
    }

    @Test
    fun scopedManifestRejectsSettingsRecordsEvenWithValidDigest() = runBlocking {
        val archive = scopedArchive(
            sessions = 0,
            notes = 1,
            data = listOf("""{"type":"settings","data":{"example":"forbidden"}}"""),
        )
        val service = newService(mockk(), mockk(relaxed = true))
        assertTrue(runCatching {
            service.prepareImport(context, Uri.fromFile(archive), null).close()
        }.isFailure)
    }

    @Test
    fun scopedProfileReplacementKeepsLocalPermissionsAndUnselectedNotes() = runBlocking {
        val local = io.zer0.muse.data.assistant.AssistantEntity(
            "local-assistant", "Assistant", providerId = "local-provider", toolIdsJson = "[\"tool\"]",
        )
        museDb.assistantDao().upsert(local)
        val incoming = local.copy(
            id = "archived-assistant", summary = "Restored description",
            providerId = "other-provider", toolIdsJson = "[\"untrusted-tool\"]",
        )
        val note = io.zer0.muse.data.quicknote.QuickNoteEntity("incoming", "Incoming", "text", emptyList())
        val archive = scopedArchive(
            sessions = 0, notes = 1, version = SCOPED_CONTENT_BACKUP_VERSION, assistants = 1,
            data = listOf(
                dataLine("assistant", io.zer0.muse.data.assistant.AssistantEntity.serializer(), incoming),
                dataLine("quickNote", io.zer0.muse.data.quicknote.QuickNoteEntity.serializer(), note),
            ),
        )
        val service = newService(mockk(), mockk(relaxed = true))
        service.prepareImport(context, Uri.fromFile(archive), null).use { prepared ->
            val selection = service.inspectSelectiveRestore(prepared).filterKeys { it == SelectiveBackupCategory.ASSISTANTS }
            assertEquals(1, selection.getValue(SelectiveBackupCategory.ASSISTANTS).replaceable)
            service.importPrepared(
                context, prepared, BackupRestoreChoice(BackupImportMode.MERGE, SelectiveRestore(selection, useBackup = true)),
            )
        }
        val restored = museDb.assistantDao().getById(local.id)
        assertEquals("Restored description", restored?.summary)
        assertEquals(local.toolIdsJson, restored?.toolIdsJson)
        assertEquals(local.providerId, restored?.providerId)
        assertEquals(null, museDb.quickNoteDao().getById(selectiveRestoreId("note", note.id)))
    }

    private fun scopedArchive(
        sessions: Int,
        notes: Int,
        data: List<String>,
        version: Int = SELECTIVE_BACKUP_VERSION,
        assistants: Int = 0,
        messages: Int = 0,
    ): File {
        val header = buildJsonObject {
            put("type", "meta")
            put("version", version)
            portableRequiredCounts(version).forEach { key ->
                put(key, when (key) {
                    "sessions" -> sessions
                    "quickNotes" -> notes
                    "assistants" -> assistants
                    "messages" -> messages
                    else -> 0
                })
            }
        }.toString()
        val lines = listOf(header) + data
        val digest = BackupRecordDigest()
        lines.forEach { digest.add(it) }
        val trailer = buildJsonObject {
            put("type", PORTABLE_TRAILER)
            put("sha256", digest.finish())
        }.toString()
        return File(tempDir, "scoped.json").apply { writeText((lines + trailer).joinToString("\n")) }
    }

    @Test
    fun localPasswordPreviewKeepsBoundarySpaces() = runBlocking {
        val password = " padded "
        val source = SessionEntity("incoming", "fixture", 1, 1)
        val raw = metaLine(1, 0) + "\n" + dataLine("session", SessionEntity.serializer(), source)
        val archive = File(tempDir, "padded.menc")
        archive.writeBytes(BackupCrypto.encrypt(raw.encodeToByteArray(), password))
        val service = newService(mockk(), mockk(relaxed = true))
        service.prepareImport(context, Uri.fromFile(archive), password).use { preview ->
            assertEquals(1, preview.preview.counts.sessions)
        }
    }

    @Test
    fun cloudStatusSeparatesAccessRequiredUnknownAndEmpty() = runBlocking {
        val config = CloudBackupConfig(type = "webdav", webdavUsername = "fixture", webdavUrl = "fixture")
        val cloud = mockk<CloudBackupService>()
        val publication = mockk<DeviceBackupPublication>()
        every { cloud.deviceBackupPublication(config) } returns publication
        coEvery { cloud.hasBackup(config) } returns false
        val service = newService(mockk(), mockk(relaxed = true), cloud)
        coEvery { publication.readHead() } returns BackupHeadRead.Absent
        assertEquals(BackupService.CloudStatus.EMPTY, service.cloudStatus(config))
        coEvery { publication.readHead() } returns BackupHeadRead.Unavailable
        assertTrue(runCatching { service.cloudStatus(config) }.isFailure)
        coEvery { publication.readHead() } returns BackupHeadRead.Stored(byteArrayOf(1), BackupObjectRevision.Stored("\"rev\""))
        assertEquals(BackupService.CloudStatus.DEVICE_ACCESS_REQUIRED, service.cloudStatus(config))
    }

    @Test
    fun legacyFactsRestoreAnAccessibleSpaceWithoutReassigningTheirId() = runBlocking {
        val settings = mockk<SettingsRepository>(relaxed = true)
        coEvery { settings.exportSettingsSnapshot() } returns emptyMap()
        everyCloudConfig(settings)
        val service = newService(settings, mockk(relaxed = true))
        val header = buildJsonObject {
            put("type", "meta")
            put("version", 4)
            portableRequiredCounts(4).forEach { put(it, 0) }
            put("facts", 1)
        }.toString()
        val fact = FactEntity(fact = "content", createdAt = "2026-01-01T00:00:00", spaceId = "older")
        invokeNdJsonRecovery(service, sequenceOf(header, dataLine("fact", FactEntity.serializer(), fact)))
        assertEquals("older", factDb.memorySpaceDao().getById("older")?.id)
        assertEquals("older", factDb.factDao().getAll().single().spaceId)
    }

    @Test
    fun rollbackRemovesNewPinnedFileWhenLaterStoreFails() = runBlocking {
        val (session, _) = seedOldState()
        val pin = File(context.filesDir, "pinned_memory/pinned.md")
        pin.delete()
        val settings = mockk<SettingsRepository>(relaxed = true)
        coEvery { settings.exportSettingsSnapshot() } returns emptyMap()
        everyCloudConfig(settings)
        val service = newService(settings, mockk(relaxed = true))
        val failure = runCatching {
            invokeNdJsonRecovery(
                service,
                sequenceOf(
                    metaLine(1, 0, fileStores = 2),
                    dataLine("session", SessionEntity.serializer(), session.copy(id = "incoming")),
                    fileStoreLine("pinned_memory/pinned.md", "incoming pin"),
                    fileStoreLine(io.zer0.muse.quicktask.QuickTaskStore.BACKUP_RECORD, "invalid"),
                ),
            )
        }
        assertTrue(failure.isFailure)
        assertFalse(pin.exists())
        assertEquals(session.title, museDb.sessionDao().getById(session.id)?.title)
        assertFalse(File(context.filesDir, "restore-journal.json").exists())
    }

    @Test
    fun staleCloudTargetCannotStartDownloadOrUpload() = runBlocking {
        val settings = mockk<SettingsRepository>()
        val target = CloudBackupConfig(type = "webdav", webdavUsername = "fixture", webdavUrl = "fixture")
        every { settings.cloudBackupConfigFlow } returns flowOf(target.copy(webdavPath = "/new"))
        val cloud = mockk<CloudBackupService>()
        val service = newService(settings, mockk(relaxed = true), cloud)
        assertEquals(BackupService.CloudBackupOutcome.WRITE_FAILED, service.exportToCloud(expected = target))
        assertTrue(runCatching { service.prepareCloudImport("same.json", target) }.isFailure)
        coVerify(exactly = 0) { cloud.downloadBackupTo(any(), any(), any()) }
        val name = "muse-backup-same.json"
        assertFalse(service.deleteCloudArchive(target, name))
        coVerify(exactly = 0) { cloud.deleteBackup(any(), any()) }
        every { settings.cloudBackupConfigFlow } returns flowOf(target.copy(lastSyncAt = 1))
        coEvery { cloud.deleteBackup(target, name) } returns true
        assertTrue(service.deleteCloudArchive(target, name))
        coVerify(exactly = 1) { cloud.deleteBackup(target, name) }
    }

    @Test
    fun `fts failure rolls back muse memory and fact databases from ndjson recovery point`() = runBlocking {
        val now = 1_700_000_000_000L
        val oldSession = SessionEntity(
            id = "old-session",
            title = "old",
            createdAt = now,
            updatedAt = now,
        )
        val oldMessage = MessageEntity(
            id = "old-message",
            sessionId = oldSession.id,
            role = "USER",
            content = "old content",
            createdAt = now,
        )
        museDb.sessionDao().insert(oldSession)
        museDb.messageDao().upsert(oldMessage)
        memoryDb.sessionSummaryDao().upsert(
            SessionSummaryEntity(
                sessionId = oldSession.id,
                createdAt = "2026-10-02T00:00:00Z",
                updatedAt = "2026-10-02T00:00:00Z",
                summary = "old summary",
            ),
        )
        factDb.factDao().insert(
            FactEntity(
                fact = "old fact",
                createdAt = "2026-10-02T00:00:00Z",
            ),
        )

        val settings = mockk<SettingsRepository>(relaxed = true)
        coEvery { settings.exportSettingsSnapshot() } returns emptyMap()
        coEvery { settings.restoreSettingsSnapshot(any()) } just Runs
        everyCloudConfig(settings)

        val ftsCalls = AtomicInteger(0)
        val sessionRepository = mockk<SessionRepository>(relaxed = true)
        coEvery { sessionRepository.rebuildFtsIndex() } answers {
            if (ftsCalls.incrementAndGet() == 1) {
                error("synthetic target FTS failure")
            }
        }

        val service = BackupService(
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

        val targetSession = oldSession.copy(id = "target-session", title = "target")
        val targetMessage = oldMessage.copy(
            id = "target-message",
            sessionId = targetSession.id,
            content = "target content",
        )

        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                invokeNdJsonRecovery(
                    service,
                    sequenceOf(
                        metaLine(sessions = 1, messages = 1),
                        dataLine("session", SessionEntity.serializer(), targetSession),
                        dataLine("message", MessageEntity.serializer(), targetMessage),
                    ),
                )
            }
        }

        assertNotNull(museDb.sessionDao().getById(oldSession.id))
        assertEquals("old content", museDb.messageDao().getByMessageId(oldMessage.id)?.content)
        assertFalse(museDb.sessionDao().getById(targetSession.id) != null)
        assertEquals("old summary", memoryDb.sessionSummaryDao().get(oldSession.id)?.summary)
        assertEquals(listOf("old fact"), factDb.factDao().getAll().map { it.fact })
        assertEquals(2, ftsCalls.get())
        assertFalse(File(context.filesDir, "restore-journal.json").exists())
        assertTrue(!File(context.filesDir, "restore-staging").exists())
    }

    @Test
    fun `late FTS failure rolls back to an empty recovery point`() = runBlocking {
        val settings = mockk<SettingsRepository>(relaxed = true)
        everyCloudConfig(settings)
        val repository = mockk<SessionRepository>(relaxed = true)
        val rebuilds = AtomicInteger(0)
        coEvery { repository.rebuildFtsIndex() } answers {
            if (rebuilds.incrementAndGet() == 1) error("synthetic target FTS failure")
        }
        val service = newService(settings, repository)
        val session = SessionEntity("target-empty-recovery", "Synthetic target", 1L, 1L)
        val message = MessageEntity("target-empty-message", session.id, "USER", "Synthetic message", createdAt = 1L)

        val error = assertThrows(IllegalStateException::class.java) {
            runBlocking {
                invokeNdJsonRecovery(
                    service,
                    sequenceOf(
                        metaLine(sessions = 1, messages = 1),
                        dataLine("session", SessionEntity.serializer(), session),
                        dataLine("message", MessageEntity.serializer(), message),
                    ),
                )
            }
        }
        assertEquals("synthetic target FTS failure", error.message)
        assertEquals(2, rebuilds.get())
        assertEquals(0, museDb.sessionDao().count())
        assertEquals(emptyList<String>(), museDb.messageDao().getAllMessageIds())
        assertTrue(memoryDb.sessionSummaryDao().getAll().isEmpty())
        assertTrue(factDb.factDao().getAll().isEmpty())
        assertFalse(File(context.filesDir, "restore-journal.json").exists())
        assertFalse(File(context.filesDir, "restore-staging").exists())
    }

    @Test
    fun `failed restore puts back local provider settings and node credentials`() = runBlocking {
        seedOldState()
        var rawProviders: String? = "original providers"
        val oldNode = RemoteComputeNodeEntity(nodeId = "original", encryptedCredential = "enc_v1:fixture")
        museDb.remoteComputeNodeDao().upsert(oldNode)
        val settings = mockk<SettingsRepository>(relaxed = true)
        everyCloudConfig(settings)
        coEvery { settings.exportSettingsSnapshot(any()) } returns emptyMap()
        coEvery { settings.rawProvidersForLocalRecovery() } answers { rawProviders }
        coEvery { settings.restoreLocalProviders(any()) } answers { rawProviders = firstArg() }
        coEvery { settings.restoreSettingsSnapshot(any(), any()) } answers {
            rawProviders = firstArg<Map<String, String>>()[BackupService.KEY_PROVIDERS_SETTING]
        }
        val fts = mockk<SessionRepository>(relaxed = true)
        val ftsCalls = AtomicInteger()
        coEvery { fts.rebuildFtsIndex() } answers {
            if (ftsCalls.incrementAndGet() == 1) {
                assertEquals("incoming providers", rawProviders)
                error("synthetic target FTS failure")
            }
        }
        val service = newService(settings, fts)
        val cipher = SecureKeyStore.delegate
        SecureKeyStore.delegate = object : SecureKeyCipher {
            override suspend fun encrypt(plain: String) = if (plain.isEmpty()) plain else "test:$plain"
            override suspend fun decrypt(stored: String) = stored.removePrefix("test:")
        }
        try {
            val settingsLine = dataLine(
                "settings",
                MapSerializer(String.serializer(), String.serializer()),
                mapOf(BackupService.KEY_PROVIDERS_SETTING to "incoming providers"),
            )
            assertThrows(IllegalStateException::class.java) {
                runBlocking { invokeNdJsonRecovery(service, sequenceOf(metaLine(0, 0, settings = 1), settingsLine)) }
            }
            assertEquals("original providers", rawProviders)
            assertEquals(oldNode.encryptedCredential, museDb.remoteComputeNodeDao().getById(oldNode.nodeId)?.encryptedCredential)
            assertEquals(2, ftsCalls.get())
        } finally {
            SecureKeyStore.delegate = cipher
        }
    }

    private suspend fun seedOldState(): Pair<SessionEntity, MessageEntity> {
        val now = 1_700_000_000_000L
        val oldSession = SessionEntity(
            id = "old-session",
            title = "old",
            createdAt = now,
            updatedAt = now,
        )
        val oldMessage = MessageEntity(
            id = "old-message",
            sessionId = oldSession.id,
            role = "USER",
            content = "old content",
            createdAt = now,
        )
        museDb.sessionDao().insert(oldSession)
        museDb.messageDao().upsert(oldMessage)
        memoryDb.sessionSummaryDao().upsert(
            SessionSummaryEntity(
                sessionId = oldSession.id,
                createdAt = "2026-10-02T00:00:00Z",
                updatedAt = "2026-10-02T00:00:00Z",
                summary = "old summary",
            ),
        )
        factDb.factDao().insert(
            FactEntity(
                fact = "old fact",
                createdAt = "2026-10-02T00:00:00Z",
            ),
        )
        return oldSession to oldMessage
    }

    private fun newService(
        settings: SettingsRepository,
        sessionRepository: SessionRepository,
        cloudBackupService: CloudBackupService = mockk(relaxed = true),
        reconcileRestoredAssistants: suspend () -> Unit = {},
    ): BackupService = BackupService(
        db = museDb,
        memoryDb = memoryDb,
        factDb = factDb,
        cloudBackupService = cloudBackupService,
        settings = settings,
        autoBackupLogDao = mockk<AutoBackupLogDao>(relaxed = true),
        sessionRepository = sessionRepository,
        restoreJournal = RestoreJournal(context),
        restoreStagingStore = RestoreStagingStore(context),
        context = context,
        factStore = mockk<FactStore>(relaxed = true),
        factDbProvider = mockk<FactDbProvider>(relaxed = true),
        messageImageStore = imageStore,
        reconcileRestoredAssistants = reconcileRestoredAssistants,
    )

    @Test
    fun `legacy provider settings seed an assistant once when none exist`() = runBlocking {
        val settings = mockk<SettingsRepository>(relaxed = true)
        val assistants = AssistantRepository(museDb.assistantDao(), context, database = museDb)
        val service = newService(settings, mockk(relaxed = true), reconcileRestoredAssistants = {
            assistants.reconcileAfterRestore("default")
        })
        val uri = legacyProviderSettingsUri()
        service.prepareImport(context, uri, password = null).use { prepared ->
            assertTrue(prepared.preview.settingsOnly)
            assertEquals(0, assistants.count())
            assertEquals(0 to 0, service.importPrepared(context, prepared, BackupImportMode.OVERWRITE))
        }
        val seeded = checkNotNull(assistants.getById("default"))
        assertTrue(seeded.enabled)

        service.import(context, uri, mode = BackupImportMode.OVERWRITE)
        assertEquals(listOf(seeded), assistants.getAll())
        coVerify(exactly = 2) { settings.restoreSettingsSnapshot(match { it["selected_model_id"] == "fixture-beta" }, any()) }
    }

    @Test
    fun `legacy provider settings keep existing chats and disabled assistants`() = runBlocking {
        val (existingSession, existingMessage) = seedOldState()
        val settings = mockk<SettingsRepository>(relaxed = true)
        val assistants = AssistantRepository(museDb.assistantDao(), context, database = museDb)
        val disabled = AssistantEntity("owner", "User assistant", enabled = false, systemPrompt = "User prompt")
        museDb.assistantDao().upsert(disabled)
        val service = newService(settings, mockk(relaxed = true), reconcileRestoredAssistants = {
            assistants.reconcileAfterRestore(disabled.id)
        })

        repeat(2) { service.import(context, legacyProviderSettingsUri(), mode = BackupImportMode.OVERWRITE) }

        assertEquals(listOf(disabled), assistants.getAll())
        assertEquals(existingSession, museDb.sessionDao().getById(existingSession.id))
        assertEquals(existingMessage.content, museDb.messageDao().getByMessageId(existingMessage.id)?.content)
    }

    @Test
    fun legacyProviderSettingsDoNotSweepMessageImages() = runBlocking {
        val (session, original) = seedOldState()
        val referenced = File(tempDir, "legacy-url.bin").apply { writeText("local picture") }
        val unreferenced = File(tempDir, "legacy-orphan.bin").apply { writeText("other picture") }
        val message = original.copy(
            favorite = true,
            favoriteTag = "retained",
            imageUrlsJson = AppJson.encodeToString(listOf("file://${referenced.absolutePath}")),
        )
        museDb.messageDao().upsert(message)
        val service = newService(mockk(relaxed = true), mockk(relaxed = true))

        assertEquals(0 to 0, service.import(context, legacyProviderSettingsUri(), mode = BackupImportMode.OVERWRITE))

        assertEquals(session, museDb.sessionDao().getById(session.id))
        assertEquals(message, museDb.messageDao().getByMessageId(message.id))
        assertEquals("local picture", referenced.readText())
        assertEquals("other picture", unreferenced.readText())
    }

    @Test
    fun overwriteKeepsBothImageColumnsIncludingSupersededFavorites() = runBlocking {
        val session = SessionEntity("restored", "Restored", 1L, 2L)
        val referencedByUrl = File(tempDir, "url-only.bin").apply { writeText("url picture") }
        val referencedByBase64 = File(tempDir, "base64-only.bin").apply { writeText("base64 picture") }
        val orphan = File(tempDir, "orphan.bin").apply { writeText("unused") }
        val oldReply = MessageEntity(
            "retired-reply", session.id, "ASSISTANT", "Retained favorite", createdAt = 2L,
            favorite = true,
            favoriteTag = "saved",
            superseded = true,
            imageUrlsJson = AppJson.encodeToString(listOf("file://${referencedByUrl.absolutePath}")),
        )
        val current = MessageEntity(
            "current-reply", session.id, "ASSISTANT", "Current reply", createdAt = 3L,
            imageBase64Json = AppJson.encodeToString(listOf("file://${referencedByBase64.absolutePath}")),
        )
        val service = newService(mockk(relaxed = true), mockk(relaxed = true))

        assertEquals(1 to 2, invokeNdJsonRecovery(service, sequenceOf(
            metaLine(sessions = 1, messages = 2),
            dataLine("session", SessionEntity.serializer(), session),
            dataLine("message", MessageEntity.serializer(), oldReply),
            dataLine("message", MessageEntity.serializer(), current),
        )))

        assertEquals(oldReply, museDb.messageDao().getByMessageId(oldReply.id))
        assertEquals(current, museDb.messageDao().getByMessageId(current.id))
        assertEquals("url picture", referencedByUrl.readText())
        assertEquals("base64 picture", referencedByBase64.readText())
        assertFalse(orphan.exists())
    }

    @Test
    fun scopedHistoryKeepsMessageFavoritesAndAcceptsOlderRecords() = runBlocking {
        val session = SessionEntity("selected", "Selected", 1L, 2L)
        val tagged = MessageEntity(
            "tagged", session.id, "ASSISTANT", "Keep this text", createdAt = 2L,
            favorite = true,
            favoriteTag = "saved",
            superseded = true,
        )
        val ungrouped = buildJsonObject {
            put("type", "message")
            put("data", buildJsonObject {
                put("id", "older")
                put("sessionId", session.id)
                put("role", "USER")
                put("content", "Older ungrouped favorite")
                put("createdAt", 3L)
                put("favorite", true)
            })
        }.toString()
        val file = scopedArchive(
            sessions = 1, notes = 0, messages = 2,
            data = listOf(
                dataLine("session", SessionEntity.serializer(), session),
                dataLine("message", MessageEntity.serializer(), tagged.portableHistory()),
                ungrouped,
            ),
        )
        val service = newService(mockk(relaxed = true), mockk(relaxed = true))
        service.prepareImport(context, Uri.fromFile(file), null).use { prepared ->
            val selection = SelectiveRestore(
                service.inspectSelectiveRestore(prepared).filterKeys { it == SelectiveBackupCategory.CHATS },
            )
            assertEquals(1 to 2, service.importPrepared(context, prepared, BackupRestoreChoice(BackupImportMode.MERGE, selection)))
        }

        val favorite = checkNotNull(museDb.messageDao().getByMessageId(selectiveRestoreId("message", tagged.id)))
        assertTrue(favorite.favorite)
        assertEquals(tagged.favoriteTag, favorite.favoriteTag)
        assertEquals(tagged.content, favorite.content)
        assertEquals(tagged.createdAt, favorite.createdAt)
        assertTrue(favorite.superseded)
        val older = checkNotNull(museDb.messageDao().getByMessageId(selectiveRestoreId("message", "older")))
        assertTrue(older.favorite)
        assertEquals(null, older.favoriteTag)
        assertFalse(older.superseded)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun selectivePureLocalImageFavoriteAndScopedReferencesRoundTrip() = runBlocking {
        val chat = SessionEntity("scope-pictures", "Selected pictures", 1L, 2L)
        val other = SessionEntity("scope-other", "Other selected chat", 1L, 2L)
        val parent = MessageEntity("scope-parent", chat.id, "USER", "Parent", createdAt = 2L)
        val otherParent = MessageEntity("scope-other-parent", other.id, "USER", "Other parent", createdAt = 2L)
        val png = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGNgaPgPAAIDAYAkYfWXAAAAAElFTkSuQmCC"
        val owned = File(context.filesDir, "muse_images/scope-photo_0.bin").apply {
            parentFile?.mkdirs()
            writeBytes(java.util.Base64.getDecoder().decode(png))
        }
        try {
            val photo = MessageEntity(
                "scope-photo", chat.id, "ASSISTANT", "", createdAt = 3L, favorite = true, favoriteTag = "image",
                imageUrlsJson = AppJson.encodeToString(listOf("file://${owned.absolutePath}", "https://example.invalid/no.png")),
                parentMessageId = parent.id, replyToMessageId = otherParent.id,
                parentGroupId = parent.id, variantGroupId = "scope-variant",
            )
            val remoteOnly = photo.copy(id = "scope-remote", imageUrlsJson = """["https://example.invalid/remote.png"]""")
            museDb.sessionDao().insert(chat)
            museDb.sessionDao().insert(other)
            listOf(parent, otherParent, photo, remoteOnly).forEach { museDb.messageDao().upsert(it) }
            val service = newService(mockk(relaxed = true), mockk(relaxed = true))
            val archive = File(tempDir, "scope-pure-images.json").apply { createNewFile() }
            service.exportSelectedBackup(context, Uri.fromFile(archive), setOf(SelectiveBackupCategory.CHATS), false, "")
            service.prepareImport(context, Uri.fromFile(archive), null).use { prepared ->
                val selection = SelectiveRestore(
                    service.inspectSelectiveRestore(prepared).filterKeys { it == SelectiveBackupCategory.CHATS },
                    keepBoth = true,
                )
                assertEquals(2 to 3, service.importPrepared(context, prepared, BackupRestoreChoice(BackupImportMode.MERGE, selection)))
            }
            val restored = checkNotNull(museDb.messageDao().getByMessageId(selectiveRestoreId("message", photo.id)))
            assertTrue(restored.favorite)
            assertEquals(photo.favoriteTag, restored.favoriteTag)
            assertEquals("[]", restored.imageUrlsJson)
            assertTrue(AppJson.decodeFromString<List<String>>(restored.imageBase64Json).single().isNotBlank())
            assertEquals(selectiveRestoreId("message", parent.id), restored.parentMessageId)
            assertEquals(selectiveRestoreId("message", parent.id), restored.parentGroupId)
            assertEquals(selectiveRestoreId("message", "scope-variant"), restored.variantGroupId)
            assertEquals(null, restored.replyToMessageId)
            assertEquals(null, museDb.messageDao().getByMessageId(selectiveRestoreId("message", remoteOnly.id)))
            assertEquals(photo, museDb.messageDao().getByMessageId(photo.id))
        } finally {
            owned.delete()
        }
    }

    @Test
    fun contextOnlyQuestionsSurviveFullBackupAndSharedImageCleanup() = runBlocking {
        val session = SessionEntity("context-agent", "Agent", 1L, 2L, isAgentSession = true)
        val shared = File(tempDir, "context-shared.bin").apply { writeText("shared picture") }
        val link = AppJson.encodeToString(listOf("file://${shared.absolutePath}"))
        val parent = MessageEntity(
            "context-parent", session.id, "USER", "Original question", createdAt = 4L,
            superseded = true,
            contextOnly = true,
            imageUrlsJson = link,
        )
        val child = MessageEntity(
            "context-answer", session.id, "ASSISTANT", "Saved answer", createdAt = 5L,
            superseded = true,
            favorite = true,
            favoriteTag = "saved",
            parentMessageId = parent.id,
            parentGroupId = parent.id,
            replyToMessageId = parent.id,
            imageBase64Json = link,
        )
        val old = buildJsonObject {
            put("type", "message")
            put("data", buildJsonObject {
                put("id", "ordinary-old")
                put("sessionId", session.id)
                put("role", "USER")
                put("content", "Earlier format")
                put("createdAt", 6L)
            })
        }.toString()
        val service = newService(mockk(relaxed = true), mockk(relaxed = true))
        assertEquals(1 to 3, invokeNdJsonRecovery(service, sequenceOf(
            metaLine(sessions = 1, messages = 3),
            dataLine("session", SessionEntity.serializer(), session),
            dataLine("message", MessageEntity.serializer(), parent),
            dataLine("message", MessageEntity.serializer(), child),
            old,
        )))
        assertEquals(parent, museDb.messageDao().getById(session.id, parent.id))
        assertEquals(child, museDb.messageDao().getById(session.id, child.id))
        assertFalse(checkNotNull(museDb.messageDao().getByMessageId("ordinary-old")).contextOnly)
        assertEquals(listOf("ordinary-old"), museDb.messageDao().getRecentBySession(session.id, 10).map { it.id })
        assertEquals("shared picture", shared.readText())

        val unstarred = child.copy(favorite = false, imageBase64Json = "[]")
        museDb.messageDao().upsert(unstarred)
        val exported = File(tempDir, "context-round-trip.ndjson").apply { createNewFile() }
        service.exportStreaming(context, Uri.fromFile(exported))
        service.import(context, Uri.fromFile(exported), mode = BackupImportMode.OVERWRITE)

        assertEquals(parent, museDb.messageDao().getById(session.id, parent.id))
        assertEquals(unstarred, museDb.messageDao().getById(session.id, child.id))
        assertEquals("shared picture", shared.readText())
        assertEquals(listOf(child.id), museDb.messageDao().observeRetainedFavorites().first().map { it.id })
        museDb.messageDao().setFavorite(child.id, true)
        assertTrue(museDb.messageDao().observeRetainedFavorites().first().isEmpty())
        assertEquals(listOf(child.id), museDb.messageDao().observeAllFavorites().first().map { it.entity.id })
    }

    @Test
    fun invalidContextOnlyArchivesFailBeforeReplacingOriginals() = runBlocking {
        val (existingSession, existingMessage) = seedOldState()
        val service = newService(mockk(relaxed = true), mockk(relaxed = true))
        val assistant = SessionEntity("context-invalid", "Source", 1L, 2L, isAgentSession = true)
        val parent = MessageEntity(
            "context-question", assistant.id, "USER", "Retained question", createdAt = 3L,
            superseded = true, contextOnly = true,
        )
        val standalone = assistant.copy(isAgentSession = false)
        for ((session, message) in listOf(
            assistant to parent.copy(favorite = true),
            assistant to parent.copy(superseded = false),
            standalone to parent,
        )) {
            assertTrue(runCatching {
                invokeNdJsonRecovery(service, sequenceOf(
                    metaLine(sessions = 1, messages = 1),
                    dataLine("session", SessionEntity.serializer(), session),
                    dataLine("message", MessageEntity.serializer(), message),
                ))
            }.exceptionOrNull() is IllegalArgumentException)
        }
        val archive = File(tempDir, "invalid-context.json").apply {
            writeText(backupJson.encodeToString(
                BackupService.Backup.serializer(),
                BackupService.Backup(exportedAt = 1L, sessions = listOf(assistant), messages = listOf(parent.copy(favorite = true))),
            ))
        }
        assertTrue(runCatching {
            service.import(context, Uri.fromFile(archive), mode = BackupImportMode.OVERWRITE)
        }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(existingSession, museDb.sessionDao().getById(existingSession.id))
        assertEquals(existingMessage, museDb.messageDao().getByMessageId(existingMessage.id))
    }

    @Test
    fun scopedRestoreNeverPromotesAContextOnlyRowIntoOrdinaryHistory() = runBlocking {
        val session = SessionEntity("scoped-context", "Selected", 1L, 2L)
        val unexpected = MessageEntity(
            "hidden-context", session.id, "USER", "Scope cannot carry this question", createdAt = 3L,
            superseded = true, contextOnly = true,
        )
        val answer = MessageEntity(
            "scoped-answer", session.id, "ASSISTANT", "Favorite in scope", createdAt = 4L,
            favorite = true, favoriteTag = "saved", parentMessageId = unexpected.id,
        )
        val archive = scopedArchive(sessions = 1, notes = 0, messages = 2, data = listOf(
            dataLine("session", SessionEntity.serializer(), session),
            dataLine("message", MessageEntity.serializer(), unexpected),
            dataLine("message", MessageEntity.serializer(), answer),
        ))
        val service = newService(mockk(relaxed = true), mockk(relaxed = true))
        service.prepareImport(context, Uri.fromFile(archive), null).use { prepared ->
            val chats = service.inspectSelectiveRestore(prepared).filterKeys { it == SelectiveBackupCategory.CHATS }
            assertEquals(1 to 1, service.importPrepared(
                context, prepared, BackupRestoreChoice(BackupImportMode.MERGE, SelectiveRestore(chats)),
            ))
        }
        assertEquals(null, museDb.messageDao().getByMessageId(selectiveRestoreId("message", unexpected.id)))
        val imported = checkNotNull(museDb.messageDao().getByMessageId(selectiveRestoreId("message", answer.id)))
        assertTrue(imported.favorite)
        assertEquals(null, imported.parentMessageId)
    }

    private fun legacyProviderSettingsUri(): Uri {
        val file = File(tempDir, "legacy-provider-settings.json")
        file.writeText(
            buildJsonObject {
                put("version", 3)
                put("exportedAt", 1L)
                put("sessions", buildJsonArray {})
                put("messages", buildJsonArray {})
                put(
                    "settingsSnapshot",
                    buildJsonObject {
                        put("providers_json", """[{"id":"fixture","displayName":"Fixture","type":"OPENAI"}]""")
                        put("active_provider_id", "fixture")
                        put("selected_model_id", "fixture-beta")
                    },
                )
            }.toString(),
        )
        return Uri.fromFile(file)
    }

    @Test
    fun `oversized knowledge record is rejected before overwrite`() = runBlocking {
        val (oldSession, oldMessage) = seedOldState()
        val incoming = oldSession.copy(id = "incoming-session")
        val settings = mockk<SettingsRepository>(relaxed = true)
        val service = newService(settings, mockk(relaxed = true))
        val meta = buildJsonObject {
            put("type", "meta")
            put("version", 6)
            portableRequiredCounts(6).forEach { put(it, 0) }
            put("sessions", 1)
            put("knowledgeV2Portable", 1)
        }
        val file = File(tempDir, "oversized-knowledge.ndjson")
        file.bufferedWriter().use { writer ->
            writer.appendLine(meta.toString())
            writer.appendLine(dataLine("session", SessionEntity.serializer(), incoming))
            writer.append(
                """
                {"type":"knowledgeV2Portable","data":{
                    "manifest":{"snapshotId":"oversized","datasetEpoch":1,"createdAt":0,"appSchemaVersion":154,
                        "docCount":1,"revisionCount":1,"folderCount":0,"bindingCount":0},
                    "docs":[{"docId":"doc","ownerType":"Global","ownerId":"","folderId":"",
                        "currentRevisionId":"revision","sourceRefJson":"{}","createdAt":0,"updatedAt":0}],
                    "folders":[],"bindings":[],"revisions":[{"revisionId":"revision","docId":"doc",
                        "revisionNo":1,"contentHash":"","preview":"","origin":"backup","createdAt":0,"fullContent":"
                """.trimIndent().replace("\n", ""),
            )
            val chunk = "x".repeat(DEFAULT_BUFFER_SIZE)
            repeat(MAX_PORTABLE_LINE_CHARS / chunk.length) { writer.append(chunk) }
            writer.appendLine("\"}]}}")
        }

        val uri = Uri.fromFile(file)
        val previewError = assertThrows(IllegalStateException::class.java) {
            runBlocking { service.prepareImport(context, uri, password = null).close() }
        }
        val overwriteError = assertThrows(IllegalStateException::class.java) {
            runBlocking { service.import(context, uri, mode = BackupImportMode.OVERWRITE) }
        }

        assertEquals("备份单条记录超过大小限制", previewError.message)
        assertEquals(previewError.message, overwriteError.message)
        assertEquals(oldMessage.content, museDb.messageDao().getByMessageId(oldMessage.id)?.content)
        assertEquals(null, museDb.sessionDao().getById(incoming.id))
        assertEquals("old summary", memoryDb.sessionSummaryDao().get(oldSession.id)?.summary)
        assertEquals(listOf("old fact"), factDb.factDao().getAll().map { it.fact })
        coVerify(exactly = 0) { settings.exportSettingsSnapshot() }
        assertFalse(File(context.filesDir, "restore-journal.json").exists())
    }

    @Test
    fun `local preview does not write and confirmation uses the same backup if the source changes`() = runBlocking {
        val (oldSession, _) = seedOldState()
        val source = oldSession.copy(id = "preview-source", title = "Previewed session")
        val selectedFile = File(tempDir, "selected.ndjson").apply {
            writeText(metaLine(1, 0) + "\n" + dataLine("session", SessionEntity.serializer(), source))
        }
        val service = newService(mockk(), mockk(relaxed = true))

        service.prepareImport(context, Uri.fromFile(selectedFile), password = null).use { prepared ->
            assertEquals(1, prepared.preview.counts.sessions)
            assertFalse(prepared.preview.isLegacy)
            assertEquals(1, museDb.sessionDao().count())
            assertEquals(oldSession, museDb.sessionDao().getById(oldSession.id))

            selectedFile.writeText("The document has changed since it was previewed.")
            assertEquals(1 to 0, service.importPrepared(context, prepared, BackupImportMode.MERGE))
            assertEquals(2, museDb.sessionDao().count())
            assertEquals(oldSession, museDb.sessionDao().getById(oldSession.id))
        }
    }

    @Test
    fun `legacy zip preview reads the backup entry and rejects merge before any writes`() = runBlocking {
        val (oldSession, _) = seedOldState()
        val payload = BackupService.Backup(
            version = 1,
            exportedAt = oldSession.createdAt,
            sessions = listOf(oldSession.copy(id = "legacy-source")),
            messages = emptyList(),
        )
        val zip = File(tempDir, "legacy.zip")
        ZipOutputStream(zip.outputStream()).use { output ->
            output.putNextEntry(ZipEntry("manifest.json"))
            output.write("{}".encodeToByteArray())
            output.closeEntry()
            output.putNextEntry(ZipEntry("backup.json"))
            output.write(backupJson.encodeToString(BackupService.Backup.serializer(), payload).encodeToByteArray())
            output.closeEntry()
        }
        val service = newService(mockk(), mockk(relaxed = true))

        service.prepareImport(context, Uri.fromFile(zip), password = null).use { prepared ->
            assertTrue(prepared.preview.isLegacy)
            assertEquals(payload.exportedAt, prepared.preview.exportedAt)
            assertEquals(1, prepared.preview.counts.sessions)
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { service.importPrepared(context, prepared, BackupImportMode.MERGE) }
            }
            assertEquals(1, museDb.sessionDao().count())
        }
    }

    @Test
    fun `cloud preview refuses plaintext when cloud encryption is enabled and authenticates encrypted headers`() = runBlocking {
        val config = CloudBackupConfig(backupPassword = "test-password", backupPasswordSet = true)
        val settings = mockk<SettingsRepository>()
        every { settings.cloudBackupConfigFlow } returns flowOf(config)
        val cloud = mockk<CloudBackupService>()
        val plain = buildList {
            add(metaLine(2, 3))
            for (index in 1..2) {
                add(dataLine("session", SessionEntity.serializer(), SessionEntity("session-$index", "Fixture", 1, 1)))
            }
            for (index in 1..3) {
                val message = MessageEntity("message-$index", "session-1", "USER", "Fixture", createdAt = 1)
                add(dataLine("message", MessageEntity.serializer(), message))
            }
        }.joinToString("\n").encodeToByteArray()
        var remoteBytes = plain
        coEvery { cloud.downloadBackupTo(config, "archive.json", any()) } answers {
            thirdArg<File>().writeBytes(remoteBytes)
            true
        }
        val service = newService(settings, mockk(relaxed = true), cloud)
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { service.prepareCloudImport("archive.json") }
        }

        remoteBytes = BackupCrypto.encrypt(plain, config.backupPassword)
        service.prepareCloudImport("archive.json").use { prepared ->
            assertFalse(prepared.preview.isLegacy)
            assertEquals(2, prepared.preview.counts.sessions)
            assertEquals(3, prepared.preview.counts.messages)
            assertEquals(0, museDb.sessionDao().count())
        }
    }

    @Test
    fun `settings failure rolls back all databases from ndjson recovery point`() = runBlocking {
        val (oldSession, oldMessage) = seedOldState()
        val settingsWrites = AtomicInteger(0)
        val settings = mockk<SettingsRepository>(relaxed = true)
        coEvery { settings.exportSettingsSnapshot() } returns mapOf("theme_id" to "old")
        everyCloudConfig(settings)
        coEvery { settings.restoreSettingsSnapshot(any()) } answers {
            if (settingsWrites.incrementAndGet() == 1) {
                error("synthetic target settings failure")
            }
        }
        val sessionRepository = mockk<SessionRepository>(relaxed = true)
        coEvery { sessionRepository.rebuildFtsIndex() } just Runs
        val service = newService(settings, sessionRepository)
        val targetSession = oldSession.copy(id = "settings-target-session", title = "target")
        val targetMessage = oldMessage.copy(
            id = "settings-target-message",
            sessionId = targetSession.id,
            content = "target content",
        )

        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                invokeNdJsonRecovery(
                    service,
                    sequenceOf(
                        metaLine(sessions = 1, messages = 1, settings = 1),
                        dataLine("session", SessionEntity.serializer(), targetSession),
                        dataLine("message", MessageEntity.serializer(), targetMessage),
                        dataLine(
                            "settings",
                            MapSerializer(String.serializer(), String.serializer()),
                            mapOf("theme_id" to "new"),
                        ),
                    ),
                )
            }
        }

        assertEquals("old content", museDb.messageDao().getByMessageId(oldMessage.id)?.content)
        assertEquals("old summary", memoryDb.sessionSummaryDao().get(oldSession.id)?.summary)
        assertEquals(listOf("old fact"), factDb.factDao().getAll().map { it.fact })
        assertEquals(2, settingsWrites.get())
        assertFalse(File(context.filesDir, "restore-journal.json").exists())
    }

    @Test
    fun `file store failure rolls back old file and databases from ndjson recovery point`() = runBlocking {
        val (oldSession, oldMessage) = seedOldState()
        val file = File(context.filesDir, "channel_configs.json")
        file.writeText("old-file")
        val writes = AtomicInteger(0)
        mockkObject(AtomicFileStore)
        every { AtomicFileStore.writeText(any(), any()) } answers {
            val target = firstArg<File>()
            val content = secondArg<String>()
            if (target.name == "channel_configs.json" && writes.incrementAndGet() == 1) {
                error("synthetic target file-store failure")
            }
            target.parentFile?.mkdirs()
            target.writeText(content)
        }

        try {
            val settings = mockk<SettingsRepository>(relaxed = true)
            coEvery { settings.exportSettingsSnapshot() } returns emptyMap()
            everyCloudConfig(settings)
            val sessionRepository = mockk<SessionRepository>(relaxed = true)
            coEvery { sessionRepository.rebuildFtsIndex() } just Runs
            val service = newService(settings, sessionRepository)
            val targetSession = oldSession.copy(id = "file-target-session", title = "target")
            val targetMessage = oldMessage.copy(
                id = "file-target-message",
                sessionId = targetSession.id,
                content = "target content",
            )

            assertThrows(IllegalStateException::class.java) {
                runBlocking {
                    invokeNdJsonRecovery(
                        service,
                        sequenceOf(
                            metaLine(sessions = 1, messages = 1, fileStores = 1),
                            dataLine("session", SessionEntity.serializer(), targetSession),
                            dataLine("message", MessageEntity.serializer(), targetMessage),
                            fileStoreLine("channel_configs.json", "new-file"),
                        ),
                    )
                }
            }
        } finally {
            unmockkObject(AtomicFileStore)
        }

        assertEquals("old content", museDb.messageDao().getByMessageId(oldMessage.id)?.content)
        assertEquals("old summary", memoryDb.sessionSummaryDao().get(oldSession.id)?.summary)
        assertEquals(listOf("old fact"), factDb.factDao().getAll().map { it.fact })
        assertEquals("old-file", file.readText())
        assertEquals(2, writes.get())
        assertFalse(File(context.filesDir, "restore-journal.json").exists())
    }

    private fun everyCloudConfig(settings: SettingsRepository) {
        every { settings.cloudBackupConfigFlow } returns flowOf(CloudBackupConfig())
    }

    private fun metaLine(sessions: Int, messages: Int, settings: Int = 0, fileStores: Int = 0): String = buildJsonObject {
        put("type", "meta")
        put("version", 4)
        portableRequiredCounts(4).forEach { put(it, 0) }
        put("sessions", sessions)
        put("messages", messages)
        put("settings", settings)
        put("fileStores", fileStores)
    }.toString()

    private val backupJson = Json { encodeDefaults = true }

    private fun <T> dataLine(type: String, serializer: kotlinx.serialization.KSerializer<T>, value: T): String = buildJsonObject {
        put("type", type)
        put("data", backupJson.encodeToJsonElement(serializer, value))
    }.toString()

    private fun fileStoreLine(name: String, content: String): String = buildJsonObject {
        put("type", "fileStore")
        put("name", name)
        put("content", content)
    }.toString()

    private suspend fun invokeNdJsonRecovery(service: BackupService, lines: Sequence<String>): Pair<Int, Int> =
        withBackupImportWriteGate { service.importPortableRecords(lines, BackupImportMode.OVERWRITE) }

    @Test
    fun `overwrite restore reads role history after creating its assistant`() = runBlocking {
        val (oldSession, _) = seedOldState()
        val assistant = AssistantEntity(id = "imported-role", name = "New name")
        val profile = assistant.copy(name = "Old name").roleProfile()
        val revision = AssistantRoleRevision(31, assistant.id, 300, AppJson.encodeToString(profile))
        val settings = mockk<SettingsRepository>(relaxed = true)
        coEvery { settings.exportSettingsSnapshot() } returns emptyMap()
        everyCloudConfig(settings)
        val service = newService(settings, mockk(relaxed = true))
        val meta = buildJsonObject {
            put("type", "meta")
            put("version", 4)
            portableRequiredCounts(4).forEach { put(it, 0) }
            put("sessions", 1)
            put("messages", 0)
            put("assistants", 1)
            put("assistantRoleRevisions", 1)
        }.toString()
        invokeNdJsonRecovery(
            service,
            sequenceOf(
                meta,
                dataLine("session", SessionEntity.serializer(), oldSession),
                dataLine("assistant", AssistantEntity.serializer(), assistant),
                dataLine("assistantRoleRevision", AssistantRoleRevision.serializer(), revision),
            ),
        )
        assertEquals(listOf(revision), museDb.assistantRoleRevisionDao().getAll())
        assertEquals("New name", museDb.assistantDao().getById(assistant.id)?.name)
    }

    @Test
    fun `overwrite restore replaces study topics with those from the incoming library`() = runBlocking {
        val (oldSession, _) = seedOldState()
        val local = KnowledgeStudyTopicEntity("local", "default", "Local topic", """["before"]""", null, 0, 100)
        val incoming = KnowledgeStudyTopicEntity("incoming", "default", "Imported topic", """["imported"]""", null, 3, 200)
        museDb.knowledgeStudyTopicDao().insert(local)
        val settings = mockk<SettingsRepository>(relaxed = true)
        coEvery { settings.exportSettingsSnapshot() } returns emptyMap()
        everyCloudConfig(settings)
        val service = newService(settings, mockk(relaxed = true))
        val meta = buildJsonObject {
            put("type", "meta")
            put("version", 4)
            portableRequiredCounts(4).forEach { put(it, 0) }
            put("sessions", 1)
            put("messages", 0)
            put("knowledgeDocs", 1)
            put("knowledgeStudyTopics", 1)
        }.toString()
        invokeNdJsonRecovery(
            service,
            sequenceOf(
                meta,
                dataLine("session", SessionEntity.serializer(), oldSession),
                dataLine("knowledgeDoc", KnowledgeDocEntity.serializer(), KnowledgeDocEntity("imported", "Imported source")),
                dataLine("knowledgeStudyTopic", KnowledgeStudyTopicEntity.serializer(), incoming),
            ),
        )
        assertEquals(listOf(incoming), museDb.knowledgeStudyTopicDao().getAll())
        assertEquals("Imported source", museDb.knowledgeDocDao().getById("imported")?.title)
    }
}
