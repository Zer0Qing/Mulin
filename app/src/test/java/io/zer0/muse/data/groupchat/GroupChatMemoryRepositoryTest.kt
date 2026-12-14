package io.zer0.muse.data.groupchat

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.memory.fact.FactDb
import io.zer0.memory.space.GroupSummarySpaceMerger
import io.zer0.memory.space.MemorySpaceMergeDeps
import io.zer0.memory.space.MemorySpaceRepository
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.ui.memory.GroupChatMemoryUiItem
import io.zer0.muse.ui.memory.GroupMemoryActions
import io.zer0.muse.ui.memory.MemoryUiState
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

/**
 * v1.0.72: 群聊记忆仓库测试。
 *
 * 覆盖 v1.0.72 新增能力(记忆中心"群聊"Tab 的数据层):
 *  - getAll: 全部群聊记忆查询(记忆中心展示)
 *  - deleteById: 单条删除(记忆中心单条删除)
 *  - deleteAll: 一键清空(记忆中心清空全部)
 *  - 原有 saveSummary / getByAssistant 回归(回复摘要写入 + prompt 注入读取)
 *
 * 用内存 Room 库,不依赖真实 DB 文件,CI 可稳定运行。
 *
 * 测试库复用生产 MuseDb 的 in-memory 实例，避免额外测试专用 Room 类触发 KSP 解析漂移。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class GroupChatMemoryRepositoryTest {

    private lateinit var db: MuseDb
    private lateinit var dao: GroupChatMemoryDao
    private lateinit var repo: GroupChatMemoryRepository

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.groupChatMemoryDao()
        repo = GroupChatMemoryRepository(dao)
    }

    @Test
    fun storageFailuresCannotBecomeSuccessfulOperations() = runBlocking {
        val broken = GroupChatMemoryRepository(object : GroupChatMemoryDao by dao {
            override suspend fun saveDistinctSummary(
                memory: GroupChatMemoryEntity,
                dedupWindowMs: Long,
                checkAuthorized: () -> Unit,
            ): GroupChatMemoryEntity = error("write")
            override suspend fun deleteById(id: String) = error("delete")
            override suspend fun deleteAll() = error("clear")
            override suspend fun getAll(): List<GroupChatMemoryEntity> = error("read")
        })
        val kept = repo.saveSummary("g", "a", "kept")
        assertTrue(broken.deleteById(kept.id).isError)
        assertTrue(broken.deleteAll().isError)
        assertTrue(runCatching { broken.getAll() }.isFailure)
        assertTrue(runCatching { broken.saveSummary("other", "a", "failed") }.isFailure)
        assertEquals(listOf(kept.id), repo.getAll().map { it.id })
    }

    @After
    fun teardown() {
        db.close()
    }

    @Test
    fun saveThenGetByAssistantReturnsRecent() = runBlocking {
        repo.saveSummary("chat1", "assistantA", "在群聊「测试群」中,助手A 回复:你好呀")
        repo.saveSummary("chat1", "assistantB", "在群聊「测试群」中,助手B 回复:我在")

        val forA = repo.getByAssistant("assistantA", limit = 10)
        assertEquals(1, forA.size)
        assertTrue(forA[0].summary.contains("助手A"))

        val forB = repo.getByAssistant("assistantB", limit = 10)
        assertEquals(1, forB.size)
    }

    @Test
    fun getAllReturnsAllMemoriesAcrossChatsAndAssistants() = runBlocking {
        repo.saveSummary("chat1", "assistantA", "摘要1")
        repo.saveSummary("chat1", "assistantB", "摘要2")
        repo.saveSummary("chat2", "assistantA", "摘要3")

        val all = repo.getAll()
        assertEquals(3, all.size)
        // 按时间降序:最新在前
        assertTrue(all[0].createdAt >= all[1].createdAt)
        assertTrue(all[1].createdAt >= all[2].createdAt)
    }

    @Test
    fun deleteByIdRemovesSingleMemory() = runBlocking {
        val m1 = repo.saveSummary("chat1", "assistantA", "要删除的摘要")
        repo.saveSummary("chat1", "assistantA", "保留的摘要")

        repo.deleteById(m1.id)

        val all = repo.getAll()
        assertEquals(1, all.size)
        assertEquals("保留的摘要", all[0].summary)
    }

    @Test
    fun publicationKeepsDifferentSummariesAndOnlyReusesAnExactMatchInScope() = runBlocking {
        val first = repo.saveSummary("g", "a", "topic one", spaceId = "work")
        val second = repo.saveSummary("g", "a", "topic two", spaceId = "work")
        assertEquals(first, repo.saveSummary("g", "a", "topic one", spaceId = "work"))

        val expires = repo.saveSummary("g", "a", "topic one", expiresAt = 600_000L, spaceId = "work")
        assertEquals(expires, repo.saveSummary("g", "a", "topic one", expiresAt = 600_000L, spaceId = "work"))
        val sameWithDedupOff = repo.saveSummary("g", "a", "topic one", dedupWindowMs = 0, spaceId = "work")
        assertEquals(setOf(first, second, expires, sameWithDedupOff), repo.getByAssistantAndChat("a", "g", spaceId = "work").toSet())

        val differentGroup = repo.saveSummary("other", "a", "topic one", spaceId = "work")
        val differentAssistant = repo.saveSummary("g", "b", "topic one", spaceId = "work")
        val differentSpace = repo.saveSummary("g", "a", "topic one", spaceId = "home")
        assertEquals(
            7,
            setOf(
                first.id,
                second.id,
                expires.id,
                sameWithDedupOff.id,
                differentGroup.id,
                differentAssistant.id,
                differentSpace.id,
            ).size,
        )
        assertEquals(7, dao.getAll().size)
    }

    @Test
    fun databaseSerializesDuplicateWritersAndDoesNotReuseAnOutOfWindowRow() = runBlocking {
        val old = GroupChatMemoryEntity("old", "g", "a", "same", createdAt = 10L)
        dao.insert(old)
        val results = (1..8).map { request ->
            async {
                dao.saveDistinctSummary(old.copy(id = "new-$request", createdAt = 1_000L), dedupWindowMs = 50L) { }
            }
        }.awaitAll()
        assertEquals(1, results.map { it.id }.distinct().size)
        assertEquals(setOf("old", results.first().id), dao.getAll().map { it.id }.toSet())
    }

    @Test
    fun revocationPreventsDuplicateDisclosureAndRollsBackAnInsert() = runBlocking {
        val old = repo.saveSummary("g", "a", "kept")
        var checks = 0
        val duplicateFailure = runCatching {
            repo.saveSummary("g", "a", "kept", isAuthorized = { ++checks == 1 })
        }.exceptionOrNull()
        assertTrue(duplicateFailure is IllegalStateException)
        checks = 0
        val writeFailure = runCatching {
            repo.saveSummary("g", "a", "new", isAuthorized = { ++checks < 3 })
        }.exceptionOrNull()
        assertTrue(writeFailure is IllegalStateException)
        assertEquals(listOf(old), dao.getAll())
    }

    @Test
    fun writeAndRecallAreBoundToTheCapturedGroupAndSpace() = runBlocking {
        repo.saveSummary("chat1", "assistantA", "空间甲", spaceId = "a")
        repo.saveSummary("chat1", "assistantA", "空间乙", spaceId = "b")
        repo.saveSummary("chat2", "assistantA", "另一群聊", spaceId = "a")

        assertEquals(listOf("空间甲"), repo.getByAssistantAndChat("assistantA", "chat1", spaceId = "a").map { it.summary })
        assertEquals(listOf("空间乙"), repo.getByAssistantAndChat("assistantA", "chat1", spaceId = "b").map { it.summary })
        assertTrue(repo.getByAssistantAndChat("assistantA", "chat1").isEmpty())
    }

    @Test
    fun spaceDeletionKeepsTheDirectoryOnFailureAndMovesOnlySourceRowsOnRetry() = runBlocking {
        val facts = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), FactDb::class.java)
            .allowMainThreadQueries().build()
        try {
            val spaces = facts.memorySpaceDao()
            var fail = true
            val repository = MemorySpaceRepository(
                spaces,
                mergeDeps = MemorySpaceMergeDeps(
                    factDbs = { listOf(facts) },
                    groupSummaries = GroupSummarySpaceMerger { source, target ->
                        if (fail) throw IOException()
                        dao.moveToSpace(source, target)
                    },
                ),
            )
            repository.ensureDefaultSpaceExists()
            val source = requireNotNull(repository.createSpace("work"))
            val other = requireNotNull(repository.createSpace("other"))
            val writer = GroupChatMemoryRepository(dao, spaces)
            val old = writer.saveSummary("g", "a", "old")
            val moved = writer.saveSummary("g", "a", "new", expiresAt = 99L, spaceId = source)
            val untouched = writer.saveSummary("g", "a", "separate", spaceId = other)
            writer.saveSummary("another", "b", "different", spaceId = source)
            assertTrue(!repository.deleteSpace(source))
            assertTrue(repository.getSpace(source) != null)
            assertEquals(listOf(moved), repo.getByAssistantAndChat("a", "g", spaceId = source))
            fail = false
            assertTrue(repository.deleteSpace(source))
            assertTrue(repository.getSpace(source) == null)
            assertEquals(setOf(old, moved.copy(spaceId = "default")), repo.getByAssistantAndChat("a", "g").toSet())
            assertEquals(listOf(untouched), repo.getByAssistantAndChat("a", "g", spaceId = other))
            assertEquals(1, repo.getByAssistantAndChat("b", "another").size)
            assertEquals(0, dao.moveToSpace(source, "default"))
            assertTrue(runCatching { writer.saveSummary("g", "a", "late", spaceId = source) }.isFailure)
            assertTrue(dao.getAll().none { it.spaceId == source })
        } finally {
            facts.close()
        }
    }

    @Test
    fun failedReadsAndDeletesPreserveRowsAndAllowRetry() = runBlocking {
        val entry = repo.saveSummary("g", "a", "keep")
        var fail = true
        val failing = object : GroupChatMemoryDao by dao {
            override suspend fun getAll(): List<GroupChatMemoryEntity> = if (fail) throw IOException() else dao.getAll()
            override suspend fun deleteById(id: String) = if (fail) throw IOException() else dao.deleteById(id)
            override suspend fun deleteAll() = if (fail) throw IOException() else dao.deleteAll()
        }
        val state = MutableStateFlow(MemoryUiState())
        val actions = GroupMemoryActions(GroupChatMemoryRepository(failing), state)
        suspend fun reload() = actions.load { rows ->
            rows.map { GroupChatMemoryUiItem(it.id, it.groupChatId, "group", "assistant", it.summary, it.createdAt, "") }
        }
        reload()
        assertTrue(state.value.groupChatMemoriesFailed && !state.value.groupChatMemoriesLoading)
        fail = false
        reload()
        assertTrue(!state.value.groupChatMemoriesFailed)
        fail = true
        reload()
        assertTrue(actions.delete(entry.id).isError)
        assertTrue(actions.clear().isError)
        assertEquals(entry.id, state.value.groupChatMemories.single().id)
        assertEquals(listOf(entry), dao.getAll())
        fail = false
        assertTrue(actions.delete(entry.id).isSuccess)
        assertTrue(state.value.groupChatMemories.isEmpty())
        repo.saveSummary("g", "a", "clear")
        reload()
        assertTrue(actions.clear().isSuccess)
        assertTrue(state.value.groupChatMemories.isEmpty() && dao.getAll().isEmpty())
    }

    @Test
    fun cancelledMemoryLoadIsNotDisplayedAsAReadFailure() = runBlocking {
        val state = MutableStateFlow(MemoryUiState())
        val actions = GroupMemoryActions(repo, state)
        val failure = runCatching {
            actions.load { throw kotlinx.coroutines.CancellationException("left screen") }
        }.exceptionOrNull()
        assertTrue(failure is kotlinx.coroutines.CancellationException)
        assertTrue(!state.value.groupChatMemoriesLoading && !state.value.groupChatMemoriesFailed)
    }

    @Test
    fun deleteAllClearsEverything() = runBlocking {
        repo.saveSummary("chat1", "assistantA", "摘要1")
        repo.saveSummary("chat2", "assistantB", "摘要2")

        repo.deleteAll()

        assertTrue(repo.getAll().isEmpty())
    }

    @Test
    fun deleteByGroupChatClearsOnlyThatChat() = runBlocking {
        repo.saveSummary("chat1", "assistantA", "群1的")
        repo.saveSummary("chat2", "assistantB", "群2的")

        repo.deleteByGroupChat("chat1")

        val all = repo.getAll()
        assertEquals(1, all.size)
        assertEquals("群2的", all[0].summary)
    }
}
