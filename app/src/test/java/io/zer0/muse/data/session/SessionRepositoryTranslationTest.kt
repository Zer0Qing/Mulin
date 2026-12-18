package io.zer0.muse.data.session

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.StoredMessageKey
import io.zer0.common.AppJson
import io.zer0.common.ProcessWriteGate
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class SessionRepositoryTranslationTest {
    @get:Rule val folder = TemporaryFolder()
    private lateinit var database: MuseDb
    private lateinit var repository: SessionRepository
    private val dao get() = database.messageDao()

    @Before
    fun openDatabase() {
        val context: Context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).allowMainThreadQueries().build()
        repository = SessionRepository(
            sessionDao = database.sessionDao(),
            messageDao = dao,
            database = database,
            context = context,
            messageImageStore = MessageImageStore(folder.root),
        )
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    private suspend fun seed(id: String = "80000000-0000-4000-8000-000000000001"): MessageEntity {
        database.sessionDao().insert(SessionEntity("fixture-session", "Fixture", 1, 1))
        return MessageEntity(
            id = id,
            sessionId = "fixture-session",
            role = MessageRole.ASSISTANT.name,
            content = "fixture body",
            reasoning = "fixture reasoning",
            createdAt = 10,
            commitSeq = 9,
            seq = 8,
            favorite = true,
            favoriteTag = "keep",
            translationsJson = """{"ja":"old language"}""",
        ).also { dao.upsert(it) }
    }

    private suspend fun address(row: MessageEntity): SessionRepository.TranslationSource =
        checkNotNull(repository.resolveTranslationSource(
            row.sessionId,
            checkNotNull(repository.getMessageAsUiMessage(row.id)),
            ProcessWriteGate.generation,
        ))

    @Test
    fun rawNonUuidRemainsTheOnlyWriteTargetWhenTheFirstDisplayIdIsOccupied() = runBlocking {
        val row = seed("legacy:key")
        val canonical = UUID.nameUUIDFromBytes("saved:0:${row.id}".encodeToByteArray()).toString()
        val other = row.copy(id = canonical)
        dao.upsert(other)
        val displayed = checkNotNull(repository.getMessageAsUiMessage(row.id))
        assertEquals(StoredMessageKey(row.id, row.sessionId), displayed.storedKey)
        assertNotEquals(canonical, displayed.id.toString())
        assertFalse(AppJson.encodeToString(displayed).contains(row.id))
        val source = address(row)

        assertTrue(repository.saveMessageTranslation(source, "en", "translated"))
        assertEquals(other, dao.getByMessageId(canonical))
        assertNull(dao.getByMessageId(displayed.id.toString()))
        val saved = checkNotNull(dao.getByMessageId(row.id))
        assertEquals(row, saved.copy(translationsJson = row.translationsJson))
        assertEquals(mapOf("ja" to "old language", "en" to "translated"), repository.getMessageAsUiMessage(row.id)?.translations)
    }

    @Test
    fun aLaterCanonicalCollisionCannotCaptureAStaleLegacyProjection() = runBlocking {
        val row = seed("legacy:later")
        val stale = checkNotNull(repository.getMessageAsUiMessage(row.id))
        dao.upsert(row.copy(id = stale.id.toString()))
        assertNull(repository.resolveTranslationSource(row.sessionId, stale, ProcessWriteGate.generation))
        assertEquals(row.translationsJson, dao.getByMessageId(row.id)?.translationsJson)
        assertEquals(row.translationsJson, dao.getByMessageId(stale.id.toString())?.translationsJson)
    }

    @Test
    fun editingInPlaceOrReplacingAnIdenticalRowInvalidatesTheRequest() = runBlocking {
        val row = seed()
        val beforeEdit = address(row)
        database.openHelper.writableDatabase.execSQL(
            "UPDATE messages SET content = ? WHERE id = ?", arrayOf("edited", row.id),
        )
        assertFalse(repository.saveMessageTranslation(beforeEdit, "en", "old translation"))
        assertEquals("edited", dao.getByMessageId(row.id)?.content)
        assertEquals(row.translationsJson, dao.getByMessageId(row.id)?.translationsJson)

        val edited = checkNotNull(dao.getByMessageId(row.id))
        val beforeReplacement = address(edited)
        dao.upsert(edited)
        assertFalse(repository.saveMessageTranslation(beforeReplacement, "en", "replaced translation"))
        assertEquals(edited, dao.getByMessageId(row.id))
    }

    @Test
    fun hiddenDeletedAndReownedMessagesAreNeverWrittenOrRecreated() = runBlocking {
        val row = seed()
        val initial = address(row)
        database.openHelper.writableDatabase.execSQL("UPDATE messages SET superseded = 1 WHERE id = ?", arrayOf(row.id))
        assertFalse(repository.saveMessageTranslation(initial, "en", "hidden"))
        assertEquals(row.translationsJson, dao.getByMessageId(row.id)?.translationsJson)
        database.openHelper.writableDatabase.execSQL("UPDATE messages SET superseded = 0 WHERE id = ?", arrayOf(row.id))
        val beforeOwner = address(row)
        database.openHelper.writableDatabase.execSQL(
            "UPDATE sessions SET assistantId = 'fixture-other' WHERE id = ?", arrayOf(row.sessionId),
        )
        assertFalse(repository.saveMessageTranslation(beforeOwner, "en", "old owner"))
        val beforeDelete = address(row)
        database.openHelper.writableDatabase.execSQL("UPDATE messages SET deletedAt = 12 WHERE id = ?", arrayOf(row.id))
        assertFalse(repository.saveMessageTranslation(beforeDelete, "en", "deleted"))
        database.openHelper.writableDatabase.execSQL("DELETE FROM messages WHERE id = ?", arrayOf(row.id))
        assertFalse(repository.saveMessageTranslation(beforeDelete, "en", "missing"))
        assertNull(dao.getByMessageId(row.id))
    }

    @Test
    fun restoreGenerationRejectsOldWorkAndSavingMergesTheLatestTranslationColumnOnly() = runBlocking {
        val row = seed()
        val stale = address(row)
        assertTrue(ProcessWriteGate.begin())
        try {
            assertFalse(repository.saveMessageTranslation(stale, "en", "during restore"))
        } finally {
            ProcessWriteGate.end()
        }
        assertFalse(repository.saveMessageTranslation(stale, "en", "after restore"))
        val current = address(row)
        assertTrue(repository.saveMessageTranslation(current, "de", "another translation"))
        dao.setMessageFavoriteTag(row.id, "latest")
        val before = checkNotNull(dao.getByMessageId(row.id))

        assertTrue(repository.saveMessageTranslation(current, "en", "current translation"))
        val after = checkNotNull(dao.getByMessageId(row.id))
        assertEquals(before, after.copy(translationsJson = before.translationsJson))
        assertEquals(
            mapOf("ja" to "old language", "de" to "another translation", "en" to "current translation"),
            repository.getMessageAsUiMessage(row.id)?.translations,
        )
    }
}
