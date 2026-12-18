package io.zer0.muse.data.session

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.mockk.mockk
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.groupchat.GroupChatEntity
import io.zer0.muse.data.groupchat.GroupChatMessageDao
import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import io.zer0.muse.data.groupchat.GroupChatRepository
import java.io.File
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class ManagedImageCleanupTest {
    @get:Rule val directory = TemporaryFolder()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val owner = UUID.randomUUID().toString()
    private val other = UUID.randomUUID().toString()
    private val bytes = ByteArray(1300) { it.toByte() }
    private val encoded = Base64.getEncoder().encodeToString(bytes)
    private lateinit var db: MuseDb
    private lateinit var root: File
    private lateinit var image: File
    private val store get() = MessageImageStore(root)
    private val sessions get() = SessionRepository(db.sessionDao(), db.messageDao(), db, context, store)

    private fun groups(dao: GroupChatMessageDao = db.groupChatMessageDao()) =
        GroupChatRepository(db, db.groupChatDao(), dao, mockk(), store, context, mockk())

    private fun reopen() {
        if (::db.isInitialized) db.close()
        db = Room.databaseBuilder(context, MuseDb::class.java, "img").build()
    }

    private val previousFts = MessageFtsRuntime.useFts5

    @Before
    fun setup() = runBlocking {
        reopen()
        MessageFtsRuntime.useFts5 = true
        root = directory.newFolder("images")
        image = File(store.toPersistable(owner, listOf(encoded)).single().removePrefix("file://"))
        db.sessionDao().insert(SessionEntity("s", "session", 1, 1, isAgentSession = true))
        db.groupChatDao().upsert(GroupChatEntity("g", "group", memberIdsJson = "[]"))
    }

    @After
    fun close() {
        MessageFtsRuntime.useFts5 = previousFts
        db.close()
    }

    private fun json(path: String) = Json.encodeToString(listOf(path))
    private val uri get() = "file://" + image.absolutePath
    private val escaped get() = json(uri).replace("/", "\\/").replace("file", "\\u0066ile")
    private fun row(id: String, data: String = "[]", urls: String = "[]") =
        MessageEntity(id, "s", "USER", "message", createdAt = 1, imageBase64Json = data, imageUrlsJson = urls)

    private suspend fun group(id: String, data: String) {
        db.groupChatMessageDao().upsert(GroupChatMessageEntity(id, "g", "user", "me", "Me", "message", data))
    }

    @Test
    fun ordinaryOwnerAbsoluteGroupReferenceThenDeleteChat() = runBlocking {
        db.messageDao().upsert(row(owner, json(uri)))
        group(other, json(image.absolutePath))
        sessions.deleteMessage(owner)
        reopen()
        assertArrayEquals(bytes, image.readBytes())
        assertTrue(groups().deleteChat("g"))
        assertFalse(image.exists())
    }

    @Test
    fun groupOwnerEscapedOrdinaryUrlSurvivesReopenThenLastDeletion() = runBlocking {
        group(owner, json(uri))
        db.messageDao().upsert(row(other, urls = escaped))
        assertTrue(groups().deleteMessage(owner))
        reopen()
        assertArrayEquals(bytes, image.readBytes())
        sessions.deleteMessage(other)
        assertFalse(image.exists())
    }

    @Test
    fun ordinaryOwnerThenGroupLastWithUnrelatedMessageId() = runBlocking {
        db.messageDao().upsert(row(owner, urls = json(uri)))
        group(other, json(uri))
        sessions.deleteMessage(owner)
        reopen()
        assertEquals(encoded, store.toBase64List(listOf(uri)).single())
        assertTrue(groups().deleteMessage(other))
        assertFalse(image.exists())
    }

    @Test
    fun groupOwnerAbsoluteOrdinaryBase64SurvivesUnstarUntilExplicitPurge() = runBlocking {
        group(owner, json(uri))
        db.messageDao().upsert(row(other, json(image.absolutePath)).copy(favorite = true, superseded = true))
        assertTrue(groups().deleteMessage(owner))
        val generation = ProcessWriteGate.generation
        sessions.changeMessageFavorites(setOf(other), MessageFavoriteChange.SetFavorite(false), generation)
        reopen()
        assertArrayEquals(bytes, image.readBytes())
        val retained = sessions.observeRetainedFavorites().first().single()
        assertTrue(sessions.deleteRetainedFavorite(retained, generation))
        assertFalse(image.exists())
    }

    @Test
    fun malformedSurvivingRowDefersDeletion() = runBlocking {
        group(owner, json(uri))
        db.messageDao().upsert(row(other, urls = "["))
        assertTrue(groups().deleteMessage(owner))
        assertArrayEquals(bytes, image.readBytes())
    }

    @Test
    fun interruptedReferenceQueryDefersDeletion() = runBlocking {
        group(owner, json(uri))
        val broken = object : GroupChatMessageDao by db.groupChatMessageDao() {
            override suspend fun getImageFileReferences(): List<String> = error("interrupted")
        }
        assertTrue(groups(broken).deleteMessage(owner))
        assertArrayEquals(bytes, image.readBytes())
    }

    @Test
    fun rolledBackDeleteLeavesImageAndRow() = runBlocking {
        group(owner, json(uri))
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER stop_delete BEFORE DELETE ON group_chat_messages BEGIN SELECT RAISE(ABORT, 'fixture'); END",
        )
        assertTrue(runCatching { groups().deleteMessage(owner) }.isFailure)
        reopen()
        assertEquals(1, db.groupChatMessageDao().countByChat("g"))
        assertArrayEquals(bytes, image.readBytes())
    }

    @Test
    fun overwriteSnapshotKeepsAbsoluteReferenceAndIgnoresForeignBasename() {
        val foreign = directory.newFile(image.name).apply { writeBytes(bytes) }
        val snapshot = store.snapshotStoredFilePaths() + foreign.absolutePath
        store.deleteSnapshotFilesNotReferenced(snapshot, setOf(image.absolutePath))
        assertArrayEquals(bytes, image.readBytes())
        store.deleteSnapshotFilesNotReferenced(snapshot, setOf("file://" + foreign.absolutePath))
        assertFalse(image.exists())
        assertArrayEquals(bytes, foreign.readBytes())
    }

    @Test
    fun traversalMessageIdCannotWriteOutsideRoot() {
        assertEquals(listOf(encoded), store.toPersistable("../escape", listOf(encoded)))
        assertFalse(directory.root.listFiles().orEmpty().any { it.name.startsWith("escape_") })
    }

    @Test
    fun escapedGroupReferenceAfterManyInlineRowsSurvivesUntilFinalDelete() = runBlocking {
        repeat(18) { group("inline-$it", json("A".repeat(64 * 1024))) }
        group(other, escaped)
        db.messageDao().upsert(row(owner, json(uri)))
        sessions.deleteMessage(owner)
        reopen()
        assertArrayEquals(bytes, image.readBytes())
        assertTrue(groups().deleteMessage(other))
        assertFalse(image.exists())
    }

    @Test
    fun reverseOrderKeepsOrdinaryOwnerUntilDeleted() = runBlocking {
        group(other, json(uri).replace("/", "\\/"))
        db.messageDao().upsert(row(owner, urls = json(image.absolutePath)))
        assertTrue(groups().deleteMessage(other))
        reopen()
        assertArrayEquals(bytes, image.readBytes())
        sessions.deleteMessage(owner)
        assertFalse(image.exists())
    }

    @Test
    fun sameNameOutsideDoesNotProtectLocalOrBecomeDeletionTarget() = runBlocking {
        val outside = directory.newFile(image.name).apply { writeBytes(bytes) }
        group(owner, json(uri))
        db.messageDao().upsert(row(other, urls = json(outside.absolutePath)))
        assertTrue(groups().deleteMessage(owner))
        assertFalse(image.exists())
        sessions.deleteMessage(other)
        assertArrayEquals(bytes, outside.readBytes())
    }

    @Test
    fun malformedDeletedRowDefersCleanupWithoutLosingDeletion() = runBlocking {
        group(owner, "[")
        assertTrue(groups().deleteMessage(owner))
        assertEquals(0, db.groupChatMessageDao().countByChat("g"))
        assertArrayEquals(bytes, image.readBytes())
    }

    @Test
    fun percentEncodedUriKeepsFileDuringSnapshotCleanup() {
        val named = File(root, "name with space_0.bin").apply { writeBytes(bytes) }
        store.deleteSnapshotFilesNotReferenced(store.snapshotStoredFilePaths(), setOf(named.toURI().toASCIIString()))
        assertArrayEquals(bytes, named.readBytes())
        assertFalse(image.exists())
    }

    @Test
    fun groupBulkDeleteRetainsOnlyStillReferencedFiles() = runBlocking {
        val files = (0..18).map {
            val ref = store.toPersistable("foreign-$it", listOf(encoded)).single()
            group("row-$it", json(ref))
            File(ref.removePrefix("file://"))
        }
        db.messageDao().upsert(row(other, urls = json(files.last().absolutePath)))
        assertTrue(groups().deleteChat("g"))
        reopen()
        assertEquals(listOf(files.last()), files.filter(File::exists))
        assertArrayEquals(bytes, files.last().readBytes())
        sessions.deleteMessage(other)
        assertFalse(files.last().exists())
    }

    @Test
    fun fullyEscapedRestoredPathWithoutOwnerPrefixIsTrackedAndReclaimed() = runBlocking {
        val restored = File(root, "restored.bin").apply { writeBytes(bytes) }
        val draft = File(root, "draft-other_0.bin").apply { writeBytes(bytes) }
        val escapedPath = restored.absolutePath.map { "\\u" + it.code.toString(16).padStart(4, '0') }.joinToString("")
        group(other, """["$escapedPath",${Json.encodeToString(draft.absolutePath)}]""")
        val snapshot = store.snapshotStoredFilePaths()
        val references = db.groupChatMessageDao().getImageFileReferences().flatMap { Json.decodeFromString<List<String>>(it) }
        store.deleteSnapshotFilesNotReferenced(snapshot, references.toSet())
        assertArrayEquals(bytes, restored.readBytes())
        assertArrayEquals(bytes, draft.readBytes())
        assertTrue(groups().deleteMessage(other))
        assertFalse(restored.exists())
        assertArrayEquals(bytes, draft.readBytes())
    }
}
