package io.zer0.memory.runtime

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.zer0.memory.ai.MemoryLinkEntity
import io.zer0.memory.fact.FactDbProvider
import io.zer0.memory.fact.FactEntity
import io.zer0.memory.fact.FactRevisionEntity
import io.zer0.memory.fact.FactStore
import io.zer0.memory.pin.PinnedMemoryStore
import io.zer0.memory.ticker.MemoryConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class MemoryRepairTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val provider = FactDbProvider(app)
    private val root = File(app.cacheDir, "pins")
    private val json = File(root, "pinned-memory.json")
    private val md = File(root, "pinned.md")
    private val obstacle = File(root, "pinned.md.tmp")
    private val key = MemoryScopeKey("alpha", "alpha", "work")
    private val other = MemoryScopeKey("default", "main", "work")
    private val cases get() = DefaultMemoryUseCases(provider::getFactStore, PinnedMemoryStore(root))
    private val store get() = provider.getFactStore(key.assistantId)
    private fun auth(owner: MemoryScopeKey = key) = provider.captureMemorySources(owner.assistantId, owner.spaceId, true)

    @After
    fun close() = provider.releaseAll()

    private suspend fun insert(content: String): Long = store.db.factDao().insert(
        FactEntity(fact = content, scope = key.scope, spaceId = key.spaceId, createdAt = Instant.now().toString()),
    )

    @Test
    fun readOnly() = runBlocking {
        for (owner in listOf(key, other)) {
            val source = provider.getFactStore(owner.assistantId)
            val dao = source.db.factDao()
            val now = Instant.now().toString()
            val row = FactEntity(
                fact = "violet",
                tags = """["violet"]""",
                scope = owner.scope,
                spaceId = owner.spaceId,
                createdAt = now,
                suppressedAt = now,
                hitCount = 7,
                score = 1f,
            )
            val hidden = dao.insert(row)
            val expired = dao.insert(row.copy(fact = "expired", expiresAt = "2000-01-01T00:00:00Z"))
            val active = dao.insert(row.copy(fact = "visible", suppressedAt = null))
            source.db.factRevisionDao().insert(
                FactRevisionEntity(factId = expired, oldContent = "old", newContent = "next", changedAt = now, reason = "update"),
            )
            source.db.memoryLinkDao().insert(
                MemoryLinkEntity(
                    sourceFactId = hidden,
                    targetFactId = expired,
                    sourceTitle = "a",
                    targetTitle = "b",
                    scope = owner.scope,
                    spaceId = owner.spaceId,
                    createdAt = now,
                ),
            )
            val before = dao.getByScopeAndSpace(owner.scope, owner.spaceId)
            val request = MemorySearchRequest(owner, "violet", includeSuppressed = true)
            assertTrue(cases.search(request) is MemorySearchResult.Found)
            assertTrue(cases.search(request.copy(tags = listOf("violet"))) is MemorySearchResult.Found)
            assertEquals(MemorySearchResult.Empty, cases.search(request.copy(query = "expired")))
            assertEquals(MemorySearchResult.Empty, cases.search(request.copy(includeSuppressed = false)))
            assertEquals(hidden, source.searchFullTextTwoStage("violet").single().id)
            assertEquals(listOf(hidden, active), source.searchByTags(listOf("violet")).map { it.id }.sorted())
            assertEquals(active, source.searchRelevantFacts("visible", owner.scope, owner.spaceId, recordUsage = false).single().id)
            val ops = cases.factTools(owner, auth(owner))
            assertEquals(2, ops.stats().current)
            assertEquals(2, ops.list().size)
            assertEquals("missing", runCatching { ops.detail(expired) }.exceptionOrNull()?.message)
            assertEquals(before, dao.getByScopeAndSpace(owner.scope, owner.spaceId))
            provider.release(owner.assistantId)
            val reopened = provider.getFactStore(owner.assistantId)
            assertEquals(before, reopened.db.factDao().getByScopeAndSpace(owner.scope, owner.spaceId))
            assertEquals(0, reopened.db.factDao().countFts())
            assertEquals(1, reopened.db.memoryLinkDao().countBySpaceAndScope(owner.spaceId, owner.scope))
            assertEquals(1, reopened.db.factRevisionDao().count())
            reopened.searchRelevantFacts("visible", owner.scope, owner.spaceId)
            assertEquals(8, reopened.getById(active)?.hitCount)
            reopened.applyDecay(MemoryConfig(), scope = owner.scope, spaceId = owner.spaceId)
            assertEquals(null, reopened.db.factDao().getById(expired))
            assertEquals(0, reopened.db.factRevisionDao().count())
            assertEquals(0, reopened.db.memoryLinkDao().countBySpaceAndScope(owner.spaceId, owner.scope))
        }
    }

    @Test
    fun restored() = runBlocking {
        val id = insert("original")
        val ops = cases.factTools(key, auth())
        val old = ops.detail(id)
        val edited = ops.revise(id, old.version, "different")
        val changed = ops.restore(id, edited.version, ops.history(id).single().id)
        val history = ops.history(id)
        val current = SaveMemoryRequest(key, FactStore.Fact(fact = "original", sessionId = "s", source = "user_explicit"), auth())
        assertEquals(SaveMemoryResult.Saved(id), cases.save(current))
        assertEquals(changed, ops.detail(id))
        assertEquals(history, ops.history(id))
        assertTrue(cases.save(current.copy(fact = current.fact.copy(fact = "different"))) is SaveMemoryResult.Rejected)
        assertEquals("stale", runCatching { ops.delete(id, old.version) }.exceptionOrNull()?.message)
        provider.release(key.assistantId)
        assertEquals("original", store.getById(id)?.fact)
        assertEquals(listOf("different"), store.getTombstones(key.scope, key.spaceId))
        assertEquals(1, store.size())
    }

    @Test
    fun gap() = runBlocking {
        val id = insert("old")
        val active = auth()
        val observer = auth()
        val elsewhere = auth(key.copy(spaceId = "home"))
        val shared = auth(other)
        val blocked = LinkedBlockingQueue<Runnable>()
        val paused = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                blocked.put(block)
            }
        }
        val owner = cases
        val ops = owner.factTools(key, active)
        val old = ops.detail(id)
        val job = async(paused) { ops.revise(id, old.version, "corrected") }
        fun delivery() = checkNotNull(blocked.poll(8, TimeUnit.SECONDS))
        delivery().run()
        val resume = delivery()
        try {
            assertEquals("corrected", store.getById(id)?.fact)
            assertFalse(observer())
            assertTrue(active() && elsewhere() && shared())
            val request = SaveMemoryRequest(key, FactStore.Fact(fact = "stale"), observer)
            assertTrue(withTimeout(5000) { owner.save(request) } is SaveMemoryResult.Rejected)
        } finally {
            resume.run()
            while (!job.isCompleted) delivery().run()
        }
        val changed = job.await()
        assertEquals("updated", ops.revise(id, changed.version, "updated").fact.fact)
        provider.release("alpha")
        assertEquals("updated", store.getById(id)?.fact)
        assertEquals(1, store.size())
    }

    @Test
    fun denied() = runBlocking {
        val id = insert("old")
        val owner = cases
        val active = auth()
        val ops = owner.factTools(key, active)
        val old = ops.detail(id)
        var allowed = true
        val lock = owner.lockFor(key)
        lock.lock()
        val waiting = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching {
                withMemoryExecutionGuard({ allowed }) { ops.revise(id, old.version, "no") }
            }.exceptionOrNull()
        }
        allowed = false
        lock.unlock()
        assertEquals("denied", waiting.await()?.message)
        allowed = true
        val denied = runCatching {
            withMemoryExecutionGuard({ allowed }) {
                store.runAuthorizedMutation(active) {
                    check(store.correctFact(id, key, "old", "refused"))
                    allowed = false
                    true
                }
            }
        }
        assertEquals("denied", denied.exceptionOrNull()?.message)
        assertEquals(old, ops.detail(id))
        val cancelled = runCatching {
            store.runAuthorizedMutation(active) {
                store.runAuthorizedMutation(active) { store.correctFact(id, key, "old", "cancelled") }
                throw CancellationException("cancel")
            }
        }
        assertTrue(cancelled.exceptionOrNull() is CancellationException)
        assertTrue(active())
        assertEquals(0L, store.scopedMutationVersion(key.scope, key.spaceId))
        assertEquals(old, ops.detail(id))
        val committed = store.runAuthorizedMutation(active) {
            store.runAuthorizedMutation(active) { store.correctFact(id, key, "old", "accepted") }
        }
        assertEquals(true, committed)
        assertEquals(1L, store.scopedMutationVersion(key.scope, key.spaceId))
        assertTrue(active())
        assertEquals("accepted", ops.detail(id).fact.fact)
    }

    @Test
    fun revokedAfterCommit() = runBlocking {
        val id = insert("before")
        val active = auth()
        val observer = auth()
        val version = store.scopedMutationVersion(key.scope, key.spaceId)
        val ops = cases.factTools(key, active)
        val old = ops.detail(id)
        val result = runCatching {
            withMemoryExecutionGuard({ store.scopedMutationVersion(key.scope, key.spaceId) == version }) {
                ops.revise(id, old.version, "committed")
            }
        }
        assertEquals("denied", result.exceptionOrNull()?.message)
        assertFalse(observer())
        provider.release(key.assistantId)
        assertEquals("committed", store.getById(id)?.fact)
        assertEquals(1, store.size())
    }

    @Test
    fun pinInterleaving() = runBlocking {
        val pin = cases.pin(PinMemoryRequest(other, "other", auth(other)))
        check(pin is PinMemoryResult.Pinned)
        val original = md.readText()
        var edited = false
        val request = PinMemoryRequest(key, "target") {
            if (!edited && jsonRows().any { it.content == "target" }) {
                md.appendText("outside edit\n")
                edited = true
            }
            true
        }
        assertTrue(cases.pin(request) is PinMemoryResult.Rejected)
        assertEquals(original + "outside edit\n", md.readText())
        assertTrue(cases.pin(request) is PinMemoryResult.Pinned)
        assertTrue(md.readText().contains("outside edit"))
        assertEquals(2, jsonRows().size)
        assertEquals(pin.id, PinnedMemoryStore(root).getForScope(other, false, true).single().id)
    }

    private fun jsonRows() = Json.decodeFromString<List<PinnedMemoryStore.PinnedEntry>>(json.readText())

    @Test
    fun retryPin() = runBlocking {
        val keep = cases.pin(PinMemoryRequest(other, "other", auth(other)))
        check(keep is PinMemoryResult.Pinned)
        val request = PinMemoryRequest(key, "violet", auth())
        check(obstacle.mkdir())
        assertTrue(runCatching { cases.pin(request) }.exceptionOrNull() is IOException)
        val id = jsonRows().single { it.content == "violet" }.id
        assertTrue(cases.pin(request) is PinMemoryResult.Rejected)
        assertFalse(md.readText().contains(id))
        md.appendText("custom line\n")
        check(obstacle.delete())
        assertEquals(PinMemoryResult.Pinned(id), cases.pin(request))
        val valid = md.readText()
        val snapshot = json.readText()
        assertTrue(valid.contains(id) && valid.contains("custom line") && valid.contains(keep.id))
        assertEquals(PinMemoryResult.Pinned(id), cases.pin(request))
        assertEquals(valid, md.readText())
        assertEquals(snapshot, json.readText())
        val changed = valid.replace("- violet", "- external change")
        md.writeText(changed)
        assertTrue(cases.pin(request) is PinMemoryResult.Rejected)
        assertEquals(UnpinMemoryResult.Missing, cases.unpin(UnpinMemoryRequest(key, id, null, auth())))
        assertEquals(changed, md.readText())
        assertEquals(snapshot, json.readText())
    }

    @Test
    fun retryUnpin() = runBlocking {
        val request = PinMemoryRequest(key, "remove", auth())
        val pin = cases.pin(request)
        check(pin is PinMemoryResult.Pinned)
        val otherPin = cases.pin(PinMemoryRequest(other, "other", auth(other)))
        check(otherPin is PinMemoryResult.Pinned)
        assertNotEquals(otherPin.id, pin.id)
        val remove = UnpinMemoryRequest(key, pin.id, null, auth())
        check(obstacle.mkdir())
        assertTrue(runCatching { cases.unpin(remove) }.exceptionOrNull() is IOException)
        assertEquals(otherPin.id, jsonRows().single().id)
        assertEquals(UnpinMemoryResult.Missing, cases.unpin(remove))
        check(obstacle.delete())
        md.appendText("preserved\n")
        assertEquals(UnpinMemoryResult.Missing, cases.unpin(remove.copy(isAuthorized = { false })))
        assertTrue(md.readText().contains(pin.id))
        assertEquals(UnpinMemoryResult.Removed, cases.unpin(remove))
        val actual = md.readText()
        assertTrue(actual.contains(otherPin.id) && actual.contains("preserved"))
        assertFalse(actual.contains(pin.id))
        assertEquals(UnpinMemoryResult.Missing, cases.unpin(remove))
        assertTrue(PinnedMemoryStore(root).getForScope(key, false, true).isEmpty())
        assertEquals(otherPin.id, jsonRows().single().id)
    }
}
