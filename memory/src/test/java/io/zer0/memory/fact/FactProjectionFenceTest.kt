package io.zer0.memory.fact

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.memory.runtime.MemoryScopeKey
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * staged generation 发布围栏测试。
 *
 * 保证旧 summary revision 不能覆盖新 revision，同一 generation 重复 publish 幂等。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class FactProjectionFenceTest {
    private val db: FactDb by lazy {
        Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), FactDb::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `publish rejects stale generation after newer active revision exists`() = runTest {
        val store = FactStore(db.factDao(), db)
        store.stageSessionFacts(
            generationId = "g-old",
            sessionId = "s",
            sourceRevision = 1,
            facts = listOf(FactStore.Fact(fact = "旧事实")),
            scope = "main",
            spaceId = "default",
        )
        val first = store.publishSessionFacts("g-old", "s", 1)
        assertTrue("expected Published but got $first", first is ProjectionPublishResult.Published)

        store.stageSessionFacts(
            generationId = "g-new",
            sessionId = "s",
            sourceRevision = 2,
            facts = listOf(FactStore.Fact(fact = "新事实")),
            scope = "main",
            spaceId = "default",
        )
        val second = store.publishSessionFacts("g-new", "s", 2)
        assertTrue(second is ProjectionPublishResult.Published)

        val stale = store.publishSessionFacts("g-old", "s", 1)
        assertTrue(stale is ProjectionPublishResult.Superseded)
        assertEquals(2L, (stale as ProjectionPublishResult.Superseded).currentRevision)
    }

    @Test
    fun `publish same generation twice is idempotent`() = runTest {
        val store = FactStore(db.factDao(), db)
        store.stageSessionFacts(
            generationId = "g",
            sessionId = "s",
            sourceRevision = 1,
            facts = listOf(FactStore.Fact(fact = "事实")),
            scope = "main",
            spaceId = "default",
        )
        val first = store.publishSessionFacts("g", "s", 1)
        val second = store.publishSessionFacts("g", "s", 1)
        assertTrue("expected Published but got $first", first is ProjectionPublishResult.Published)
        assertTrue("expected Published but got $second", second is ProjectionPublishResult.Published)
    }

    @Test
    fun `a later extraction cannot publish staged old text over a correction`() = runTest {
        val store = FactStore(db.factDao(), db)
        val owner = MemoryScopeKey("default", "main", "default")
        val old = "Basket label amber"
        val corrected = "Basket label violet"
        val earlier = "Warehouse closes Monday"
        val later = "Warehouse closes Tuesday"
        val facts = listOf(FactStore.Fact(fact = old), FactStore.Fact(fact = earlier))
        store.stageSessionFacts("g1", "session", 1, facts, owner.scope, owner.spaceId)
        assertTrue(store.getBySession("session").isEmpty())
        assertEquals(ProjectionPublishResult.Published("g1", 1, 2), store.publishSessionFacts("g1", "session", 1))
        val row = store.getBySession("session").single { it.fact == old }

        store.stageSessionFacts("g2", "session", 2, listOf(facts.first(), FactStore.Fact(fact = later)), owner.scope, owner.spaceId)
        assertTrue(store.correctFact(row.id, owner, old, corrected))
        assertTrue(store.searchFullTextScoped("Tuesday", owner.scope, owner.spaceId).isEmpty())
        assertEquals(ProjectionPublishResult.Published("g2", 2, 1), store.publishSessionFacts("g2", "session", 2))
        assertEquals(setOf(corrected, later), store.getBySession("session").map { it.fact }.toSet())
        assertEquals(corrected, store.getById(row.id)?.fact)
        assertTrue(store.searchFullTextScoped("amber", owner.scope, owner.spaceId).isEmpty())
        assertTrue(store.searchFullTextScoped("Monday", owner.scope, owner.spaceId).isEmpty())
        assertEquals(0, store.addBatch(listOf(facts.first().copy(sessionId = "session")), owner.scope, owner.spaceId))
        assertEquals(0L, store.add(facts.first().copy(sessionId = "session"), owner.scope, owner.spaceId))
        assertEquals(false, store.applyFieldUpdates(row.id, owner.scope, owner.spaceId, old, null, null, null))
        val laterId = store.getBySession("session").single { it.fact == later }.id
        assertEquals(-1, store.mergeIntoKeeper(laterId, "Consolidated schedule", listOf(row.id), owner.scope, owner.spaceId))

        store.orphanProjection("g1")
        store.reconcileOrphanedProjections()
        assertEquals(setOf(corrected, later), store.getBySession("session").map { it.fact }.toSet())
    }

    @Test
    fun `deleting a session invalidates a stage even without an existing visible fact`() = runTest {
        val store = FactStore(db.factDao(), db)
        store.stageSessionFacts("pending", "discarded", 1, listOf(FactStore.Fact(fact = "hidden")), "main", "default")
        assertEquals(0, store.deleteBySession("discarded"))
        assertEquals(ProjectionPublishResult.Missing("pending"), store.publishSessionFacts("pending", "discarded", 1))
        assertTrue(store.getBySession("discarded").isEmpty())
    }
}
