package io.zer0.memory.ticker

import androidx.test.core.app.ApplicationProvider
import io.zer0.ai.core.Model
import io.zer0.memory.compile.MemoryCompiler
import io.zer0.memory.deep.DeepMemoryProcessor
import io.zer0.memory.fact.FactDbProvider
import io.zer0.memory.llm.MemoryLlmClient
import io.zer0.memory.summary.CompiledSectionDao
import io.zer0.memory.summary.CompiledSectionEntity
import io.zer0.memory.summary.DailyStateDao
import io.zer0.memory.summary.DailyStateEntity
import io.zer0.memory.summary.SessionSummaryDao
import io.zer0.memory.summary.SessionSummaryEntity
import io.zer0.memory.summary.SessionSummaryManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

/**
 * 次日整理编译链路的会话级记忆写入闸。
 *
 * 锁死的契约：被宿主 `authorizeSession` 拒绝的会话（如 ignoreMemory 会话）不得进入
 * today / facts 等编译输入；未注入拒绝时行为保持不变，普通会话照常编译。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MemorySessionAuthorizationTest {

    @get:org.junit.Rule val temporary = org.junit.rules.TemporaryFolder()
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var dao: RecordingSummaryDao
    private lateinit var sections: RecordingCompiledSectionDao
    private lateinit var daily: RecordingDailyStateDao
    private lateinit var llm: CapturingLlm
    private lateinit var summaryManager: SessionSummaryManager
    private lateinit var compiler: MemoryCompiler
    private lateinit var factDbProvider: FactDbProvider
    private lateinit var deepProcessor: DeepMemoryProcessor

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
        factDbProvider = FactDbProvider(ApplicationProvider.getApplicationContext<android.content.Context>())
        dao = RecordingSummaryDao()
        sections = RecordingCompiledSectionDao()
        daily = RecordingDailyStateDao()
        llm = CapturingLlm()
        summaryManager = SessionSummaryManager(dao, llm)
        compiler = MemoryCompiler(sectionDao = sections, llmClient = llm)
        deepProcessor = DeepMemoryProcessor(factDbProvider, llm)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        factDbProvider.releaseAll()
    }

    private fun summaryEntity(sessionId: String, body: String) = SessionSummaryEntity(
        sessionId = sessionId,
        createdAt = Instant.now().toString(),
        updatedAt = Instant.now().toString(),
        summary = "### 重要事实\n- $body\n### 事情经过\n- 经过",
        messageCount = 2,
        assistantId = "default",
        spaceId = "default",
    )

    private val allowSummary: () -> Boolean = { true }

    private fun newTicker(
        scope: CoroutineScope,
        authorizeSession: suspend (SessionSummaryManager.SummaryData) -> (() -> Boolean)? = { { true } },
    ) = MemoryTicker(
        summaryManager = summaryManager,
        compiler = compiler,
        deepProcessor = deepProcessor,
        dailyStateDao = daily,
        getResetAt = { null },
        isMemoryEnabled = { true },
        scope = scope,
        runtimeContext = MemoryRuntimeContext(getConfig = { MemoryConfig() }),
        authorizeSession = authorizeSession,
    )

    @Test
    fun `blocked session is not compiled into today or facts`() = runTest(testDispatcher) {
        dao.rows["s-blocked"] = summaryEntity("s-blocked", "禁止记忆会话的秘密")

        val today = compiler.compileToday(
            summaryManager,
            model = null,
            mainAssistantId = "default",
            authorizeSummary = { it.sessionId != "s-blocked" },
        )
        val facts = compiler.compileFacts(
            summaryManager,
            model = null,
            mainAssistantId = "default",
            authorizeSummary = { it.sessionId != "s-blocked" },
        )

        assertEquals(MemoryCompiler.Result.COMPILED, today)
        assertEquals(MemoryCompiler.Result.COMPILED, facts)
        assertTrue("被拒绝的会话不得触发任何编译调用: ${llm.inputs}", llm.inputs.isEmpty())
        assertTrue("被拒绝的会话不得写入 today 段: ${sections.store["today"]?.content}", sections.store["today"]?.content.isNullOrEmpty())
        assertTrue(sections.store["facts"]?.content.isNullOrEmpty())
    }

    @Test
    fun `allowed session still compiles while blocked one is excluded`() = runTest(testDispatcher) {
        dao.rows["s-ok"] = summaryEntity("s-ok", "允许记录的事实")
        dao.rows["s-blocked"] = summaryEntity("s-blocked", "禁止记忆会话的秘密")

        compiler.compileToday(
            summaryManager,
            model = null,
            mainAssistantId = "default",
            authorizeSummary = { it.sessionId != "s-blocked" },
        )
        compiler.compileFacts(
            summaryManager,
            model = null,
            mainAssistantId = "default",
            authorizeSummary = { it.sessionId != "s-blocked" },
        )

        assertTrue("普通会话应照常进入编译: ${llm.inputs}", llm.inputs.any { it.contains("允许记录的事实") })
        assertTrue("被拒绝的会话不得出现在任何编译输入: ${llm.inputs}", llm.inputs.none { it.contains("禁止记忆会话的秘密") })
        assertTrue(sections.store["today"]?.content?.isNotBlank() == true)
    }

    @Test
    fun `without authorizeSummary the compiler keeps previous behaviour`() = runTest(testDispatcher) {
        dao.rows["s-blocked"] = summaryEntity("s-blocked", "禁止记忆会话的秘密")

        compiler.compileToday(summaryManager, model = null, mainAssistantId = "default")

        assertTrue("未注入拒绝时沿用旧行为: ${llm.inputs}", llm.inputs.any { it.contains("禁止记忆会话的秘密") })
    }

    @Test
    fun dailyRebuildsFromAllowedSourcesInsteadOfForwardingMixedDraft() = runTest(testDispatcher) {
        val writer = io.zer0.memory.compile.MemoryFileWriter(temporary.root)
        val dailyCompiler = MemoryCompiler(sectionDao = sections, llmClient = llm, fileWriter = writer)
        val time = "2026-01-02T12:00:00Z"
        dao.rows["s-ok"] = summaryEntity("s-ok", "public text").copy(createdAt = time, updatedAt = time)
        dao.rows["private"] = summaryEntity("private", "private text").copy(createdAt = time, updatedAt = time)
        val result = dailyCompiler.compileDaily(
            summaryManager, "2026-01-02", "mixed private text", model = null, timeZone = "UTC",
            mainAssistantId = "default", authorizeSummary = { it.sessionId == "s-ok" },
        )
        assertEquals(MemoryCompiler.Result.COMPILED, result)
        assertTrue(llm.inputs.single().contains("public text"))
        assertFalse(llm.inputs.single().contains("private text"))
    }

    @Test
    fun authorizationIsCheckedAgainBeforeWritingToday() = runTest(testDispatcher) {
        dao.rows["s-ok"] = summaryEntity("s-ok", "temporary text")
        val result = compiler.compileToday(
            summaryManager, model = null, mainAssistantId = "default", authorizeSummary = { llm.inputs.isEmpty() },
        )
        assertEquals(MemoryCompiler.Result.FAILED, result)
        assertTrue(sections.store["today"]?.content.isNullOrEmpty())
    }

    @Test
    fun `ticker passes session authorization to daily compile steps`() = runBlocking {
        dao.rows["s-ok"] = summaryEntity("s-ok", "允许记录的事实")
        dao.rows["s-blocked"] = summaryEntity("s-blocked", "禁止记忆会话的秘密")
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            val ticker = newTicker(scope) { summary ->
                if (summary.sessionId == "s-blocked") null else allowSummary
            }
            ticker.tick()

            assertTrue("普通会话应进入编译: ${llm.inputs}", llm.inputs.any { it.contains("允许记录的事实") })
            assertFalse("被拒绝的会话不得进入次日整理: ${llm.inputs}", llm.inputs.any { it.contains("禁止记忆会话的秘密") })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `ticker default authorization compiles every session`() = runBlocking {
        dao.rows["s-ok"] = summaryEntity("s-ok", "允许记录的事实")
        dao.rows["s-blocked"] = summaryEntity("s-blocked", "禁止记忆会话的秘密")
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            val ticker = newTicker(scope)
            ticker.tick()

            assertTrue("默认放行时两个会话都应进入编译: ${llm.inputs}", llm.inputs.any { it.contains("禁止记忆会话的秘密") })
            assertTrue(llm.inputs.any { it.contains("允许记录的事实") })
        } finally {
            scope.cancel()
        }
    }
}

private class RecordingSummaryDao : SessionSummaryDao {
    val rows = linkedMapOf<String, SessionSummaryEntity>()

    override suspend fun upsert(entity: SessionSummaryEntity) {
        rows[entity.sessionId] = entity
    }

    override suspend fun get(sessionId: String): SessionSummaryEntity? = rows[sessionId]

    override suspend fun getAll(): List<SessionSummaryEntity> =
        rows.values.filter { it.summary.isNotEmpty() }.sortedByDescending { it.updatedAt }

    override suspend fun getInRange(
        startISO: String,
        endISO: String,
        since: String?,
        assistantId: String?,
        spaceId: String?,
    ): List<SessionSummaryEntity> {
        val start = Instant.parse(startISO)
        val end = Instant.parse(endISO)
        val cursor = since?.let(Instant::parse)
        return rows.values.filter { entity ->
            val updated = runCatching { Instant.parse(entity.updatedAt) }.getOrNull()
            updated != null && entity.summary.isNotEmpty() && updated in start..end &&
                (cursor == null || updated > cursor) &&
                (assistantId == null || entity.assistantId.isEmpty() || entity.assistantId == assistantId) &&
                (spaceId == null || entity.spaceId.isEmpty() || entity.spaceId == spaceId)
        }.sortedByDescending { it.updatedAt }
    }

    override suspend fun getDirty(): List<SessionSummaryEntity> = emptyList()

    override suspend fun markProcessed(sessionId: String, now: String) {}

    override suspend fun revisionOf(sessionId: String): Long? = rows[sessionId]?.summaryRevision

    override suspend fun bumpRevisionIfCurrent(sessionId: String, expectedRevision: Long, sourceFingerprint: String): Int = 0

    override suspend fun markProcessedIfCurrent(sessionId: String, expectedRevision: Long, now: String): Int = 0

    override suspend fun markBranchChanged(sessionId: String, retainedMessageCount: Int): Int = 0

    override suspend fun deleteAll() {
        rows.clear()
    }

    override suspend fun deleteById(sessionId: String) {
        rows.remove(sessionId)
    }

    override suspend fun deleteByAssistant(assistantId: String): Int = 0

    override suspend fun assistantIdsForSpace(spaceId: String): List<String> = emptyList()

    override suspend fun migrateSpace(sourceSpaceId: String, targetSpaceId: String): Int = 0
}

private class RecordingCompiledSectionDao : CompiledSectionDao {
    val store = linkedMapOf<String, CompiledSectionEntity>()

    override suspend fun upsert(entity: CompiledSectionEntity) {
        store[entity.sectionKey] = entity
    }

    override suspend fun get(key: String): CompiledSectionEntity? = store[key]

    override suspend fun getAll(): List<CompiledSectionEntity> = store.values.toList()

    override suspend fun updateContent(key: String, content: String, fingerprint: String?, now: String) {
        store[key] = CompiledSectionEntity(sectionKey = key, content = content, fingerprint = fingerprint, updatedAt = now)
    }

    override suspend fun clearAll(now: String) {
        store.keys.toList().forEach { key ->
            store[key] = CompiledSectionEntity(sectionKey = key, content = "", fingerprint = null, updatedAt = now)
        }
    }

    override suspend fun clearByKey(key: String, now: String) {
        store[key] = CompiledSectionEntity(sectionKey = key, content = "", fingerprint = null, updatedAt = now)
    }

    override suspend fun deleteAll() {
        store.clear()
    }
}

private class RecordingDailyStateDao : DailyStateDao {
    private val byKey = linkedMapOf<String, DailyStateEntity>()

    override suspend fun upsert(entity: DailyStateEntity) {
        byKey[entity.key] = entity
    }

    override suspend fun get(key: String): DailyStateEntity? = byKey[key]

    override suspend fun getAll(): List<DailyStateEntity> = byKey.values.toList()

    override suspend fun allKeys(): List<String> = byKey.keys.toList()

    override suspend fun delete(key: String): Int = if (byKey.remove(key) == null) 0 else 1

    override suspend fun deleteAll() {
        byKey.clear()
    }
}

private class CapturingLlm : MemoryLlmClient {
    val inputs = java.util.Collections.synchronizedList(mutableListOf<String>())

    override suspend fun callText(
        systemPrompt: String,
        userContent: String,
        model: Model?,
        temperature: Float,
        maxTokens: Int,
        timeoutMs: Long,
    ): String {
        inputs += userContent
        return "### 重要事实\n- 记住内容\n### 事情经过\n- 发生内容"
    }
}
