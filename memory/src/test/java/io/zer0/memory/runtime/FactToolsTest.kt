package io.zer0.memory.runtime

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.common.ProcessWriteGate
import io.zer0.memory.fact.FactDbProvider
import io.zer0.memory.fact.FactEntity
import io.zer0.memory.fact.FactRevisionEntity
import io.zer0.memory.fact.FactStore
import io.zer0.memory.pin.PinnedMemoryStore
import io.zer0.memory.summary.MemoryDb
import io.zer0.memory.summary.ScopedCompiledSectionEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class FactToolsTest {
    private lateinit var db: MemoryDb
    private lateinit var provider: FactDbProvider
    private lateinit var cases: MemoryUseCases
    private val key = MemoryScopeKey("alpha", "alpha", "work")
    private val store get() = provider.getFactStore(key.assistantId)

    @Before
    fun setup() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        provider = FactDbProvider(app)
        db = Room.inMemoryDatabaseBuilder(app, MemoryDb::class.java).allowMainThreadQueries().build()
        cases = DefaultMemoryUseCases(provider::getFactStore, PinnedMemoryStore(File(app.cacheDir, "pins")), db)
    }

    @After
    fun close() {
        db.close()
        provider.releaseAll()
    }

    private fun authorization(owner: MemoryScopeKey = key): () -> Boolean {
        val ticket = checkNotNull(ConversationMemoryAuthorization.capture(owner.assistantId, "session"))
        val sources = provider.captureMemorySources(owner.assistantId, owner.spaceId, true)
        return { ticket.isCurrent() && sources() }
    }

    private suspend fun insert(content: String, space: String = key.spaceId): Long = store.db.factDao().insert(
        FactEntity(
            fact = content,
            createdAt = Instant.now().toString(),
            scope = key.scope,
            spaceId = space,
            evidenceQuote = "synthetic",
            evidenceMessageId = "evidence",
        ),
    )

    private suspend fun rejected(code: String, action: suspend () -> Unit) {
        try {
            action()
            error("Expected refusal")
        } catch (failure: FactToolException) {
            assertEquals(code, failure.code)
        }
    }

    @Test
    fun ownCommit() = runBlocking {
        for (owner in listOf(MemoryScopeKey("default", "main", "work"), key)) {
            val active = authorization(owner)
            val observer = authorization(owner)
            val source = provider.getFactStore(owner.assistantId)
            val id = source.add(FactStore.Fact(fact = "synthetic blue"), owner.scope, owner.spaceId)
            assertEquals(DeleteMemoryResult.Deleted(id), cases.delete(DeleteMemoryRequest(owner, id, active)))
            assertTrue(active())
            assertFalse(observer())
            assertTrue(cases.save(SaveMemoryRequest(owner, FactStore.Fact(fact = "new red"), active)) is SaveMemoryResult.Saved)
            provider.release(owner.assistantId)
            assertFalse(active())
            val reopened = provider.getFactStore(owner.assistantId)
            assertNull(reopened.getById(id))
            assertEquals(listOf("synthetic blue"), reopened.getTombstones(owner.scope, owner.spaceId))
            assertEquals("new red", reopened.getByScopeAndSpace(owner.scope, owner.spaceId).single().fact)
        }
    }

    @Test
    fun explicit() = runBlocking {
        val active = authorization()
        suspend fun save(text: String) = cases.save(
            SaveMemoryRequest(key, FactStore.Fact(fact = text, sessionId = "session", source = "user_explicit"), active),
        )
        val first = "A very similar fact at work red"
        val second = "A very similar fact at work blue"
        val saved = save(first)
        assertTrue(saved is SaveMemoryResult.Saved)
        assertEquals(saved, save(first))
        assertNotEquals(saved, save(second))
        assertEquals(listOf(first, second), cases.factTools(key, active).list().map { it.fact.fact })
        insert(first)
        assertTrue(save(first) is SaveMemoryResult.Rejected)
        assertEquals(3, cases.factTools(key, active).stats().current)
    }

    @Test
    fun correction() = runBlocking {
        val id = insert("first")
        val ops = cases.factTools(key, authorization())
        val start = ops.detail(id)
        val next = ops.revise(id, start.version, "second")
        assertEquals("evidence", next.fact.evidenceMessageId)
        val change = ops.history(id).single()
        assertEquals("first", change.oldContent)
        val restored = ops.restore(id, next.version, change.id)
        assertEquals("first", restored.fact.fact)
        assertNotEquals(start.version, restored.version)
        rejected("stale") { ops.revise(id, start.version, "stale") }
        rejected("missing") { ops.restore(id, restored.version, change.id + 10) }
        assertEquals("first", ops.detail(id).fact.fact)
        assertEquals(2, ops.history(id).size)
        provider.release(key.assistantId)
        val fresh = cases.factTools(key, authorization())
        assertEquals("first", fresh.detail(id).fact.fact)
        rejected("stale") { fresh.delete(id, restored.version) }
        assertTrue(fresh.delete(id, fresh.detail(id).version))
        assertTrue(store.db.factRevisionDao().getByFactId(id).isEmpty())
        assertEquals(setOf("first", "second"), store.getTombstones("alpha", "work").toSet())
    }

    @Test
    fun historyAndScope() = runBlocking {
        val id = insert("same name")
        val second = insert("same name")
        val hidden = insert("private", "home")
        val main = MemoryScopeKey("default", "main", "work")
        val mainId = provider.getFactStore("default").add(FactStore.Fact(fact = "other"), "main", "work")
        assertEquals(mainId, id)
        val ops = cases.factTools(key, authorization())
        assertEquals(listOf(id, second), ops.candidates().single().ids)
        assertEquals(id, ops.list(0, 1).single().fact.id)
        assertEquals(second, ops.list(1, 1).single().fact.id)
        assertEquals(2, ops.stats().current)
        rejected("missing") { ops.history(hidden) }
        rejected("missing") { ops.detail(hidden) }
        rejected("denied") { cases.factTools(key.copy(scope = "main"), authorization()) }
        rejected("denied") { cases.factTools(main, authorization()).detail(mainId) }
        rejected("denied") { cases.factTools(key.copy(spaceId = "home"), authorization()).detail(hidden) }
        val other = cases.factTools(main, authorization(main)).detail(mainId)
        rejected("stale") { ops.delete(id, other.version) }
        repeat(105) {
            store.db.factRevisionDao().insert(
                FactRevisionEntity(factId = id, oldContent = "v$it", newContent = "next", reason = "update", changedAt = "t"),
            )
        }
        val last = ops.history(id, offset = 100)
        assertEquals(5, last.size)
        assertEquals(last.last(), ops.revision(id, last.last().id))
        rejected("missing") { ops.revision(second, last.last().id) }
        assertEquals("v0", ops.restore(id, ops.detail(id).version, last.last().id).fact.fact)
    }

    @Test
    fun concurrentRevocation() = runBlocking {
        val id = insert("original")
        val entered = CountDownLatch(1)
        val revoked = CountDownLatch(1)
        val active = authorization()
        val observer = authorization()
        val write = async(Dispatchers.IO) {
            store.runAuthorizedMutation(active) {
                check(store.correctFact(id, key, "original", "replacement"))
                entered.countDown()
                check(revoked.await(10, TimeUnit.SECONDS))
                true
            }
        }
        assertTrue(entered.await(10, TimeUnit.SECONDS))
        ConversationMemoryAuthorization.changeSession("session") { Unit }
        revoked.countDown()
        assertNull(write.await())
        assertFalse(observer())
        assertEquals(0L, store.scopedMutationVersion("alpha", "work"))
        provider.release("alpha")
        assertEquals("original", store.getById(id)?.fact)
        assertTrue(store.getTombstones("alpha", "work").isEmpty())
        assertTrue(store.db.factRevisionDao().getByFactId(id).isEmpty())
    }

    @Test
    fun externalChanges() = runBlocking {
        val id = insert("first")
        val main = provider.getFactStore("default")
        val globalId = main.add(FactStore.Fact(fact = "other"), "main", "work")
        val ops = cases.factTools(key, authorization())
        val old = ops.detail(id)
        assertTrue(main.delete(globalId))
        rejected("denied") { ops.revise(id, old.version, "changed") }
        val fresh = cases.factTools(key, authorization())
        assertTrue(ProcessWriteGate.begin())
        ProcessWriteGate.end()
        rejected("denied") { fresh.detail(id) }
        rejected("stale") { cases.factTools(key, authorization()).delete(id, old.version) }
        val current = cases.factTools(key, authorization())
        ConversationMemoryAuthorization.changeAssistant("alpha") { Unit }
        rejected("denied") { current.detail(id) }
        val switched = cases.factTools(key, authorization())
        ConversationMemoryAuthorization.changeGlobal { Unit }
        rejected("denied") { switched.detail(id) }
        assertEquals("first", store.getById(id)?.fact)
    }

    @Test
    fun mergeAndUndo() = runBlocking {
        val a = insert("blue")
        val b = insert("green")
        val c = insert("private", "home")
        val ops = cases.factTools(key, authorization())
        rejected("protected") { ops.previewMerge(listOf(a, c), "pair") }
        val ids = listOf(a, b)
        val plan = ops.previewMerge(ids, "pair")
        rejected("stale") { ops.merge(ids, "other", plan.version) }
        rejected("stale") { ops.merge(ids.reversed(), "pair", plan.version) }
        val result = ops.merge(ids, "pair", plan.version)
        assertEquals(result, ops.list().single())
        assertEquals(ids, store.getMergedChildren(result.fact.id).map { it.id })
        assertEquals("synthetic", ops.detail(a).fact.evidenceQuote)
        assertTrue(store.unmergeFacts(result.fact.id))
        rejected("denied") { ops.detail(a) }
        assertEquals(ids, cases.factTools(key, authorization()).list().map { it.fact.id })
    }

    @Test
    fun atomicBatch() = runBlocking {
        repeat(2) { insert("cyan") }
        repeat(2) { insert("magenta") }
        val active = authorization()
        val ops = cases.factTools(key, active)
        val before = ops.list()
        val preview = ops.previewOrganize()
        assertEquals(2, preview.groups.size)
        val sql = store.db.openHelper.writableDatabase
        sql.execSQL("CREATE TRIGGER fail_second BEFORE INSERT ON facts WHEN NEW.fact='magenta' BEGIN SELECT RAISE(ABORT, 'test'); END")
        try {
            ops.organize(preview.version)
            error("Injected storage failure expected")
        } catch (error: android.database.sqlite.SQLiteException) {
            assertTrue(error.message.orEmpty().contains("test"))
        } finally {
            sql.execSQL("DROP TRIGGER fail_second")
        }
        assertTrue(active())
        assertEquals(before, ops.list())
        val first = before.first().fact.id
        store.setPinned(first, true, key.scope, key.spaceId)
        rejected("stale") { ops.organize(preview.version) }
        assertEquals(1, ops.organize(ops.previewOrganize().version).size)
        assertEquals(3, ops.stats().current)
    }

    @Test
    fun cancelBatch() = runBlocking {
        val ids = listOf(insert("one"), insert("one"))
        val observer = authorization()
        try {
            store.runAuthorizedMutation(observer) {
                checkNotNull(store.mergeFacts(ids, "one", key.scope, key.spaceId))
                throw CancellationException("cancel")
            }
            error("Expected cancellation")
        } catch (expected: CancellationException) {
            assertEquals("cancel", expected.message)
        }
        assertTrue(observer())
        assertEquals(ids, cases.factTools(key, observer).list().map { it.fact.id })
    }

    @Test
    fun scopedPins() = runBlocking {
        val active = authorization()
        val elsewhere = key.copy(spaceId = "home")
        val first = cases.pin(PinMemoryRequest(key, "pin one", active))
        check(first is PinMemoryResult.Pinned)
        assertEquals(first, cases.pin(PinMemoryRequest(key, "pin one", active)))
        assertTrue(cases.pin(PinMemoryRequest(key, "pin one") { false }) is PinMemoryResult.Rejected)
        assertTrue(cases.pin(PinMemoryRequest(elsewhere, "pin one", active)) is PinMemoryResult.Rejected)
        assertTrue(cases.pin(PinMemoryRequest(elsewhere, "pin one", authorization(elsewhere))) is PinMemoryResult.Pinned)
        assertTrue(cases.pin(PinMemoryRequest(key, "pin two", active)) is PinMemoryResult.Pinned)
        assertEquals(UnpinMemoryResult.Missing, cases.unpin(UnpinMemoryRequest(key, null, "pin", active)))
        assertEquals(UnpinMemoryResult.Missing, cases.unpin(UnpinMemoryRequest(key, first.id, null) { false }))
        assertEquals(UnpinMemoryResult.Removed, cases.unpin(UnpinMemoryRequest(key, first.id.take(12), null, active)))
        val app = ApplicationProvider.getApplicationContext<Context>()
        val reopened = PinnedMemoryStore(File(app.cacheDir, "pins"))
        assertEquals("pin two", reopened.getForScope(key, false, true).single().content)
        assertEquals("pin one", reopened.getForScope(elsewhere, false, true).single().content)
    }

    @Test
    fun conflict() = runBlocking {
        val first = insert("first")
        val second = insert("second")
        val dao = store.db.factDao()
        dao.setConflict(first, "pending", second)
        dao.setConflict(second, "pending", first)
        val ops = cases.factTools(key, authorization())
        assertEquals(FactCandidate("conflict", listOf(first, second)), ops.candidates().single())
        assertEquals(1, ops.stats().conflicts)
        rejected("protected") { ops.previewMerge(listOf(first, second), "combined") }
        assertTrue(ops.previewOrganize().groups.isEmpty())
        assertEquals("pending", ops.detail(first).fact.conflictStatus)
    }

    @Test
    fun failedRevision() = runBlocking {
        val id = insert("original")
        val active = authorization()
        val ops = cases.factTools(key, active)
        val before = ops.detail(id)
        val sql = store.db.openHelper.writableDatabase
        sql.execSQL("CREATE TRIGGER fail_history BEFORE INSERT ON fact_revisions BEGIN SELECT RAISE(ABORT, 'revision'); END")
        try {
            ops.revise(id, before.version, "replacement")
            error("Expected revision insertion failure")
        } catch (error: android.database.sqlite.SQLiteException) {
            assertTrue(error.message.orEmpty().contains("revision"))
        } finally {
            sql.execSQL("DROP TRIGGER fail_history")
        }
        assertTrue(active())
        assertEquals(before, ops.detail(id))
        provider.release("alpha")
        assertEquals("original", store.getById(id)?.fact)
        assertTrue(store.db.factRevisionDao().getByFactId(id).isEmpty())
        assertTrue(store.getTombstones("alpha", "work").isEmpty())
    }

    @Test
    fun projection() = runBlocking {
        val id = insert("deleted")
        insert("kept")
        insert("hidden", "home")
        val ops = cases.factTools(key, authorization())
        val dao = db.scopedCompiledSectionDao()
        val stale = ScopedCompiledSectionEntity("facts", "alpha", "work", "deleted\norphan", updatedAt = Instant.now().toString())
        dao.upsert(stale)
        val old = ops.previewCompile()
        assertTrue(ops.delete(id, ops.detail(id).version))
        rejected("stale") { ops.compile(old) }
        assertEquals(stale, dao.get("facts", "alpha", "work"))
        assertEquals(1, ops.compile(ops.previewCompile()))
        assertEquals("kept", dao.get("facts", "alpha", "work")?.content)
        assertNull(dao.get("facts", "main", "work"))
        assertEquals("kept", ops.list().single().fact.fact)
        assertEquals(1, ops.compile(ops.previewCompile()))
    }
}
