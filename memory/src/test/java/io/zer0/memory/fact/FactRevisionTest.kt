package io.zer0.memory.fact

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.memory.runtime.MemoryScopeKey
import java.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * v13 (T4-1): 事实修订历史测试。
 *  - 关键记忆(importance≥1)update 记录修订
 *  - 合并记录修订(被合并方原文可追溯)
 *  - 普通事实(importance=0)不记录
 *  - 回滚恢复旧值
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class FactRevisionTest {

    private lateinit var db: FactDb
    private lateinit var dao: FactDao
    private lateinit var revisionDao: FactRevisionDao
    private lateinit var store: FactStore

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        db = Room.inMemoryDatabaseBuilder(context, FactDb::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.factDao()
        revisionDao = db.factRevisionDao()
        store = FactStore(dao, db, revisionDao = revisionDao)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `update of important fact records revision`() = runTest {
        val id = store.add(FactStore.Fact(fact = "下周三交论文初稿", importance = 1, entityKey = "学业"))
        store.update(id, "下周五交论文初稿")

        val revisions = store.getRevisions(id)
        assertEquals("重要事实更新应记录修订", 1, revisions.size)
        assertEquals("旧值应保留", "下周三交论文初稿", revisions[0].oldContent)
        assertEquals("新值应记录", "下周五交论文初稿", revisions[0].newContent)
        assertTrue("reason 应为 update", revisions[0].reason.contains("update"))
    }

    @Test
    fun `merge records revision with merged wording`() = runTest {
        val id1 = store.add(FactStore.Fact(fact = "张三喜欢摄影", entityKey = "张三"))
        store.add(FactStore.Fact(fact = "张三老师喜欢摄影", entityKey = "张三"))

        val revisions = store.getRevisions(id1)
        assertTrue("合并应记录修订", revisions.isNotEmpty())
        assertTrue("reason 应为 merge", revisions[0].reason.contains("merge"))
    }

    @Test
    fun `ordinary fact update does not record revision`() = runTest {
        // 无重要关键词、无实体键的普通事实
        val id = store.add(FactStore.Fact(fact = "用户养了一只猫"))
        store.update(id, "用户养了一只橘猫")

        assertEquals("普通事实不记录修订", 0, store.getRevisions(id).size)
    }

    @Test
    fun `revert restores old content`() = runTest {
        val id = store.add(FactStore.Fact(fact = "下周三交论文初稿", importance = 1, entityKey = "学业"))
        store.update(id, "下周五交论文初稿")
        val revisions = store.getRevisions(id)
        assertTrue("应有修订", revisions.isNotEmpty())

        val reverted = store.revertToRevision(id, revisions[0].id)
        assertTrue("回滚应成功", reverted)
        assertEquals("内容恢复旧值", "下周三交论文初稿", store.getById(id)!!.fact)
    }

    @Test
    fun `manual corrections are scoped and searchable and older text cannot return from compiled memory`() = runTest {
        val owner = MemoryScopeKey("default", "main", "default")
        val old = "Meeting starts at eleven tomorrow"
        val first = "Meeting starts at fourteen tomorrow"
        val second = "Meeting starts at eighteen tomorrow"
        val id = store.add(FactStore.Fact(fact = old))
        assertFalse(store.correctFact(id, owner.copy(assistantId = "other"), old, first))
        assertFalse(store.correctFact(id, owner.copy(spaceId = "other"), old, first))
        assertTrue(store.correctFact(id, owner, old, first))
        assertFalse(store.correctFact(id, owner, old, second))
        val firstRevision = checkNotNull(store.inspectFact(id, owner)).revisions.single()
        assertTrue(store.correctFact(id, owner, first, second))
        val inspection = checkNotNull(store.inspectFact(id, owner))
        assertEquals("user_corrected", inspection.fact.source)
        assertEquals(listOf(second), store.searchFullTextScoped("eighteen", "main", "default").map { it.fact })
        assertTrue(store.searchFullTextScoped("fourteen", "main", "default").isEmpty())
        assertEquals(setOf(old, first), store.getTombstones("main", "default").toSet())
        assertEquals(listOf<String>(), store.getTombstones("main", "other"))
        assertEquals(first, inspection.recordedVersionAt(Instant.parse(firstRevision.changedAt))?.content)
        assertNull(inspection.recordedVersionAt(Instant.parse(firstRevision.changedAt).minusNanos(1)))

        assertTrue(store.restoreFact(id, owner, second, firstRevision.id))
        assertEquals(old, store.getById(id)?.fact)
        assertEquals(setOf(first, second), store.getTombstones("main", "default").toSet())
        assertTrue(store.delete(id, owner.assistantId, owner.scope, owner.spaceId))
        assertNull(store.inspectFact(id, owner))
        assertEquals(0, revisionDao.count())
        assertEquals(setOf(old, first, second), store.getTombstones("main", "default").toSet())
    }

    @Test
    fun `relationships never disclose facts from another space or assistant database`() = runTest {
        val owner = MemoryScopeKey("default", "main", "default")
        val now = Instant.now().toString()
        val base = dao.insert(FactEntity(fact = "Previous address", createdAt = now))
        val newer = dao.insert(FactEntity(fact = "Current address", createdAt = now, supersedesId = base))
        dao.insert(FactEntity(fact = "Different space", createdAt = now, spaceId = "other", supersedesId = base))
        val snapshot = checkNotNull(store.inspectFact(base, owner))
        assertEquals(listOf(FactRelationship(FactRelationship.Kind.REPLACED_BY, newer, "Current address")), snapshot.relationships)
        assertNull(store.inspectFact(base, owner.copy(assistantId = "other")))
    }

    @Test
    fun `backup remaps decisions and preserves rejection after the selected row is missing`() = runTest {
        val now = Instant.now().toString()
        store.add(FactStore.Fact(fact = "Previous installation"))
        val rows = listOf(
            FactEntity(id = 90, fact = "Kept answer violet", createdAt = now, projectionId = "old-generation"),
            FactEntity(id = 71, fact = "Rejected answer amber", createdAt = now, resolvedById = 90),
            FactEntity(id = 22, fact = "Rejected answer ochre", createdAt = now, resolvedById = 11),
            FactEntity(id = 11, fact = "Other-space answer", createdAt = now, spaceId = "other"),
        )
        db.replaceFactsFromBackup(rows)
        val restored = dao.getByScopeAndSpace("main", "default")
        val kept = restored.single { it.fact == rows.first().fact }
        assertNull(kept.projectionId)
        assertEquals(kept.id, restored.single { it.fact == rows[1].fact }.resolvedById)
        assertEquals(0L, restored.single { it.fact == rows[2].fact }.resolvedById)
        assertEquals(listOf(kept.id), store.getByScopeAndSpace("main", "default", includeSuppressed = false).map { it.id })
        assertEquals(listOf(kept.id), store.searchFullTextScoped("violet", "main", "default").map { it.id })
    }
}
