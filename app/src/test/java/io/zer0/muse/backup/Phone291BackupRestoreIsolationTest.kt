package io.zer0.muse.backup

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.zer0.common.AppJson
import io.zer0.muse.data.session.MessageOutboxEntity
import io.zer0.muse.ui.chat.ChatInputDraft
import io.zer0.muse.ui.chat.ChatOutboxPayload
import kotlinx.serialization.json.JsonPrimitive
import io.zer0.common.ProcessWriteGate
import io.zer0.memory.fact.FactDb
import io.zer0.memory.summary.MemoryDb
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.groupchat.GroupChatEntity
import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import io.zer0.muse.data.session.CARD_FAVORITE_SESSION_MARKER
import io.zer0.muse.data.session.LEGACY_MINI_FAVORITE_PREFIX
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MessageFtsDdl
import io.zer0.muse.data.session.MessageFtsRuntime
import io.zer0.muse.data.session.MessageImageStore
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Ignore
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.IOException
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class Phone291BackupRestoreIsolationTest {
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
        openStores(onDisk = false)
    }

    private fun openStores(onDisk: Boolean) {
        fun <T : RoomDatabase> builder(type: Class<T>, name: String) =
            if (onDisk) Room.databaseBuilder(context, type, name) else Room.inMemoryDatabaseBuilder(context, type)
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
        settings = mockk(relaxed = true)
        every { settings.cloudBackupConfigFlow } returns flowOf(CloudBackupConfig())
        coEvery { settings.exportSettingsSnapshot(any()) } returns emptyMap()
        coEvery { settings.rawProvidersForLocalRecovery() } returns null
        journal = RestoreJournal(context)
        service = BackupService(
            db = db,
            memoryDb = memoryDb,
            factDb = factDb,
            cloudBackupService = cloud,
            settings = settings,
            autoBackupLogDao = mockk(relaxed = true),
            sessionRepository = SessionRepository(db.sessionDao(), db.messageDao(), db, context, images),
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
        MessageFtsRuntime.useFts5 = originalFtsMode
        if (::factDb.isInitialized) factDb.close()
        if (::memoryDb.isInitialized) memoryDb.close()
        if (::db.isInitialized) db.close()
    }

    @Test
    fun overwritePublishesSameNamedUrlOnlyAndSharedImagesAndKeepsContext() = runBlocking {
        val first = writeImage("keep-url.bin", byteArrayOf(1, 2, 3))
        val shared = writeImage("shared.bin", byteArrayOf(4, 5, 6))
        val orphan = writeImage("old-orphan.bin", byteArrayOf(7, 8, 9))
        val previous = SessionEntity("local-chat", "Original", 1L, 2L)
        db.sessionDao().insert(previous)
        db.messageDao().upsert(MessageEntity("old-row", previous.id, "USER", "Original", createdAt = 3L))
        assertArrayEquals(byteArrayOf(1, 2, 3), inlineBytes(fileUri(first)))
        assertArrayEquals(byteArrayOf(4, 5, 6), inlineBytes(fileUri(shared)))
        val retained = retainedPair(archiveImage(first.name), archiveImage(shared.name))
        val archive = archive(
            "replace.ndjson",
            sessions = listOf(retained.session),
            messages = listOf(retained.question, retained.answer),
            payloads = listOf(relative(first) to PNG, relative(shared) to SHARED_BYTES),
        )
        assertEquals(1 to 2, service.import(context, archive))

        assertArrayEquals(PNG, first.readBytes())
        assertArrayEquals(PNG, inlineBytes(fileUri(first)))
        assertArrayEquals(SHARED_BYTES, shared.readBytes())
        assertFalse(orphan.exists())
        assertNull(db.sessionDao().getById(previous.id))
        val question = readMessage(retained.question.id)
        val answer = readMessage(retained.answer.id)
        assertEquals(listOf(fileUri(first), fileUri(shared)), AppJson.decodeFromString<List<String>>(question.imageUrlsJson))
        assertEquals(listOf(fileUri(shared)), AppJson.decodeFromString<List<String>>(answer.imageBase64Json))
        assertArrayEquals(SHARED_BYTES, inlineBytes(fileUri(shared)))
        assertRetainedPair(question, answer)
        assertNull(journal.incompleteEntry())
    }

    @Test
    fun legacyProviderOnlyRestoreKeepsReferencedAndUnreferencedExistingImages() = runBlocking {
        val shared = writeImage("settings-shared.bin", SHARED_BYTES)
        val orphan = writeImage("settings-orphan.bin", PNG)
        val retained = retainedPair(fileUri(shared), fileUri(shared))
        insert(retained)
        assertArrayEquals(SHARED_BYTES, inlineBytes(fileUri(shared)))
        db.openHelper.writableDatabase.execSQL("DROP TABLE messages_fts")
        factDb.openHelper.writableDatabase.execSQL("DROP TABLE facts_fts")
        val legacySettings = mapOf(
            "providers_json" to """[{"id":"fixture","displayName":"Fixture","type":"OPENAI"}]""",
            "selected_model_id" to "fixture-model",
        )
        val backup = BackupService.Backup(
            version = 3, exportedAt = 1L, sessions = emptyList(), messages = emptyList(), settingsSnapshot = legacySettings,
        )
        val file = File(archives, "settings.json").apply {
            writeText(AppJson.encodeToString(BackupService.Backup.serializer(), backup))
        }

        assertEquals(0 to 0, service.import(context, Uri.fromFile(file)))

        coVerify(exactly = 1) {
            settings.restoreSettingsSnapshot(match { it["selected_model_id"] == "fixture-model" }, any())
        }
        assertEquals(retained.session, db.sessionDao().getById(retained.session.id))
        assertEquals(retained.question, readMessage(retained.question.id))
        assertEquals(retained.answer, readMessage(retained.answer.id))
        assertArrayEquals(SHARED_BYTES, inlineBytes(fileUri(shared)))
        assertArrayEquals(SHARED_BYTES, shared.readBytes())
        assertArrayEquals(PNG, orphan.readBytes())
        assertNull(journal.incompleteEntry())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun selectiveChatsRoundTripOwnedPureImageAndFavoriteGroupWithExactBytes() = runBlocking {
        val session = SessionEntity("selective", "Selected", 1L, 2L)
        val owned = writeImage("picture_0.bin", PNG)
        val otherOwner = writeImage("different_0.bin", PNG)
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(PNG, 0, PNG.size, options)
        assertEquals("image/png", options.outMimeType)
        assertTrue(options.outWidth > 0 && options.outHeight > 0)
        val photo = MessageEntity(
            "picture", session.id, "ASSISTANT", "", createdAt = 11L, favorite = true, favoriteTag = "photo fixture",
            imageUrlsJson = paths(fileUri(owned), fileUri(otherOwner), "https://example.invalid/no-network"),
        )
        db.sessionDao().insert(session)
        db.messageDao().upsert(photo)
        val localArchive = File(archives, "selected.ndjson").apply { createNewFile() }
        val uri = Uri.fromFile(localArchive)
        val result = service.exportSelectedBackup(context, uri, setOf(SelectiveBackupCategory.CHATS), false, "")
        assertEquals(1, result.messages)
        service.prepareImport(context, uri, null).use { prepared ->
            val chats = service.inspectSelectiveRestore(prepared).filterKeys { it == SelectiveBackupCategory.CHATS }
            val choice = BackupRestoreChoice(BackupImportMode.MERGE, SelectiveRestore(chats, keepBoth = true))
            assertEquals(1 to 1, service.importPrepared(context, prepared, choice))
        }

        val imported = readMessage(selectiveRestoreId("message", photo.id))
        assertNotEquals(photo.sessionId, imported.sessionId)
        assertEquals(photo.favoriteTag, imported.favoriteTag)
        assertTrue(imported.favorite)
        assertFalse(imported.contextOnly)
        assertEquals("[]", imported.imageUrlsJson)
        val inline = AppJson.decodeFromString<List<String>>(imported.imageBase64Json).single()
        assertArrayEquals(PNG, Base64.getDecoder().decode(inline))
        assertEquals(photo, readMessage(photo.id))
        assertArrayEquals(PNG, otherOwner.readBytes())
    }

    @Test
    fun mergeKeepsSeparateSnapshotContainersAndRemappedRetainedImagePair() = runBlocking {
        val local = writeImage("merge-shared.bin", byteArrayOf(13, 14))
        val originalContainer = cardSession("local-container")
        val original = cardMessage("local-card", originalContainer.id, "Existing snapshot", fileUri(local))
        db.sessionDao().insert(originalContainer)
        db.messageDao().upsert(original)
        val cardA = cardMessage(original.id, originalContainer.id, "Imported regular card", archiveImage(local.name))
        val legacy = cardSession(LEGACY_MINI_FAVORITE_PREFIX + "legacy", legacy = true)
        val cardB = cardMessage("legacy-card", legacy.id, "Imported legacy snapshot", archiveImage(local.name))
        val pair = retainedPair(archiveImage(local.name), archiveImage(local.name))
        val archive = archive(
            "merge.ndjson",
            listOf(originalContainer, legacy, pair.session),
            listOf(cardA, cardB, pair.question, pair.answer),
            listOf(relative(local) to SHARED_BYTES),
        )

        assertEquals(3 to 4, service.import(context, archive, mode = BackupImportMode.MERGE))

        val favorites = db.messageDao().observeAllFavorites().first().map { it.entity }.associateBy { it.content }
        val imports = listOf(cardA, cardB).map { checkNotNull(favorites[it.content]) }
        assertEquals(3, (imports.map { it.sessionId } + originalContainer.id).distinct().size)
        val clearable = db.sessionDao().conversationIdsForDeletion()
        for (card in imports) {
            assertFalse(card.contextOnly)
            assertEquals("group", card.favoriteTag)
            assertEquals(CARD_FAVORITE_SESSION_MARKER, db.messageDao().findFavoriteMessageSource(card.id)?.folderId)
            assertTrue(card.sessionId !in clearable)
        }
        assertTrue(imports[1].sessionId.startsWith(LEGACY_MINI_FAVORITE_PREFIX))
        val answer = checkNotNull(favorites[pair.answer.content])
        val question = readMessage(checkNotNull(answer.parentMessageId))
        assertNotEquals(pair.question.id, question.id)
        assertRetainedPair(question, answer)
        val importedPath = AppJson.decodeFromString<List<String>>(answer.imageBase64Json).single()
        assertNotEquals(fileUri(local), importedPath)
        assertEquals(importedPath, AppJson.decodeFromString<List<String>>(question.imageUrlsJson).distinct().single())
        assertArrayEquals(SHARED_BYTES, inlineBytes(importedPath))
        assertEquals(original, readMessage(original.id))
        assertArrayEquals(byteArrayOf(13, 14), local.readBytes())
    }

    @Test
    fun badDigestAndLateFilePublishConflictLeaveOriginalRowsAndImagesReadable() = runBlocking {
        val shared = writeImage("a-shared.bin", PNG)
        val blocked = File(context.filesDir, "muse_images/z-conflict.bin").apply { check(mkdir()) }
        val marker = File(blocked, "marker.bin").apply { writeBytes(byteArrayOf(21)) }
        val retained = retainedPair(fileUri(shared), fileUri(shared))
        insert(retained)
        val group = GroupChatEntity("rollback-group", "Rollback group", memberIdsJson = "[]")
        val oldGroupImage = writeImage("group-rollback-original.bin", SHARED_BYTES)
        val groupMessage = groupImageMessage("group-rollback-row", group.id, paths(fileUri(oldGroupImage)))
        db.groupChatDao().upsert(group)
        db.groupChatMessageDao().upsert(groupMessage)
        assertArrayEquals(PNG, inlineBytes(fileUri(shared)))
        assertArrayEquals(SHARED_BYTES, inlineBytes(fileUri(oldGroupImage)))
        val replacingSession = SessionEntity("new-chat", "Must roll back", 21L, 22L)
        val replacing = MessageEntity(
            "new-message", replacingSession.id, "USER", "Replacement", createdAt = 23L,
            imageUrlsJson = paths(archiveImage(shared.name)),
        )
        val damaged = archive(
            "damaged.ndjson",
            listOf(replacingSession),
            listOf(replacing),
            listOf(relative(shared) to SHARED_BYTES),
            wrongDigest = true,
        )
        assertTrue(runCatching { service.import(context, damaged) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(retained.answer, readMessage(retained.answer.id))
        assertArrayEquals(PNG, shared.readBytes())

        val conflicting = archive(
            "conflict.ndjson",
            listOf(replacingSession),
            listOf(replacing),
            listOf(
                relative(shared) to SHARED_BYTES,
                relative(oldGroupImage) to PNG,
                "muse_images/z-conflict.bin" to PNG,
            ),
        )
        val failure = runCatching { service.import(context, conflicting) }.exceptionOrNull()
        check(failure is IOException) { "Expected the staged publish to fail on the occupied target: $failure" }
        assertTrue(failure.message.orEmpty().contains("z-conflict.bin"))
        assertEquals(retained.session, db.sessionDao().getById(retained.session.id))
        assertEquals(retained.question, readMessage(retained.question.id))
        assertEquals(retained.answer, readMessage(retained.answer.id))
        assertNull(db.sessionDao().getById(replacingSession.id))
        assertArrayEquals(PNG, inlineBytes(fileUri(shared)))
        assertArrayEquals(byteArrayOf(21), marker.readBytes())
        assertEquals(groupMessage, db.groupChatMessageDao().getById(groupMessage.id))
        assertArrayEquals(SHARED_BYTES, oldGroupImage.readBytes())
        assertArrayEquals(SHARED_BYTES, inlineBytes(fileUri(oldGroupImage)))
        assertNull(journal.incompleteEntry())
        assertFalse(ProcessWriteGate.requiresRecovery)
    }

    @Test
    fun missingFactIndexLeavesWarmImageAndOriginalRowsUntouched() = runBlocking {
        val live = writeImage("fact-index.bin", PNG)
        val original = retainedPair(fileUri(live), fileUri(live))
        insert(original)
        assertArrayEquals(PNG, inlineBytes(fileUri(live)))
        factDb.openHelper.writableDatabase.execSQL("DROP TABLE facts_fts")
        val incoming = SessionEntity("new-room", "Incoming", 21L, 22L)
        val archive = archive(
            "fact-index.ndjson",
            listOf(incoming),
            listOf(MessageEntity("new-text", incoming.id, "USER", "Incoming", createdAt = 23L)),
            listOf(relative(live) to SHARED_BYTES),
        )
        val failure = runCatching { service.import(context, archive) }.exceptionOrNull()
        check(generateSequence(failure) { it.cause }.any { it.message.orEmpty().contains("facts_fts") })
        assertEquals(original.answer, readMessage(original.answer.id))
        assertNull(db.sessionDao().getById(incoming.id))
        assertNull(journal.incompleteEntry())
        assertArrayEquals(PNG, live.readBytes())
        assertArrayEquals(PNG, inlineBytes(fileUri(live)))
        assertFalse(ProcessWriteGate.requiresRecovery)
    }

    @Test
    fun missingSearchIndexRefusesOverwriteBeforeJournalOrFilePublish() = runBlocking {
        val live = writeImage("no-index.bin", PNG)
        val original = retainedPair(fileUri(live), fileUri(live))
        insert(original)
        db.openHelper.writableDatabase.execSQL("DROP TABLE messages_fts")
        val incoming = SessionEntity("new-room", "Incoming", 21L, 22L)
        val archive = archive(
            "no-index.ndjson",
            listOf(incoming),
            listOf(MessageEntity("new-text", incoming.id, "USER", "Incoming", createdAt = 23L)),
            listOf(relative(live) to SHARED_BYTES),
        )
        val error = runCatching { service.import(context, archive) }.exceptionOrNull()
        check(error is IllegalStateException && error.message.orEmpty().contains("搜索索引缺失")) { "$error" }

        assertEquals(original.session, db.sessionDao().getById(original.session.id))
        assertEquals(original.question, readMessage(original.question.id))
        assertEquals(original.answer, readMessage(original.answer.id))
        assertNull(db.sessionDao().getById(incoming.id))
        assertNull(journal.incompleteEntry())
        assertFalse(File(context.filesDir, "restore-staging").exists())
        assertArrayEquals(PNG, live.readBytes())
        assertFalse(ProcessWriteGate.requiresRecovery)
    }

    @Test
    fun portableOverwriteKeepsGroupOnlyAndSharedImagesWithEscapedPreviousDevicePaths() = runBlocking {
        val groupOnly = writeImage("group-only.bin", byteArrayOf(1, 2))
        val shared = writeImage("group-and-chat.bin", byteArrayOf(3, 4))
        val orphan = writeImage("group-orphan.bin", byteArrayOf(5, 6))
        val session = SessionEntity("old-owner", "Before overwrite", 1L, 2L)
        db.sessionDao().insert(session)
        db.messageDao().upsert(
            MessageEntity(
                "old-image-row", session.id, "USER", "Before overwrite", createdAt = 3L,
                imageUrlsJson = paths(fileUri(groupOnly)),
            ),
        )
        val incoming = SessionEntity("new-owner", "After overwrite", 4L, 5L)
        val sharedChatMessage = MessageEntity(
            "shared-chat-row", incoming.id, "USER", "Ordinary reference", createdAt = 6L,
            imageUrlsJson = paths(archiveImage(shared.name)),
        )
        val group = GroupChatEntity("backup-group", "Restored group", memberIdsJson = "[]")
        val groupMessage = groupImageMessage(
            "backup-group-row",
            group.id,
            escapeImageSlashes(paths(archiveImage(groupOnly.name), archiveImage(shared.name), archiveImage(shared.name))),
        )
        assertArrayEquals(byteArrayOf(1, 2), inlineBytes(fileUri(groupOnly)))

        val archive = archive(
            "shared.ndjson",
            listOf(incoming),
            listOf(sharedChatMessage),
            listOf(relative(groupOnly) to PNG, relative(shared) to SHARED_BYTES),
            groupChats = listOf(group),
            groupMessages = listOf(groupMessage),
        )
        assertEquals(1 to 1, service.import(context, archive))

        assertNull(db.sessionDao().getById(session.id))
        assertFalse(orphan.exists())
        val restored = checkNotNull(db.groupChatMessageDao().getById(groupMessage.id))
        val groupPaths = AppJson.decodeFromString<List<String>>(restored.imageBase64Json)
        assertEquals(listOf(fileUri(groupOnly), fileUri(shared), fileUri(shared)), groupPaths)
        assertEquals(listOf(fileUri(shared)), AppJson.decodeFromString<List<String>>(readMessage(sharedChatMessage.id).imageUrlsJson))
        assertArrayEquals(PNG, groupOnly.readBytes())
        assertArrayEquals(PNG, inlineBytes(groupPaths.first()))
        assertArrayEquals(SHARED_BYTES, inlineBytes(groupPaths.last()))
        assertNull(journal.incompleteEntry())
    }

    @Test
    fun legacyJsonRetainsEscapedGroupOnlyImageAndInlineBase64() = runBlocking {
        val retained = writeImage("legacy-group.bin", SHARED_BYTES)
        val orphan = writeImage("legacy-unreferenced.bin", PNG)
        val group = GroupChatEntity("legacy-group", "Legacy group", memberIdsJson = "[]")
        val inline = Base64.getEncoder().encodeToString(PNG)
        val message = groupImageMessage("legacy-group-row", group.id, escapeImageSlashes(paths(fileUri(retained), inline)))
        importLegacyGroups(
            "legacy-groups.json",
            group,
            message,
            binaryFiles = mapOf(relative(retained) to Base64.getEncoder().encodeToString(SHARED_BYTES)),
        )

        val restored = checkNotNull(db.groupChatMessageDao().getById(message.id))
        val groupPaths = AppJson.decodeFromString<List<String>>(restored.imageBase64Json)
        assertEquals(listOf(fileUri(retained), inline), groupPaths)
        assertArrayEquals(SHARED_BYTES, inlineBytes(groupPaths.first()))
        assertArrayEquals(PNG, Base64.getDecoder().decode(groupPaths.last()))
        assertFalse(orphan.exists())
    }

    @Test
    fun malformedGroupImageReferencesFailClosedAfterLegacyRestore() = runBlocking {
        val unproven = writeImage("must-not-prune.bin", SHARED_BYTES)
        val group = GroupChatEntity("malformed-group", "Malformed group", memberIdsJson = "[]")
        val message = groupImageMessage("malformed-group-row", group.id, "[\"" + fileUri(unproven))
        importLegacyGroups("malformed-groups.json", group, message)

        assertEquals(message.imageBase64Json, db.groupChatMessageDao().getById(message.id)?.imageBase64Json)
        assertArrayEquals(SHARED_BYTES, unproven.readBytes())
        assertNull(journal.incompleteEntry())
    }

    @Test
    fun portableKeepsSharedImageWhenOnlyGroupSurvives() = runBlocking { sharedGroupRestore(portable = true) }

    @Test
    fun legacyKeepsSharedImageWhenOnlyGroupSurvives() = runBlocking { sharedGroupRestore(portable = false) }

    @Test
    fun portableBufferedFileKeepsSharedImageWhenOnlyGroupSurvives() = runBlocking {
        sharedGroupRestore(portable = true, buffered = true)
    }

    @Test
    fun mergePreservesLocalGroupAndFavoriteAndSeparatesIncomingBytes() = runBlocking {
        val image = writeImage("merge-shared.bin", SHARED_BYTES)
        val localGroup = GroupChatEntity("group", "Local", memberIdsJson = "[]")
        val row = groupImageMessage("local-row", localGroup.id, paths(fileUri(image)))
        db.groupChatDao().upsert(localGroup)
        db.groupChatMessageDao().upsert(row)
        val local = retainedPair(fileUri(image), fileUri(image))
        insert(local)
        assertArrayEquals(SHARED_BYTES, inlineBytes(fileUri(image)))
        val mini = SessionEntity("old", "Private", 1L, 2L, isMiniPhone = true)
        val archived = SessionEntity(LEGACY_MINI_FAVORITE_PREFIX + mini.id, "Archive", 1L, 2L, archived = true)
        val omitted = MessageEntity(
            "omitted", mini.id, "USER", "", createdAt = 3L,
            imageBase64Json = paths(archiveImage(image.name), archiveImage("dropped.bin")),
        )
        val favorite = MessageEntity(
            "normal", archived.id, "ASSISTANT", "Keep", createdAt = 12L, favorite = true, favoriteTag = "Work",
            imageUrlsJson = paths(archiveImage(image.name)), reasoning = "ordinary",
        )
        val uri = archive(
            "merge-shared.ndjson", listOf(archived, mini), listOf(omitted, favorite),
            listOf(relative(image) to PNG, "muse_images/dropped.bin" to PNG),
            groupChats = listOf(localGroup.copy(name = "Incoming")),
            groupMessages = listOf(row.copy(imageBase64Json = paths(archiveImage(image.name)))),
        )
        assertEquals(1 to 1, service.import(context, uri, mode = BackupImportMode.MERGE))
        assertEquals(local.question, readMessage(local.question.id))
        assertEquals(local.answer, readMessage(local.answer.id))
        assertEquals(row, db.groupChatMessageDao().getById(row.id))
        assertArrayEquals(SHARED_BYTES, image.readBytes())
        assertArrayEquals(SHARED_BYTES, inlineBytes(fileUri(image)))
        val imported = db.messageDao().observeAllFavorites().first().single { it.entity.content == "Keep" }.entity
        assertEquals(favorite.copy(id = imported.id, sessionId = imported.sessionId, imageUrlsJson = imported.imageUrlsJson), imported)
        val path = AppJson.decodeFromString<List<String>>(imported.imageUrlsJson).single()
        assertNotEquals(fileUri(image), path)
        assertArrayEquals(PNG, inlineBytes(path))
        assertEquals(2, checkNotNull(image.parentFile).walk().count { it.isFile })
        assertNull(journal.incompleteEntry())
    }

    @Test
    fun groupSharedWithOmittedMessageRollsBackOnLateConflict() = runBlocking {
        val image = writeImage("a-published.bin", SHARED_BYTES)
        val local = retainedPair(fileUri(image), fileUri(image))
        insert(local)
        assertArrayEquals(SHARED_BYTES, inlineBytes(fileUri(image)))
        val blocked = File(context.filesDir, "muse_images/z-conflict.bin").apply { check(mkdir()) }
        val marker = File(blocked, "marker").apply { writeText("untouched") }
        val mini = SessionEntity("old", "Private", 1L, 2L, isMiniPhone = true)
        val omitted = MessageEntity(
            "omitted", mini.id, "USER", "", createdAt = 3L, imageUrlsJson = paths(archiveImage(image.name)),
        )
        val group = GroupChatEntity("group", "Incoming", memberIdsJson = "[]")
        val row = groupImageMessage("incoming", group.id, paths(archiveImage(image.name)))
        val uri = archive(
            "conflict-group.ndjson", listOf(mini), listOf(omitted),
            listOf(relative(image) to PNG, relative(blocked) to PNG),
            groupChats = listOf(group), groupMessages = listOf(row),
        )
        val failure = runCatching { service.import(context, uri) }.exceptionOrNull()
        check(failure is IOException && failure.message.orEmpty().contains(blocked.name)) { "$failure" }
        assertEquals(local.session, db.sessionDao().getById(local.session.id))
        assertEquals(local.question, readMessage(local.question.id))
        assertEquals(local.answer, readMessage(local.answer.id))
        assertNull(db.groupChatMessageDao().getById(row.id))
        assertEquals("untouched", marker.readText())
        assertArrayEquals(SHARED_BYTES, image.readBytes())
        assertArrayEquals(SHARED_BYTES, inlineBytes(fileUri(image)))
        assertNull(journal.incompleteEntry())
        assertFalse(ProcessWriteGate.requiresRecovery)
    }

    @Test
    fun ordinaryPrefixDoesNotLoseContextOrGrantSnapshotPrivileges() {
        val session = SessionEntity(LEGACY_MINI_FAVORITE_PREFIX + "old", "Archive", 1L, 2L, archived = true)
        val tracker = LegacyMiniFavoriteRestore()
        tracker.register(session)
        tracker.register(SessionEntity("old", "Private", 1L, 2L, isMiniPhone = true))
        assertFalse(tracker.hasPrivateContext(buildJsonObject { put("sessionId", session.id) }))
        assertTrue(tracker.hasPrivateContext(buildJsonObject { put("sessionId", LEGACY_MINI_FAVORITE_PREFIX + "unknown") }))
        assertTrue(tracker.hasPrivateContext(buildJsonObject { put("sessionId", "old") }))
        val fake = session.copy(folderId = CARD_FAVORITE_SESSION_MARKER, ignoreMemory = true)
        assertTrue(runCatching { LegacyMiniFavoriteRestore().register(fake) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun privacyBackupRetainsPriorArchiveAndRecoversMixedHistoryOnReopen() = runBlocking {
        reopenFiles()
        val marker = "TEST-" + java.util.UUID.randomUUID()
        val text = "保留普通段落。验证码：$marker\n普通数字 203144"
        val image = writeImage("privacy.bin", SHARED_BYTES)
        val draft = io.zer0.muse.ui.chat.ChatInputDraft(
            text = text,
            imageRefs = listOf(fileUri(image)),
            revision = "fixture",
        )
        val session = SessionEntity("privacy", "fixture", 1L, 2L, inputDraft = draft.encode())
        val photo = MessageEntity(
            "photo", session.id, "USER", "", createdAt = 1L,
            imageBase64Json = paths(fileUri(image)), favorite = true, favoriteTag = "fixture",
        )
        val reply = photo.copy(
            id = "reply", role = "ASSISTANT", content = text, contentLength = text.length, createdAt = 2L,
            parentMessageId = photo.id, replyToMessageId = photo.id, translationSourceId = photo.id,
        )
        db.sessionDao().insert(session)
        db.messageDao().upsert(photo)
        db.messageDao().upsert(reply)
        val output = File(archives, "protected.bin").apply { writeText("prior") }
        val uri = Uri.fromFile(output)
        assertTrue(runCatching { service.export(context, uri) }.isFailure)
        assertEquals("prior", output.readText())
        assertTrue(runCatching { service.exportStreaming(context, uri) }.isFailure)
        assertEquals("prior", output.readText())
        val password = BackupScratch.newPassword()
        service.exportSelectedBackup(context, uri, emptySet(), includeSecrets = false, password = password)
        assertFalse(marker in output.readText())
        reopenFiles()
        assertEquals(text, readMessage(reply.id).content)
        assertEquals(draft.encode(), db.sessionDao().getById(session.id)?.inputDraft)
        assertTrue(runCatching { service.prepareImport(context, uri, BackupScratch.newPassword()).close() }.isFailure)
        service.prepareImport(context, uri, password).use {
            assertEquals(1 to 2, service.importPrepared(context, it, BackupImportMode.MERGE))
        }
        reopenFiles()
        assertEquals(text, readMessage(reply.id).content)
        assertEquals(draft.encode(), db.sessionDao().getById(session.id)?.inputDraft)
        checkImage(image, SHARED_BYTES)
        assertFalse(journal.hasIncompleteRestore())
    }

    private fun reopenFiles() {
        db.close()
        memoryDb.close()
        factDb.close()
        openStores(onDisk = true)
        db.openHelper.writableDatabase
        assertTrue(context.getDatabasePath("draft.db").isFile)
    }

    private fun draft(vararg files: File): String = io.zer0.muse.ui.chat.ChatInputDraft(
        text = "synthetic-draft-marker",
        imageRefs = files.map(::fileUri),
    ).encode()

    private fun checkImage(file: File, bytes: ByteArray) {
        assertTrue(file.isFile)
        assertArrayEquals(bytes, file.readBytes())
        assertArrayEquals(bytes, inlineBytes(fileUri(file)))
        val cold = MessageImageStore(file.parentFile ?: error("Missing image directory"))
        assertArrayEquals(bytes, Base64.getDecoder().decode(cold.toBase64List(listOf(fileUri(file))).single()))
    }

    @Test
    fun fullJsonRoundTripKeepsDraftOnlyBytes() = runBlocking { roundTripDraft(false) }

    @Test
    fun fullPortableRoundTripKeepsDraftOnlyBytes() = runBlocking { roundTripDraft(true) }

    private suspend fun roundTripDraft(portable: Boolean) {
        reopenFiles()
        val history = writeImage("draft-old_0.bin", PNG)
        val other = writeImage("other_0.bin", SHARED_BYTES)
        val row = SessionEntity("local", "Local", 1, 2, inputDraft = draft(history, other))
        db.sessionDao().insert(row)
        val file = File(archives, "whole").apply { createNewFile() }
        val uri = Uri.fromFile(file)
        if (portable) service.exportStreaming(context, uri) else service.export(context, uri)
        val saved = file.readBytes()
        db.sessionDao().updateInputDraft(row.id, "")
        history.writeBytes(SHARED_BYTES)
        other.writeBytes(PNG)
        checkImage(history, SHARED_BYTES)
        checkImage(other, PNG)
        val orphan = writeImage("unrelated.bin", PNG)
        service.import(context, uri)
        assertArrayEquals(saved, file.readBytes())
        assertEquals(row.inputDraft, db.sessionDao().getById(row.id)?.inputDraft)
        assertFalse(orphan.exists())
        checkImage(history, PNG)
        checkImage(other, SHARED_BYTES)
        reopenFiles()
        assertEquals(row.inputDraft, db.sessionDao().getById(row.id)?.inputDraft)
        checkImage(other, SHARED_BYTES)
    }

    @Test
    fun startupJsonRestoresDraftAfterReopen() = runBlocking { interruptedDraft(false) }

    @Test
    fun startupPortableRestoresDraftAfterReopen() = runBlocking { interruptedDraft(true) }

    private suspend fun interruptedDraft(portable: Boolean) {
        reopenFiles()
        val image = writeImage("recovery_0.bin", PNG)
        val row = SessionEntity("local", "Local", 1, 2, inputDraft = draft(image))
        db.sessionDao().insert(row)
        val file = File(archives, "recovery").apply { createNewFile() }
        val uri = Uri.fromFile(file)
        val format = if (portable) RestoreJournal.RecoveryFormat.NDJSON else RestoreJournal.RecoveryFormat.JSON
        val staging = RestoreStagingStore(context)
        val entry = journal.begin("fixture", "fixture", 3, format)
        if (portable) {
            service.exportStreaming(context, uri)
            staging.writeRecoveryNdJson(entry) { it.write(file.readText()) }
        } else {
            service.export(context, uri)
            staging.writeRecoveryPoint(entry, AppJson.decodeFromString(BackupService.Backup.serializer(), file.readText()))
        }
        journal.advance(entry, RestoreJournal.Phase.COMMITTING)
        db.sessionDao().updateInputDraft(row.id, "")
        image.writeBytes(SHARED_BYTES)
        val orphan = writeImage("only-target.bin", PNG)
        reopenFiles()
        assertEquals("", db.sessionDao().getById(row.id)?.inputDraft)
        checkImage(image, SHARED_BYTES)
        val revision = ProcessWriteGate.restoreChanges.value
        assertTrue(service.recoverIncompleteRestore())
        assertNotEquals(revision, ProcessWriteGate.restoreChanges.value)
        assertNull(journal.incompleteEntry())
        assertFalse(orphan.exists())
        assertEquals(row, db.sessionDao().getById(row.id))
        checkImage(image, PNG)
        assertFalse(service.recoverIncompleteRestore())
    }

    @Test
    fun draftOnlyAfterMessageAndGroupRemovalAndTrashSurvives() = runBlocking {
        reopenFiles()
        val image = writeImage("ordinary_0.bin", PNG)
        val groupImage = writeImage("group_0.bin", SHARED_BYTES)
        val row = SessionEntity("trashed", "Trash", 1, 2, deletedAt = System.currentTimeMillis(), inputDraft = draft(image, groupImage))
        db.sessionDao().insert(row)
        db.sessionDao().insert(SessionEntity("live", "Live", 1, 2))
        db.messageDao().upsert(MessageEntity("ordinary", "live", "USER", "", createdAt = 1, imageUrlsJson = paths(fileUri(image))))
        db.groupChatDao().upsert(GroupChatEntity("g", "Group", memberIdsJson = "[]"))
        db.groupChatMessageDao().upsert(groupImageMessage("group", "g", paths(fileUri(groupImage))))
        SessionRepository(db.sessionDao(), db.messageDao(), db, context, images).deleteMessage("ordinary")
        val groups = io.zer0.muse.data.groupchat.GroupChatRepository(
            db, db.groupChatDao(), db.groupChatMessageDao(), mockk(), images, context, mockk(),
        )
        assertTrue(groups.deleteMessage("group"))
        reopenFiles()
        assertNull(db.messageDao().getByMessageId("ordinary"))
        assertNull(db.groupChatMessageDao().getById("group"))
        assertEquals(row, db.sessionDao().getById(row.id))
        checkImage(image, PNG)
        checkImage(groupImage, SHARED_BYTES)
    }

    @Test
    fun malformedDraftSkipsPruneWithoutFailingRestore() = runBlocking { uncertainDraft("\u001eMuseDraft:1\n{") }

    @Test
    fun unknownDraftSkipsPruneWithoutFailingRestore() = runBlocking { uncertainDraft("\u001eMuseDraft:2\n{}") }

    private suspend fun uncertainDraft(raw: String) {
        reopenFiles()
        val file = writeImage("unknown.bin", PNG)
        val row = SessionEntity("unknown", "Unknown", 1, 2, inputDraft = raw)
        service.import(context, archive("unknown.ndjson", listOf(row), emptyList(), emptyList()))
        assertEquals(raw, db.sessionDao().getById(row.id)?.inputDraft)
        checkImage(file, PNG)
    }

    @Test
    fun settingsOnlyAndSelectedHistoryRespectDraftBoundary() = runBlocking {
        reopenFiles()
        val file = writeImage("draft-private_0.bin", PNG)
        val row = SessionEntity("local", "Local", 1, 2, inputDraft = draft(file))
        db.sessionDao().insert(row)
        val selected = File(archives, "selected").apply { createNewFile() }
        val report = service.exportSelectedBackup(context, Uri.fromFile(selected), setOf(SelectiveBackupCategory.CHATS), false, "")
        assertEquals(1, report.sessions)
        val text = selected.readText()
        assertFalse("synthetic-draft-marker" in text || file.name in text || "binaryFileChunk" in text)
        val settingsBackup = BackupService.Backup(version = 3, exportedAt = 1, sessions = emptyList(), messages = emptyList(), settingsSnapshot = mapOf("providers_json" to "[]"))
        val settingsFile = File(archives, "settings").apply { writeText(AppJson.encodeToString(settingsBackup)) }
        assertEquals(0 to 0, service.import(context, Uri.fromFile(settingsFile)))
        assertEquals(row, db.sessionDao().getById(row.id))
        checkImage(file, PNG)
    }

    @Test
    fun generationDraftRoundTripThenRevertsAfterLatePublishConflict() = runBlocking {
        reopenFiles()
        val row = SessionEntity("local", "Local", 1, 2, isAgentSession = true)
        db.sessionDao().insert(row)
        db.assistantDao().upsert(io.zer0.muse.data.assistant.AssistantEntity(row.assistantId, "Test"))
        val bytes = ByteArray(1600) { it.toByte() }
        val repository = SessionRepository(db.sessionDao(), db.messageDao(), db, context, images)
        repository.saveAgentComposerDraft(row.id, row.assistantId, ProcessWriteGate.generation,
            listOf(Base64.getEncoder().encodeToString(bytes)), { true }) { refs ->
            io.zer0.muse.ui.chat.ChatInputDraft(imageRefs = refs).encode()
        }
        val original = checkNotNull(db.sessionDao().getById(row.id))
        val image = File(io.zer0.muse.ui.chat.ChatInputDraft.decode(original.inputDraft).imageRefs.single().removePrefix("file://"))
        assertTrue(image.name.startsWith("draft-"))
        checkImage(image, bytes)
        val generated = File(archives, "generation.ndjson").apply { createNewFile() }
        service.exportStreaming(context, Uri.fromFile(generated))
        image.writeBytes(PNG)
        db.sessionDao().updateInputDraft(row.id, "")
        service.import(context, Uri.fromFile(generated))
        checkImage(image, bytes)
        val restored = checkNotNull(db.sessionDao().getById(row.id))
        assertEquals(original.inputDraft, restored.inputDraft)
        val blocked = File(context.filesDir, "muse_images/z-conflict.bin").apply { check(mkdir()) }
        val uri = archive("conflict.ndjson", listOf(row), emptyList(), listOf(relative(image) to PNG, relative(blocked) to PNG))
        val failure = runCatching { service.import(context, uri) }.exceptionOrNull()
        assertTrue(failure is IOException && failure.message.orEmpty().contains(blocked.name))
        assertNull(journal.incompleteEntry())
        checkImage(image, bytes)
        reopenFiles()
        assertEquals(restored, db.sessionDao().getById(row.id))
        checkImage(image, bytes)
    }


    @Test
    fun bothMessageKindsAndDraftShareOneImageAcrossOverwrite() = runBlocking {
        reopenFiles()
        val image = writeImage("shared-source.bin", SHARED_BYTES)
        val ref = fileUri(image)
        val pair = retainedPair(ref, ref)
        val session = pair.session.copy(inputDraft = draft(image))
        val group = GroupChatEntity("g", "Group", memberIdsJson = "[]")
        val member = groupImageMessage("shared-g", group.id, paths(ref))
        val uri = archive(
            "shared.ndjson", listOf(session), listOf(pair.question, pair.answer), listOf(relative(image) to PNG),
            groupChats = listOf(group), groupMessages = listOf(member), buffered = true,
        )
        service.import(context, uri)
        reopenFiles()
        assertEquals(session.inputDraft, db.sessionDao().getById(session.id)?.inputDraft)
        assertEquals(member, db.groupChatMessageDao().getById(member.id))
        assertRetainedPair(readMessage(pair.question.id), readMessage(pair.answer.id))
        checkImage(image, PNG)
    }

    @Test
    fun unreadableDraftProjectionKeepsFileAndCommitsMessageDeletion() = runBlocking {
        reopenFiles()
        val image = writeImage("holder_0.bin", PNG)
        db.sessionDao().insert(SessionEntity("s", "Holder", 1, 2))
        db.groupChatDao().upsert(GroupChatEntity("g", "Group", memberIdsJson = "[]"))
        db.groupChatMessageDao().upsert(groupImageMessage("holder", "g", paths(fileUri(image))))
        val sql = db.openHelper.writableDatabase
        // 整表改名对连接池中所有连接生效，旧版 SQLite 也能注入同一读取失败。
        sql.execSQL("ALTER TABLE sessions RENAME TO unavailable_sessions")
        assertTrue(
            runCatching { sql.query("SELECT input_draft FROM sessions").use { it.moveToFirst() } }
                .exceptionOrNull() is android.database.sqlite.SQLiteException,
        )
        try {
            val groups = io.zer0.muse.data.groupchat.GroupChatRepository(
                db, db.groupChatDao(), db.groupChatMessageDao(), mockk(), images, context, mockk(),
            )
            assertTrue(groups.deleteMessage("holder"))
            assertNull(db.groupChatMessageDao().getById("holder"))
            checkImage(image, PNG)
        } finally {
            sql.execSQL("ALTER TABLE unavailable_sessions RENAME TO sessions")
        }
    }

    @Test
    fun invalidReferenceTypeIsNotAnEmptyDraft() = runBlocking {
        uncertainDraft("\u001eMuseDraft:1\n{\"imageRefs\":null}")
    }


    private fun fixtureDraft(vararg values: String) = ChatInputDraft(text = "fixture", revision = "keep", imageRefs = values.toList()).encode()

    private fun fileKeys(file: File, streaming: Boolean): Set<String> {
        if (!streaming) return AppJson.decodeFromString(BackupService.Backup.serializer(), file.readText()).binaryFiles.keys
        val rows = file.readLines().map { AppJson.decodeFromString(JsonObject.serializer(), it) }
        val keys = rows.filter { it["type"] == JsonPrimitive(BackupStreamFiles.START) }
            .map { requireNotNull(it.getValue("path") as? JsonPrimitive).content }.toSet()
        assertEquals(JsonPrimitive(keys.size), rows.first()["binaryFiles"])
        return keys
    }

    private suspend fun full(name: String, streaming: Boolean): File {
        val file = File(archives, name).apply { createNewFile() }
        if (streaming) service.exportStreaming(context, Uri.fromFile(file)) else service.export(context, Uri.fromFile(file))
        return file
    }

    private fun queue(s: String, ref: String, other: String) = MessageOutboxEntity(
        "q", s, "", paths(other), "u", "a", 1,
        payloadJson = AppJson.encodeToString(ChatOutboxPayload(composer = ChatInputDraft(imageRefs = listOf(ref)))),
        queueOrder = 1,
    )

    @Test
    fun jsonSelectsOnlyLiveImageOwnersBeforeQuota() = runBlocking { selectedImages(false) }

    @Test
    fun portableSelectsOnlyLiveImageOwnersAndCountsThem() = runBlocking { selectedImages(true) }

    private suspend fun selectedImages(streaming: Boolean) {
        reopenFiles()
        val held = (1..7).map { writeImage("z-$it.bin", PNG) }
        val uris = held.map(::fileUri)
        val old = writeImage("draft-branch_0.bin", SHARED_BYTES)
        val expired = writeImage("draft-expired_0.bin", SHARED_BYTES)
        writeImage("draft-in-progress.bin", SHARED_BYTES)
        writeImage("foreign.bin", SHARED_BYTES)
        if (!streaming) repeat(2) { writeImage("a-$it.bin", ByteArray(8 * 1024 * 1024)) }
        val workspace = File(context.filesDir, "workspace/a.txt").apply { parentFile?.mkdirs(); writeBytes(SHARED_BYTES) }
        val row = SessionEntity("live", "Live", 1, 2, inputDraft = draft(old))
        db.sessionDao().insert(row)
        db.sessionDao().updateInputDraft(row.id, fixtureDraft(uris[0]))
        db.sessionDao().insert(row.copy(id = "trash", deletedAt = System.currentTimeMillis(), inputDraft = draft(held[1])))
        db.sessionDao().insert(row.copy(id = "expired", deletedAt = 1, inputDraft = draft(expired)))
        val foreign = File(archives, "foreign.bin").apply { writeBytes(PNG) }
        db.messageDao().upsert(MessageEntity("m", row.id, "USER", "", createdAt = 1,
            imageUrlsJson = paths(uris[2], fileUri(foreign)), imageBase64Json = paths(uris[3])))
        db.groupChatDao().upsert(GroupChatEntity("g", "G", memberIdsJson = "[]"))
        db.groupChatMessageDao().upsert(groupImageMessage("group", "g", paths(uris[4])))
        db.messageOutboxDao().upsert(queue(row.id, uris[5], uris[6]))
        val first = full("first", streaming)
        val expected = held.map(::relative).toSet()
        val keys = fileKeys(first, streaming)
        assertTrue("workspace/a.txt" in keys)
        assertEquals(expected, keys.filter { it.startsWith("muse_images/") }.toSet())
        assertNull(db.sessionDao().getById("expired"))
        db.sessionDao().updateInputDraft(row.id, "")
        db.messageOutboxDao().deleteById("q")
        val next = fileKeys(full("next", streaming), streaming)
        assertEquals(expected - setOf(relative(held[0]), relative(held[5]), relative(held[6])),
            next.filter { it.startsWith("muse_images/") }.toSet())
        assertArrayEquals(SHARED_BYTES, workspace.readBytes())
        checkImage(old, SHARED_BYTES)
    }

    @Test
    fun offlineCloudSnapshotExcludesClearedDraft() = runBlocking {
        reopenFiles()
        val old = writeImage("draft-cleared.bin", SHARED_BYTES)
        val kept = writeImage("draft-live.bin", PNG)
        db.sessionDao().insert(SessionEntity("live", "Live", 1, 2, inputDraft = draft(kept)))
        val captured = File(archives, "captured")
        val config = CloudBackupConfig(type = "webdav", webdavUrl = "offline", webdavUsername = "fixture")
        every { settings.cloudBackupConfigFlow } returns flowOf(config)
        coEvery { cloud.uploadBackupWithLatest(any(), any<File>(), any()) } coAnswers {
            secondArg<File>().copyTo(captured)
            StandardCloudBackupWrite.REJECTED
        }
        assertEquals(BackupService.CloudBackupOutcome.WRITE_FAILED, service.exportToCloud())
        assertTrue(relative(kept) in fileKeys(captured, true))
        assertFalse(relative(old) in fileKeys(captured, true))
    }

    @Test
    fun jsonSharedDraftRebasesAndOmittedMiniDraftStaysPrivate() = runBlocking { movedDraft(false) }

    @Test
    fun streamedSharedDraftRebasesAndOmittedMiniDraftStaysPrivate() = runBlocking { movedDraft(true) }

    private suspend fun movedDraft(streaming: Boolean) {
        reopenFiles()
        val image = writeImage("draft-keep.bin", SHARED_BYTES)
        val private = "draft-private.bin"
        val shared = archiveImage(image.name)
        val mini = SessionEntity("mini", "Mini", 1, 2, isMiniPhone = true, inputDraft = fixtureDraft(archiveImage(private)))
        val ordinary = SessionEntity("s", "S", 1, 2, inputDraft = fixtureDraft(shared))
        val omitted = MessageEntity("m", mini.id, "USER", "", createdAt = 1, imageBase64Json = paths(shared))
        val payloads = listOf(relative(image) to PNG, "muse_images/$private" to PNG)
        val uri = if (streaming) archive("move", listOf(mini, ordinary), listOf(omitted), payloads) else {
            val backup = BackupService.Backup(version = 3, exportedAt = 1, sessions = listOf(mini, ordinary),
                messages = listOf(omitted), binaryFiles = payloads.associate { it.first to Base64.getEncoder().encodeToString(it.second) })
            jsonFile(backup)
        }
        checkImage(image, SHARED_BYTES)
        service.import(context, uri)
        val stored = ChatInputDraft.decode(checkNotNull(db.sessionDao().getById("s")).inputDraft)
        assertEquals(listOf(fileUri(image)), stored.imageRefs)
        assertEquals("keep", stored.revision)
        checkImage(image, PNG)
        assertFalse(File(image.parentFile, private).exists())
    }

    private fun jsonFile(backup: BackupService.Backup) = Uri.fromFile(File(archives, "in.json").apply {
        writeText(AppJson.encodeToString(BackupService.Backup.serializer(), backup))
    })

    @Test
    fun mergeUsesOneRealImageForDraftAndMessageWithoutReplacingLocal() = runBlocking {
        reopenFiles()
        val local = writeImage("clash.bin", SHARED_BYTES)
        val ref = archiveImage(local.name)
        val row = SessionEntity("s", "Incoming", 1, 2, inputDraft = fixtureDraft(ref))
        val message = MessageEntity("m", row.id, "USER", "", createdAt = 1, imageUrlsJson = paths(ref))
        db.sessionDao().insert(row.copy(title = "Local", inputDraft = draft(local)))
        val uri = archive("merge", listOf(row), listOf(message), listOf(relative(local) to PNG))
        service.import(context, uri, mode = BackupImportMode.MERGE)
        val imported = db.sessionDao().observeAll().first().single { it.id != row.id }
        val mapped = ChatInputDraft.decode(imported.inputDraft).imageRefs.single()
        assertNotEquals(fileUri(local), mapped)
        assertEquals(paths(mapped), db.messageDao().observeBySession(imported.id).first().single().imageUrlsJson)
        checkImage(local, SHARED_BYTES)
        checkImage(File(mapped.removePrefix("file://")), PNG)
        val repository = SessionRepository(db.sessionDao(), db.messageDao(), db, context, images)
        assertArrayEquals(PNG, Base64.getDecoder().decode(repository.readDraftImages(listOf(mapped)).single()))
    }

    @Test
    fun absentSameRootImageNeverBindsLocalDraft() = runBlocking {
        reopenFiles()
        val local = writeImage("draft-missing.bin", SHARED_BYTES)
        val row = SessionEntity("s", "Incoming", 1, 2, inputDraft = fixtureDraft(fileUri(local)))
        service.import(context, archive("absent", listOf(row), emptyList(), emptyList()))
        val restored = ChatInputDraft.decode(checkNotNull(db.sessionDao().getById(row.id)).inputDraft)
        assertTrue(restored.imageRefs.isEmpty())
        assertEquals("fixture", restored.text)
        checkImage(local, SHARED_BYTES)
        assertFalse(relative(local) in fileKeys(full("second", true), true))
    }

    @Test
    fun absentMergeImageNeverBindsLocalDraft() = runBlocking {
        reopenFiles()
        val local = writeImage("draft-merge-old.bin", SHARED_BYTES)
        val row = SessionEntity("s", "Merged", 1, 2, inputDraft = draft(local))
        service.import(context, archive("missing", listOf(row), emptyList(), emptyList()), mode = BackupImportMode.MERGE)
        val restored = ChatInputDraft.decode(db.sessionDao().observeAll().first().single().inputDraft)
        assertTrue(restored.imageRefs.isEmpty())
        checkImage(local, SHARED_BYTES)
    }

    @Test
    fun outboxOnlyUsesPublishedLegacyFilesAndRejectsInvalidBytes() = runBlocking {
        reopenFiles()
        val a = writeImage("queue-one.bin", SHARED_BYTES)
        val b = writeImage("queue-two.bin", SHARED_BYTES)
        val c = writeImage("draft-unreadable.bin", SHARED_BYTES)
        val row = SessionEntity("s", "S", 1, 2, inputDraft = draft(c))
        val q = queue(row.id, archiveImage(a.name), archiveImage(b.name))
        val image = Base64.getEncoder().encodeToString(PNG)
        val backup = BackupService.Backup(version = 3, exportedAt = 1, sessions = listOf(row), messages = emptyList(),
            messageOutboxes = listOf(q), binaryFiles = mapOf(relative(a) to image, relative(b) to image, relative(c) to "!"))
        service.import(context, jsonFile(backup))
        val actual = checkNotNull(db.messageOutboxDao().getById("q"))
        assertEquals(paths(fileUri(b)), actual.imageBase64Json)
        assertEquals(listOf(fileUri(a)), AppJson.decodeFromString<ChatOutboxPayload>(checkNotNull(actual.payloadJson)).composer?.imageRefs)
        assertTrue(ChatInputDraft.decode(checkNotNull(db.sessionDao().getById(row.id)).inputDraft).imageRefs.isEmpty())
        checkImage(a, PNG)
        checkImage(b, PNG)
    }

    @Test
    fun unknownDraftDoesNotAuthorizeAnExport() = runBlocking {
        reopenFiles()
        val image = writeImage("draft-unknown.bin", SHARED_BYTES)
        db.sessionDao().insert(SessionEntity("s", "S", 1, 2, inputDraft = draft(image).replace("MuseDraft:1", "MuseDraft:9")))
        for (streaming in listOf(true, false)) {
            val output = File(archives, "unknown-$streaming").apply { writeBytes(PNG) }
            val result = runCatching { full(output.name, streaming) }
            if (result.isFailure) assertArrayEquals(PNG, output.readBytes())
            else assertFalse(relative(image) in fileKeys(output, streaming))
        }
    }

    @Test
    fun originalEscapedDraftWithoutAttachmentCannotRecoverByNameAlone() = runBlocking { escapedDraftTransfer(false) }

    @Test
    fun escapedDraftWithProvenAttachmentRetainsOriginalReference() = runBlocking { escapedDraftTransfer(true) }

    private suspend fun escapedDraftTransfer(present: Boolean) {
        reopenFiles()
        val file = writeImage("restored.bin", PNG)
        val orphan = writeImage("orphan.bin", PNG)
        val unclaimed = writeImage("draft-pending_0.bin", PNG)
        val rows = List(20) { SessionEntity("old-$it", "Text", 1, 2, inputDraft = "old") }
        val last = SessionEntity("last", "Last", 1, 2, inputDraft = escapeImageSlashes(draft(file)), deletedAt = System.currentTimeMillis())
        val payloads = if (present) listOf(relative(file) to SHARED_BYTES) else emptyList()
        service.import(context, archive("old.ndjson", rows + last, emptyList(), payloads))
        val actual = checkNotNull(db.sessionDao().getById(last.id))
        val original = ChatInputDraft.decode(last.inputDraft)
        if (present) {
            assertEquals(last.inputDraft, actual.inputDraft)
            checkImage(file, SHARED_BYTES)
        } else {
            assertEquals(original.copy(imageRefs = emptyList()), ChatInputDraft.decode(actual.inputDraft))
            assertFalse(relative(file) in fileKeys(full("retry", true), true))
        }
        assertFalse(orphan.exists())
        checkImage(unclaimed, PNG)
        assertFalse(relative(unclaimed) in fileKeys(full("public", true), true))
    }

    @Test
    fun legacyMissingGroupFileKeepsOnlyInlineImage() = runBlocking {
        reopenFiles()
        val file = writeImage("legacy-group.bin", SHARED_BYTES)
        val group = GroupChatEntity("legacy-group", "Legacy group", memberIdsJson = "[]")
        val inline = Base64.getEncoder().encodeToString(PNG)
        val row = groupImageMessage("legacy-group-row", group.id, escapeImageSlashes(paths(fileUri(file), inline)))
        importLegacyGroups("old.json", group, row)
        val restored = checkNotNull(db.groupChatMessageDao().getById(row.id))
        assertEquals(listOf(inline), AppJson.decodeFromString<List<String>>(restored.imageBase64Json))
        assertFalse(relative(file) in fileKeys(full("again", false), false))
    }

    @Test
    fun retainedOutboxAndQueueMapOnlyRealFilesOnStreamedTransfer() = runBlocking {
        reopenFiles()
        val a = writeImage("queue-one.bin", SHARED_BYTES)
        val b = writeImage("queue-two.bin", SHARED_BYTES)
        val c = writeImage("queue-three.bin", SHARED_BYTES)
        val row = SessionEntity("s", "S", 1, 2)
        db.sessionDao().insert(row)
        val q = queue("s", fileUri(a), fileUri(b))
        db.messageOutboxDao().upsert(q)
        db.messageOutboxDao().upsert(q.copy(id = "sent", queueOrder = null, imageBase64Json = paths(fileUri(c)), payloadJson = null))
        val file = full("queued", true)
        val before = file.readBytes()
        assertEquals(setOf(relative(a), relative(b), relative(c)), fileKeys(file, true).filter { it.startsWith("muse_images/") }.toSet())
        listOf(a, b, c).forEach { it.writeBytes(PNG); checkImage(it, PNG) }
        service.import(context, Uri.fromFile(file))
        assertArrayEquals(before, file.readBytes())
        assertEquals(q, db.messageOutboxDao().getById(q.id))
        assertEquals(paths(fileUri(c)), db.messageOutboxDao().getById("sent")?.imageBase64Json)
        listOf(a, b, c).forEach { checkImage(it, SHARED_BYTES) }
        reopenFiles()
        listOf(a, b, c).forEach { checkImage(it, SHARED_BYTES) }
    }

    @Test
    fun samePackageOldUserRootAndRelativeKeysBindOnNewRoot() = runBlocking {
        reopenFiles()
        val a = writeImage("draft-one.bin", SHARED_BYTES)
        val b = writeImage("draft-two.bin", SHARED_BYTES)
        val c = writeImage("draft-three.bin", SHARED_BYTES)
        val ref = archiveImage(a.name).replace("/user/0/", "/user/12/")
        val earlier = archiveImage(b.name).replace("/user/0/", "/data/")
        val row = SessionEntity("incoming", "S", 1, 2, inputDraft = fixtureDraft(ref, earlier, relative(c)))
        val files = listOf(a, b, c)
        val uri = archive("legacy-buffer", listOf(row), emptyList(), files.map { relative(it) to PNG }, buffered = true)
        service.import(context, uri)
        val actual = ChatInputDraft.decode(checkNotNull(db.sessionDao().getById(row.id)).inputDraft)
        assertEquals(files.map(::fileUri), actual.imageRefs)
        files.forEach { checkImage(it, PNG) }
        assertEquals(files.map(::relative).toSet(), fileKeys(full("again", true), true).filter { it.startsWith("muse_images/") }.toSet())
    }

    @Test
    fun mixedUnknownDraftDoesNotReadSameNameOrAuthorizePrivateShare() = runBlocking {
        reopenFiles()
        val image = writeImage("draft-mystery.bin", SHARED_BYTES)
        val raw = draft(image).dropLast(1) + ""","future":true}"""
        val row = SessionEntity("s", "S", 1, 2, inputDraft = raw)
        db.sessionDao().insert(row)
        assertFalse(relative(image) in fileKeys(full("future", false), false))
        service.import(context, archive("incoming", listOf(row), emptyList(), emptyList()))
        val value = checkNotNull(db.sessionDao().getById(row.id)).inputDraft
        assertTrue("future" in value)
        assertTrue(ChatInputDraft.decode(value).imageRefs.isEmpty())
        checkImage(image, SHARED_BYTES)
    }

    @Test
    fun mergeFailureRollsBackNewFileAndPreservesLocalDraft() = runBlocking {
        reopenFiles()
        val image = writeImage("draft-shared.bin", SHARED_BYTES)
        val row = SessionEntity("s", "Live", 1, 2, inputDraft = draft(image))
        db.sessionDao().insert(row)
        val message = MessageEntity("m", "s", "USER", "", createdAt = 1)
        val uri = archive("rollback", listOf(row), listOf(message), listOf(relative(image) to PNG))
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_message BEFORE INSERT ON messages BEGIN SELECT RAISE(ABORT, 'fixture'); END",
        )
        assertTrue(runCatching { service.import(context, uri, mode = BackupImportMode.MERGE) }.isFailure)
        reopenFiles()
        assertEquals(listOf(row), db.sessionDao().observeAll().first())
        assertEquals(listOf(image), checkNotNull(image.parentFile).walk().filter { it.isFile }.toList())
        checkImage(image, SHARED_BYTES)
    }

    @Test
    fun orphanOnlyDirectoryCannotAuthorizeExternalTransfer() = runBlocking {
        reopenFiles()
        val image = writeImage("fixture.bin", PNG)
        val avatar = File(context.filesDir, "avatar/a.bin").apply { parentFile?.mkdirs(); writeBytes(SHARED_BYTES) }
        val first = full("directory", true)
        assertFalse(relative(image) in fileKeys(first, true))
        assertTrue("avatar/a.bin" in fileKeys(first, true))
        db.sessionDao().insert(SessionEntity("s", "S", 1, 2, inputDraft = draft(image)))
        val second = full("held", true)
        image.writeBytes(SHARED_BYTES)
        avatar.writeBytes(PNG)
        service.import(context, Uri.fromFile(second))
        checkImage(image, PNG)
        assertArrayEquals(SHARED_BYTES, avatar.readBytes())
    }


    private suspend fun sharedGroupRestore(portable: Boolean, buffered: Boolean = false) {
        val shared = if (buffered) {
            File(context.filesDir, "muse_images/shared-private.bin").also { assertFalse(it.exists()) }
        } else {
            writeImage("shared-private.bin", SHARED_BYTES).also { assertArrayEquals(SHARED_BYTES, inlineBytes(fileUri(it))) }
        }
        val mini = SessionEntity("old", "Private", 1L, 2L, isMiniPhone = true)
        val omitted = MessageEntity(
            "omitted", mini.id, "USER", "", createdAt = 3L,
            imageUrlsJson = paths(archiveImage(shared.name), archiveImage("private-only.bin")),
        )
        val group = GroupChatEntity("group", "Group", memberIdsJson = "[]")
        val external = File(archives, "external.bin").apply { writeBytes(SHARED_BYTES) }
        val row = groupImageMessage("g-row", group.id, escapeImageSlashes(paths(archiveImage(shared.name), fileUri(external))))
        val payloads = listOf(relative(shared) to PNG, "muse_images/private-only.bin" to SHARED_BYTES)
        val uri = if (portable) {
            archive(
                "group.ndjson", listOf(mini), listOf(omitted), payloads,
                groupChats = listOf(group), groupMessages = listOf(row), buffered = buffered,
            )
        } else {
            val backup = BackupService.Backup(
                version = 3, exportedAt = 1L, sessions = listOf(mini), messages = listOf(omitted),
                groupChats = listOf(group), groupChatMessages = listOf(row),
                binaryFiles = payloads.associate { it.first to Base64.getEncoder().encodeToString(it.second) },
            )
            Uri.fromFile(File(archives, "group.json").apply { writeText(AppJson.encodeToString(BackupService.Backup.serializer(), backup)) })
        }
        if (!portable) {
            assertTrue(runCatching { service.import(context, uri, mode = BackupImportMode.MERGE) }.isFailure)
            assertNull(db.groupChatMessageDao().getById(row.id))
            assertArrayEquals(SHARED_BYTES, shared.readBytes())
        }
        service.import(context, uri)
        assertNull(db.sessionDao().getById(mini.id))
        assertNull(db.messageDao().getByMessageId(omitted.id))
        assertFalse(File(context.filesDir, "muse_images/private-only.bin").exists())
        val restored = checkNotNull(db.groupChatMessageDao().getById(row.id))
        assertEquals(row.copy(imageBase64Json = restored.imageBase64Json), restored)
        assertEquals(listOf(fileUri(shared), fileUri(external)), AppJson.decodeFromString<List<String>>(restored.imageBase64Json))
        assertArrayEquals(SHARED_BYTES, external.readBytes())
        assertArrayEquals(PNG, shared.readBytes())
        assertArrayEquals(PNG, inlineBytes(fileUri(shared)))
        assertNull(journal.incompleteEntry())
    }

    @Test
    fun portableExportRoundTripsOrdinaryArchivedPrefix() = runBlocking { prefixRoundTrip(portable = true) }

    @Test
    fun legacyExportRoundTripsOrdinaryArchivedPrefix() = runBlocking { prefixRoundTrip(portable = false) }

    private suspend fun prefixRoundTrip(portable: Boolean) {
        val session = SessionEntity(LEGACY_MINI_FAVORITE_PREFIX + "old", "Archive", 1L, 2L, archived = true)
        val image = writeImage("normal_0.bin", PNG)
        val attachment = File(context.filesDir, "workspace/attachments/example.txt").apply {
            parentFile?.mkdirs()
            writeText("original")
        }
        val message = MessageEntity(
            "normal", session.id, "ASSISTANT", "Keep", createdAt = 12L, favorite = true, favoriteTag = "Work",
            imageUrlsJson = paths(fileUri(image)), reasoning = "ordinary", seq = 11L, modelId = "local",
            attachmentsJson = """[{"id":"fixture","name":"example.txt","workspacePath":"attachments/example.txt"}]""",
        )
        db.sessionDao().insert(session)
        db.messageDao().upsert(message)
        val uri = Uri.fromFile(File(archives, "prefix.backup").apply { createNewFile() })
        val exported = if (portable) service.exportStreaming(context, uri) else service.export(context, uri)
        assertEquals(1 to 1, exported)
        attachment.writeText("replaced")
        image.writeBytes(SHARED_BYTES)
        assertArrayEquals(SHARED_BYTES, inlineBytes(fileUri(image)))
        db.messageDao().upsert(message.copy(content = "Changed"))
        assertEquals(1 to 1, service.import(context, uri))
        assertEquals(session.copy(warmupPending = true), db.sessionDao().getById(session.id))
        assertEquals(message, readMessage(message.id))
        assertEquals("original", attachment.readText())
        assertArrayEquals(PNG, image.readBytes())
        assertArrayEquals(PNG, inlineBytes(fileUri(image)))
    }

    private suspend fun importLegacyGroups(
        name: String,
        group: GroupChatEntity,
        message: GroupChatMessageEntity,
        binaryFiles: Map<String, String> = emptyMap(),
    ) {
        val backup = BackupService.Backup(
            version = 3,
            exportedAt = 1L,
            sessions = emptyList(),
            messages = emptyList(),
            groupChats = listOf(group),
            groupChatMessages = listOf(message),
            binaryFiles = binaryFiles,
        )
        val archive = File(archives, name).apply { writeText(AppJson.encodeToString(BackupService.Backup.serializer(), backup)) }
        service.import(context, Uri.fromFile(archive))
    }

    private fun groupImageMessage(id: String, chatId: String, parts: String): GroupChatMessageEntity =
        GroupChatMessageEntity(id, chatId, "user", "fixture-user", "Fixture", "Group image", imageBase64Json = parts)

    private fun escapeImageSlashes(encoded: String): String = encoded.replace("/", "\\/")

    private data class RetainedPair(val session: SessionEntity, val question: MessageEntity, val answer: MessageEntity)

    private fun retainedPair(url: String, shared: String): RetainedPair {
        val session = SessionEntity("agent-context", "Synthetic Agent", 5L, 6L, isAgentSession = true)
        val question = MessageEntity(
            "saved-question", session.id, "USER", "Original question", createdAt = 7L,
            superseded = true, contextOnly = true, imageUrlsJson = paths(*listOf(url, shared).distinct().toTypedArray()),
        )
        val answer = MessageEntity(
            "saved-answer", session.id, "ASSISTANT", "Saved reply", createdAt = 8L,
            favorite = true, favoriteTag = "group", superseded = true, parentMessageId = question.id,
            replyToMessageId = question.id, imageBase64Json = paths(shared),
        )
        return RetainedPair(session, question, answer)
    }

    private suspend fun insert(pair: RetainedPair) {
        db.sessionDao().insert(pair.session)
        db.messageDao().upsert(pair.question)
        db.messageDao().upsert(pair.answer)
    }

    private suspend fun assertRetainedPair(question: MessageEntity, answer: MessageEntity) {
        assertTrue(question.superseded && question.contextOnly && !question.favorite)
        assertTrue(answer.superseded && !answer.contextOnly && answer.favorite)
        assertEquals(answer.sessionId, question.sessionId)
        assertEquals(question.id, answer.parentMessageId)
        assertEquals(question.id, answer.replyToMessageId)
        assertTrue(db.messageDao().getRecentBySession(answer.sessionId, 10).isEmpty())
        assertTrue(db.messageDao().observeRetainedFavorites().first().none { it.id == question.id })
    }

    private fun cardSession(id: String, legacy: Boolean = false) = SessionEntity(
        id, if (legacy) "" else "Synthetic cards", 1L, 2L,
        folderId = CARD_FAVORITE_SESSION_MARKER, archived = true, ignoreMemory = legacy,
    )

    private fun cardMessage(id: String, sessionId: String, title: String, uri: String) = MessageEntity(
        id, sessionId, "ASSISTANT", title, createdAt = 9L, favorite = true, favoriteTag = "group",
        superseded = sessionId.startsWith(LEGACY_MINI_FAVORITE_PREFIX), imageUrlsJson = paths(uri),
    )

    private fun archiveImage(name: String): String = "file:///data/user/0/${context.packageName}/files/muse_images/$name"

    private fun relative(file: File): String = "muse_images/" + file.name

    private fun writeImage(name: String, bytes: ByteArray) = File(context.filesDir, "muse_images/$name").apply {
        parentFile?.mkdirs()
        writeBytes(bytes)
    }

    private fun paths(vararg entries: String): String = AppJson.encodeToString(entries.toList())

    private fun fileUri(file: File): String = "file://" + file.absolutePath

    private suspend fun readMessage(id: String): MessageEntity = checkNotNull(db.messageDao().getByMessageId(id))

    private fun inlineBytes(uri: String): ByteArray = Base64.getDecoder().decode(images.toBase64List(listOf(uri)).single())

    private suspend fun archive(
        name: String,
        sessions: List<SessionEntity>,
        messages: List<MessageEntity>,
        payloads: List<Pair<String, ByteArray>>,
        wrongDigest: Boolean = false,
        groupChats: List<GroupChatEntity> = emptyList(),
        groupMessages: List<GroupChatMessageEntity> = emptyList(),
        buffered: Boolean = false,
    ): Uri {
        val tempPayloads = File(archives, "$name-payloads").apply { check(mkdir()) }
        val file = File(archives, name)
        val meta = buildJsonObject {
            put("type", "meta")
            put("version", PORTABLE_BACKUP_VERSION)
            portableRequiredCounts(PORTABLE_BACKUP_VERSION).forEach { put(it, 0) }
            put("sessions", sessions.size)
            put("messages", messages.size)
            put("binaryFiles", payloads.size)
            put("groupChats", groupChats.size)
            put("groupChatMessages", groupMessages.size)
        }
        val digest = BackupRecordDigest()
        file.bufferedWriter().use { writer ->
            fun line(record: JsonObject) {
                val encoded = record.toString()
                digest.add(encoded)
                writer.appendLine(encoded)
            }
            line(meta)
            sessions.forEach { line(record("session", SessionEntity.serializer(), it)) }
            messages.forEach { line(record("message", MessageEntity.serializer(), it)) }
            groupChats.forEach { line(record("groupChat", GroupChatEntity.serializer(), it)) }
            groupMessages.forEach { line(record("groupChatMessage", GroupChatMessageEntity.serializer(), it)) }
            for ((index, payload) in payloads.withIndex()) {
                if (buffered) {
                    line(buildJsonObject {
                        put("type", "binaryFile")
                        put("path", payload.first)
                        put("content", Base64.getEncoder().encodeToString(payload.second))
                    })
                    continue
                }
                val source = File(tempPayloads, "$index.bin").apply { writeBytes(payload.second) }
                val records = File(tempPayloads, "$index.ndjson")
                records.bufferedWriter().use { BackupStreamFiles.write(it, payload.first, source) }
                records.forEachLine { line(AppJson.decodeFromString(JsonObject.serializer(), it)) }
            }
            writer.appendLine(buildJsonObject {
                put("type", PORTABLE_TRAILER)
                put("sha256", if (wrongDigest) "damaged-fixture-digest" else digest.finish())
            }.toString())
        }
        return Uri.fromFile(file)
    }

    private fun <T> record(type: String, serializer: KSerializer<T>, item: T): JsonObject = buildJsonObject {
        put("type", type)
        put("data", AppJson.encodeToJsonElement(serializer, item))
    }

    private companion object {
        val PNG: ByteArray = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGNgaPgPAAIDAYAkYfWXAAAAAElFTkSuQmCC",
        )
        val SHARED_BYTES: ByteArray = byteArrayOf(82, 55, 0, 21, 44)
    }
}
