package io.zer0.muse.data.session

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.assistant.AssistantEntity
import java.io.File
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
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
@Config(sdk = [33], application = Application::class, manifest = Config.NONE)
class AgentComposerWriteRoomTest {
    @get:Rule val directory = TemporaryFolder()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val image = Base64.getEncoder().encodeToString(ByteArray(1300) { it.toByte() })
    private lateinit var db: MuseDb
    private lateinit var root: File
    private lateinit var store: MessageImageStore
    private val original = SessionEntity("B1", "test", 1, 1, assistantId = "B", isAgentSession = true, inputDraft = "X")

    @Before
    fun setup() = runBlocking {
        db = Room.databaseBuilder(context, MuseDb::class.java, "agent-write").build()
        root = directory.newFolder("images")
        store = MessageImageStore(root)
        db.assistantDao().upsert(AssistantEntity("B", "test"))
        db.sessionDao().insert(original)
    }

    @After
    fun close() {
        db.close()
    }

    private suspend fun save(
        dao: SessionDao = db.sessionDao(),
        generation: Long = ProcessWriteGate.generation,
        current: () -> Boolean = { true },
        encode: (List<String>) -> String = { "Y" },
    ) = SessionRepository(dao, db.messageDao(), db, context, store)
        .saveAgentComposerDraft("B1", "B", generation, listOf(image), current, encode)

    private fun rotate() {
        check(ProcessWriteGate.begin())
        ProcessWriteGate.end()
    }

    @Test
    fun currentWriterSavesTextAndReadableImage() = runBlocking {
        save { it.single() }
        val reference = checkNotNull(db.sessionDao().getById("B1")).inputDraft
        assertTrue(reference.startsWith("file://"))
        assertEquals(image, store.toBase64List(listOf(reference)).single())
    }

    @Test
    fun oldWriterCannotOverwriteReplacementWithSameKey() = runBlocking {
        val encoded = CountDownLatch(1)
        val release = CountDownLatch(1)
        val result = async(Dispatchers.Default) {
            runCatching {
                save {
                    encoded.countDown()
                    check(release.await(10, TimeUnit.SECONDS))
                    "Y"
                }
            }
        }
        try {
            assertTrue(encoded.await(10, TimeUnit.SECONDS))
            check(ProcessWriteGate.begin())
            try {
                db.sessionDao().deleteSessionRow("B1")
                db.sessionDao().insert(original.copy(inputDraft = "new-library"))
            } finally {
                ProcessWriteGate.end()
            }
        } finally {
            release.countDown()
        }
        val outcome = result.await()
        assertEquals("new-library", db.sessionDao().getById("B1")?.inputDraft)
        assertTrue(outcome.isFailure)
    }

    @Test
    fun generationChangesAfterUpdateRollBackRoomTransaction() = runBlocking {
        val real = db.sessionDao()
        var updated = false
        val dao = object : SessionDao by real {
            override suspend fun updateInputDraft(id: String, draft: String) {
                real.updateInputDraft(id, draft)
                updated = true
                rotate()
            }
        }
        val result = runCatching { save(dao) }
        assertTrue(updated)
        assertEquals("X", real.getById("B1")?.inputDraft)
        assertTrue(result.isFailure)
    }

    @Test
    fun staleGenerationRejectedBeforeImages() = runBlocking {
        val generation = ProcessWriteGate.generation
        rotate()
        val result = runCatching { save(generation = generation) }
        assertTrue(root.listFiles().orEmpty().isEmpty())
        assertEquals("X", db.sessionDao().getById("B1")?.inputDraft)
        assertTrue(result.isFailure)
    }

    @Test
    fun lostScopeDuringImageEncodingCannotWriteDraft() = runBlocking {
        var active = true
        val result = runCatching { save(current = { active }) { active = false; "Y" } }
        assertFalse(active)
        assertEquals("X", db.sessionDao().getById("B1")?.inputDraft)
        assertTrue(result.isFailure)
    }

    @Test
    fun revokedOwnerCannotStartImageWrite() = runBlocking {
        db.assistantDao().upsert(AssistantEntity("B", "test", enabled = false))
        val result = runCatching { save() }
        assertTrue(root.listFiles().orEmpty().isEmpty())
        assertEquals("X", db.sessionDao().getById("B1")?.inputDraft)
        assertTrue(result.isFailure)
    }

    @Test
    fun rotationWhilePublishingImageLeavesReplacementBytesUntouched() = runBlocking {
        val owner = "draft-controlled"
        val other = ByteArray(1300) { 42 }
        val controlled = MessageImageStore(root)
        val originalRef = controlled.toPersistable(owner, listOf(image)).single()
        val path = File(originalRef.removePrefix("file://"))
        check(path.delete())
        val generation = ProcessWriteGate.generation
        var switched = false
        val result = runCatching {
            controlled.toPersistable(owner, listOf(image)) {
                if (!switched && root.listFiles().orEmpty().any { it.name.endsWith(".tmp") }) {
                    switched = true
                    rotate()
                    path.writeBytes(other)
                }
                check(ProcessWriteGate.generation == generation)
            }
        }
        assertTrue(switched)
        assertTrue(result.isFailure)
        assertTrue(path.readBytes().contentEquals(other))
        assertEquals("X", db.sessionDao().getById("B1")?.inputDraft)
    }

    @Test
    fun storageFailureThenExplicitRetryKeepsOtherSession() = runBlocking {
        db.sessionDao().insert(SessionEntity("T", "other", 2, 2, inputDraft = "external"))
        val real = db.sessionDao()
        val failOnce = object : SessionDao by real {
            override suspend fun updateInputDraft(id: String, draft: String) {
                real.updateInputDraft(id, draft)
                throw java.io.IOException("synthetic write failure")
            }
        }
        assertTrue(runCatching { save(failOnce) }.isFailure)
        assertEquals("X", real.getById("B1")?.inputDraft)
        save { "Y2" }
        assertEquals("Y2", real.getById("B1")?.inputDraft)
        assertEquals("external", real.getById("T")?.inputDraft)
    }

    @Test
    fun ownershipChangesBeforeTransactionCannotReplaceNewDraft() = runBlocking {
        val real = db.sessionDao()
        val ready = CountDownLatch(1)
        val release = CountDownLatch(1)
        val write = async(Dispatchers.Default) {
            runCatching {
                save {
                    ready.countDown()
                    check(release.await(10, TimeUnit.SECONDS))
                    "Y"
                }
            }
        }
        try {
            assertTrue(ready.await(10, TimeUnit.SECONDS))
            real.update(original.copy(assistantId = "other", inputDraft = "other-draft"))
        } finally {
            release.countDown()
        }
        assertTrue(write.await().isFailure)
        assertEquals("other-draft", real.getById("B1")?.inputDraft)
    }
}
