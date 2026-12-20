package io.zer0.muse.backup

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.zer0.common.AppJson
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.SecureKeyCipher
import io.zer0.muse.data.SecureKeyStore
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.assistant.openingOwner
import io.zer0.muse.data.channelChoice
import io.zer0.memory.fact.FactDb
import io.zer0.memory.summary.MemoryDb
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.SettingsSnapshotPolicy
import io.zer0.muse.data.session.MessageFtsDdl
import io.zer0.muse.data.session.MessageFtsRuntime
import io.zer0.muse.data.session.MessageImageStore
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class ChannelHubRecoveryTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var archives: File
    private lateinit var db: MuseDb
    private lateinit var memoryDb: MemoryDb
    private lateinit var factDb: FactDb
    private lateinit var images: MessageImageStore
    private lateinit var settings: SettingsRepository
    private lateinit var journal: RestoreJournal
    private val cloud = mockk<CloudBackupService>()
    private lateinit var service: BackupService
    private var originalFtsMode = false

    @Before
    fun setUp() {
        val base = ApplicationProvider.getApplicationContext<Application>()
        val files = temp.newFolder("fixture-files")
        val cache = temp.newFolder("fixture-cache")
        val privateFiles = temp.newFolder("fixture-no-backup")
        val databases = temp.newFolder("fixture-databases")
        archives = temp.newFolder("fixture-archives")
        context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = files
            override fun getCacheDir(): File = cache
            override fun getNoBackupFilesDir(): File = privateFiles
            override fun getDatabasePath(name: String): File = File(databases, name)
            override fun databaseList(): Array<String> = databases.list()?.toList().orEmpty().toTypedArray()
        }
        originalFtsMode = MessageFtsRuntime.useFts5
        MessageFtsRuntime.useFts5 = false
        previous = SecureKeyStore.delegate
        SecureKeyStore.delegate = object : SecureKeyCipher {
            override suspend fun encrypt(plain: String) = "fixture:$plain"
            override suspend fun decrypt(stored: String) = stored.removePrefix("fixture:")
        }
        openStores()
    }

    private lateinit var previous: SecureKeyCipher
    private var failure: Throwable? = null
    private var reachedIndexWithClearedChoice = false

    private fun openStores() {
        fun <T : RoomDatabase> builder(type: Class<T>, name: String) =
            Room.databaseBuilder(context, type, name)
        db = builder(MuseDb::class.java, "draft.db")
            .addCallback(object : RoomDatabase.Callback() {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(MessageFtsDdl.createSql(useFts5 = false))
                }
            })
            .build()
        memoryDb = builder(MemoryDb::class.java, "memory.db").build()
        factDb = builder(FactDb::class.java, "fact.db").build()
        images = MessageImageStore(File(context.filesDir, "muse_images"))
        settings = SettingsRepository(context, mockk(relaxed = true))
        val sessions = SessionRepository(db.sessionDao(), db.messageDao(), db, context, images)
        val index = mockk<SessionRepository>()
        every { index.trashRetentionCutoff() } returns 0L
        coEvery { index.purgeOldDeletedSessions(any()) } returns Unit
        coEvery { index.verifySearchIndexBeforeRestore() } coAnswers { sessions.verifySearchIndexBeforeRestore() }
        coEvery { index.rebuildFtsIndex() } coAnswers {
            failure?.let {
                failure = null
                reachedIndexWithClearedChoice = settings.channelHubPreferences.first().lastChoice == null &&
                    settings.channelChoicesForLocalRecovery().isEmpty()
                throw it
            }
            sessions.rebuildFtsIndex()
        }
        journal = RestoreJournal(context)
        service = BackupService(
            db = db,
            memoryDb = memoryDb,
            factDb = factDb,
            cloudBackupService = cloud,
            settings = settings,
            autoBackupLogDao = mockk(relaxed = true),
            sessionRepository = index,
            restoreJournal = journal,
            restoreStagingStore = RestoreStagingStore(context),
            context = context,
            factStore = mockk(relaxed = true),
            factDbProvider = mockk(relaxed = true),
            messageImageStore = images,
        )
    }

    @After
    fun tearDown() {
        SecureKeyStore.delegate = previous
        MessageFtsRuntime.useFts5 = originalFtsMode
        closeStores()
    }

    private fun closeStores() {
        if (::settings.isInitialized) settings.shutdown()
        if (::factDb.isInitialized) factDb.close()
        if (::memoryDb.isInitialized) memoryDb.close()
        if (::db.isInitialized) db.close()
    }

    private val owners = listOf(
        AssistantEntity("one", "One", createdAt = 21),
        AssistantEntity("two", "Two", createdAt = 22),
    )

    private suspend fun prepare() {
        db.sessionDao().insert(SessionEntity("local", "Local", 1, 2))
        db.assistantDao().insertAll(owners)
        val assistants = AssistantRepository(db.assistantDao(), context, settings)
        owners.forEach { owner ->
            settings.saveCurrentSpaceId("space-${owner.id}")
            settings.rememberChannelAssistant(
                settings.channelHubPreferences.first().scope, owner.openingOwner, assistants, ProcessWriteGate.generation,
            ) { error("save") }.join()
        }
        checkChoices(true)
        settings.saveThemeMode("dark")
    }

    private val editsKey = SettingsSnapshotPolicy.STRING_SET_PREFIX + SettingsSnapshotPolicy.EXPLICIT_ASSISTANT_TOOLS

    private suspend fun chooseDefault() {
        val repo = AssistantRepository(db.assistantDao(), context, settings, database = db)
        repo.selectDefault("two")
        assertTrue(repo.updateToolIdsIfCurrent("two", "[]", listOf("calculator")))
        assertLocalDefault()
    }

    private suspend fun assertLocalDefault() {
        assertEquals("two", settings.getDefaultAssistantId())
        assertEquals("""["calculator"]""", db.assistantDao().getById("two")?.toolIdsJson)
        assertTrue(editsKey in settings.exportSettingsSnapshot())
    }

    private suspend fun checkChoices(retained: Boolean) {
        owners.forEach { owner ->
            settings.saveCurrentSpaceId("space-${owner.id}")
            val choice = settings.channelHubPreferences.first().lastChoice
            assertEquals(if (retained) owner.openingOwner.channelChoice else null, choice)
        }
    }

    private suspend fun portable(): Uri {
        val file = File(archives, "portable.ndjson").apply { createNewFile() }
        val uri = Uri.fromFile(file)
        service.exportStreaming(context, uri)
        checkPrivate(file.readText())
        return uri
    }

    private fun checkPrivate(text: String) {
        assertFalse(text.contains("channel_hub_assistant"))
        owners.forEach { assertFalse(text.contains(it.openingOwner.channelChoice)) }
    }

    private fun legacy(snapshot: Map<String, String>, includeSession: Boolean = true, restored: List<AssistantEntity> = emptyList()): Uri {
        val backup = BackupService.Backup(
            version = 3,
            exportedAt = 1L,
            sessions = if (includeSession) listOf(SessionEntity("new", "New", 1, 2)) else emptyList(),
            messages = emptyList(),
            settingsSnapshot = snapshot,
            assistants = restored,
        )
        return Uri.fromFile(File(archives, "legacy.json").apply {
            writeText(AppJson.encodeToString(BackupService.Backup.serializer(), backup))
        })
    }

    @Test fun indexFailureRollsBackAllSpacesAndSurvivesReopen() = runBlocking {
        prepare()
        val target = portable()
        chooseDefault()
        failure = IOException("fixture index")
        val error = runCatching { service.import(context, target) }.exceptionOrNull()
        assertEquals("fixture index", error?.message)
        assertTrue(reachedIndexWithClearedChoice)
        assertNull(journal.incompleteEntry())
        closeStores()
        openStores()
        checkChoices(true)
        assertLocalDefault()
    }

    private class SimulatedStop : Error()

    @Test fun interruptedLegacyImportReplaysLocalRecoveryAfterReopen() = runBlocking {
        prepare()
        val target = legacy(settings.exportSettingsSnapshot())
        chooseDefault()
        failure = SimulatedStop()
        val error = runCatching { service.import(context, target) }.exceptionOrNull()
        assertTrue(error is SimulatedStop)
        assertTrue(reachedIndexWithClearedChoice)
        assertTrue(journal.hasIncompleteRestore())
        closeStores()
        openStores()
        assertTrue(service.recoverIncompleteRestore())
        assertFalse(service.recoverIncompleteRestore())
        checkChoices(true)
        assertLocalDefault()
    }

    @Test fun portableOverwriteClearsBothChoicesAndDoesNotExportLocalState() = runBlocking {
        prepare()
        val json = File(archives, "portable.json").apply { createNewFile() }
        service.export(context, Uri.fromFile(json))
        checkPrivate(json.readText())
        checkPrivate(settings.exportSettingsSnapshot(includeSecrets = true).toString())
        service.import(context, portable())
        checkChoices(false)
    }

    @Test fun oldReplacementWithoutSettingsClearsBothChoices() = runBlocking {
        prepare()
        chooseDefault()
        service.import(context, legacy(emptyMap()))
        assertEquals("default", settings.getDefaultAssistantId())
        assertFalse(editsKey in settings.exportSettingsSnapshot())
        checkChoices(false)
    }

    @Test fun oldReplacementCannotReuseSameIdAndCreationOrForeignEditMarker() = runBlocking {
        prepare()
        chooseDefault()
        val row = owners.last().copy(memoryEnabled = false, toolIdsJson = """["search_memory"]""")
        val snapshot = mapOf("language" to "en", "default_assistant_id" to row.id, editsKey to "[]")
        service.import(context, legacy(snapshot, restored = listOf(AssistantEntity("default", "Main"), row)))
        assertEquals("default", settings.getDefaultAssistantId())
        assertFalse(editsKey in settings.exportSettingsSnapshot())
        assertEquals(row, db.assistantDao().getById(row.id))
        assertEquals("en", settings.exportSettingsSnapshot()["language"])
    }

    @Test fun mergeKeepsTargetChoiceEvenWhenSnapshotSelectsAnotherAssistant() = runBlocking {
        prepare()
        val uri = portable()
        chooseDefault()
        service.import(context, uri, mode = BackupImportMode.MERGE)
        assertLocalDefault()
    }

    @Test fun fullRestoreTravelsWithAnExplicitSelectionAndItsMarker() = runBlocking {
        prepare()
        chooseDefault()
        val uri = portable()
        settings.saveDefaultAssistantId("one")
        db.assistantDao().upsert(owners.last())
        service.import(context, uri)
        assertLocalDefault()
    }

    @Test fun providerOnlyAndSelectedPreferencesKeepLocalChoices() = runBlocking {
        prepare()
        chooseDefault()
        val partial = mapOf(
            "providers_json" to "[]",
            SettingsSnapshotPolicy.PORTABLE_CONTENT to "1",
            "default_assistant_id" to "one",
            editsKey to "[]",
        )
        service.import(context, legacy(partial, includeSession = false))
        assertLocalDefault()
        checkChoices(true)
        val file = File(archives, "scoped.ndjson").apply { createNewFile() }
        val uri = Uri.fromFile(file)
        val category = SelectiveBackupCategory.PREFERENCES
        service.exportSelectedBackup(context, uri, setOf(category), includeSecrets = false, password = "")
        checkPrivate(file.readText())
        settings.saveThemeMode("light")
        val prepared = service.prepareImport(context, uri, null)
        val difference = service.inspectSelectiveRestore(prepared).getValue(category)
        val selected = SelectiveRestore(mapOf(category to difference), useBackup = true)
        service.importPrepared(context, prepared, BackupRestoreChoice(BackupImportMode.MERGE, selected))
        assertEquals("dark", settings.exportSettingsSnapshot()["theme_mode"])
        assertLocalDefault()
        checkChoices(true)
    }
}
