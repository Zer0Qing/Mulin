package io.zer0.memory.summary

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.UIMessage
import io.zer0.common.ProcessWriteGate
import io.zer0.memory.llm.MemoryLlmClient
import io.zer0.memory.runtime.ConversationMemoryAuthorization
import io.zer0.memory.runtime.DefaultMemoryWriteGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

class SessionSummaryManagerTest {

    @Test
    fun rollingSummaryInputKeepsOnlyAssistantVibeFromMoodMetadata() = runTest {
        val dao = EmptySessionSummaryDao()
        val llmClient = CapturingMemoryLlmClient(
            response = """
            ### 重要事实
            - 无
            ### 事情经过
            - 助手承诺继续跟进。
            """.trimIndent(),
        )

        val manager = SessionSummaryManager(dao, llmClient)
        manager.createRollingSummaryDraft(
            sessionId = "session-1",
            messages = listOf(
                UIMessage(
                    role = MessageRole.ASSISTANT,
                    content = "我会继续跟进这件事。",
                    mood = "Vibe: 有些担心\nSparks: 暂时想到的联想\nReflections: 还需要核对\nWill: 继续检查",
                    createdAt = 1_798_914_240_000L,
                ),
            ),
            model = null,
        )

        assertTrue(llmClient.userContent.contains("助手当时表达的感受"))
        assertTrue(llmClient.userContent.contains("Vibe: 有些担心"))
        assertFalse(llmClient.userContent.contains("Sparks:"))
        assertFalse(llmClient.userContent.contains("Reflections:"))
        assertFalse(llmClient.userContent.contains("Will:"))
        assertTrue(llmClient.userContent.contains("我会继续跟进这件事。"))
    }

    @Test
    fun concurrentRollingSummaryForSameSessionSerializesCriticalSection() = runTest {
        // v2.6.2（记忆审计）: 同一 session 的两次 rollingSummary 并发时，
        // createRollingSummaryDraft（含 LLM 调用与写入）必须在锁内串行，不得交叠。
        // 否则两次调用会基于同一份旧快照各自生成摘要，后写覆盖前写。
        val dao = InMemorySessionSummaryDao()
        val llm = ConcurrencyProbeLlmClient()
        val manager = SessionSummaryManager(dao, llm)

        val older = listOf(UIMessage(role = MessageRole.USER, content = "第一条", createdAt = 1L))
        val newer = listOf(
            UIMessage(role = MessageRole.USER, content = "第一条", createdAt = 1L),
            UIMessage(role = MessageRole.USER, content = "第二条", createdAt = 2L),
        )

        val a = async { manager.rollingSummary("s1", older, null) }
        val b = async { manager.rollingSummary("s1", newer, null) }
        a.await()
        b.await()

        assertTrue("同一 session 的临界区不得交叠", llm.maxConcurrent <= 1)
    }

    @Test
    fun repeatedCompletedSourceUsesOneRequestWithoutChangingTheDirtyRevision() = runTest {
        val fixture = RollingFixture()
        assertTrue(fixture.roll().changed)
        val first = fixture.manager.getSummary(fixture.sessionId)

        val duplicate = fixture.roll()
        assertFalse(duplicate.changed)
        assertTrue(duplicate.reusedDirty)
        assertEquals(1, fixture.llm.requests.get())
        assertEquals(first, fixture.manager.getSummary(fixture.sessionId))

        val committed = requireNotNull(first)
        assertTrue(fixture.manager.markProcessedIfCurrent(fixture.sessionId, committed.summaryRevision))
        assertFalse(fixture.roll().reusedDirty)
        assertEquals(1, fixture.llm.requests.get())

        val processed = requireNotNull(fixture.dao.get(fixture.sessionId))
        fixture.dao.upsert(processed.copy(factReplacementRequired = true))
        assertTrue(fixture.roll().reusedDirty)
        assertEquals(1, fixture.llm.requests.get())
    }

    @Test
    fun editedMessagesVibeTimesAndBranchCannotReuseThePreviousCommit() = runTest {
        val fixture = RollingFixture()
        fixture.roll()
        fixture.history = listOf(fixture.history.first().copy(content = "修改用户正文"), fixture.history.last())
        assertTrue(fixture.roll().changed)
        fixture.history = listOf(fixture.history.first(), fixture.history.last().copy(mood = "Vibe: 好奇"))
        assertTrue(fixture.roll().changed)
        fixture.history = listOf(fixture.history.first().copy(createdAt = 3L), fixture.history.last())
        assertTrue(fixture.roll().changed)
        fixture.history = listOf(fixture.history.first(), fixture.history.last().copy(parentMessageId = "另一个分支"))
        assertTrue(fixture.roll().changed)
        assertEquals(5, fixture.llm.requests.get())

        fixture.dao.markBranchChanged(fixture.sessionId, fixture.history.size)
        assertTrue(fixture.roll().changed)
        assertEquals(6, fixture.llm.requests.get())
        assertTrue(fixture.roll().reusedDirty)
        assertEquals(6, fixture.llm.requests.get())
    }

    @Test
    fun appendRequiresAProvenPrefixAndDoesNotCertifyAnEditedPrefix() = runTest {
        val fixture = RollingFixture()
        fixture.roll()
        fixture.history += UIMessage(role = MessageRole.USER, content = "新尾巴", createdAt = 10L)
        assertTrue(fixture.roll().changed)
        assertTrue(fixture.roll().reusedDirty)
        assertEquals(2, fixture.llm.requests.get())

        fixture.history = fixture.history.mapIndexed { index, message ->
            if (index == 0) message.copy(content = "改写旧前缀") else message
        } + UIMessage(role = MessageRole.ASSISTANT, content = "新回复", createdAt = 11L)
        assertTrue(fixture.roll().changed)
        assertEquals(3, fixture.llm.requests.get())
        assertTrue(fixture.roll().changed)
        assertTrue(fixture.roll().reusedDirty)
        assertEquals(4, fixture.llm.requests.get())
    }

    @Test
    fun partialManualDeletedAndPreexistingRowsFollowGenerationPath() = runTest {
        val fixture = RollingFixture()
        fixture.roll()
        assertTrue(fixture.roll(fixture.history.takeLast(1)).changed)
        assertTrue(fixture.roll(fixture.history.takeLast(1)).changed)
        fixture.manager.rollingSummary(fixture.sessionId, fixture.history, null, ownership = fixture.owner)
        assertEquals(4, fixture.llm.requests.get())
        assertTrue(fixture.roll().changed)
        assertTrue(fixture.roll().reusedDirty)
        assertEquals(5, fixture.llm.requests.get())

        val restarted = SessionSummaryManager(fixture.dao, fixture.llm, DefaultMemoryWriteGate())
        assertTrue(fixture.roll(manager = restarted).changed)
        assertEquals(6, fixture.llm.requests.get())

        assertTrue(restarted.delete(fixture.sessionId))
        assertTrue(fixture.roll(manager = restarted).changed)
        assertEquals(7, fixture.llm.requests.get())
    }

    @Test
    fun invalidOutputUnmatchedRuntimeRouteAndRejectedCommitStayRetryable() = runTest {
        val fixture = RollingFixture()
        fixture.llm.response = ""
        assertFalse(fixture.roll().changed)
        assertEquals(1, fixture.llm.requests.get())

        fixture.llm.response = VALID_ROLLING_RESPONSE
        fixture.dao.rejectSave = true
        assertFalse(fixture.roll().changed)
        fixture.dao.rejectSave = false
        fixture.llm.actualRoute = "request used different parameters"
        assertTrue(fixture.roll().changed)
        fixture.llm.actualRoute = null
        assertTrue(fixture.roll().changed)
        assertTrue(fixture.roll().reusedDirty)
        assertEquals(4, fixture.llm.requests.get())
    }

    @Test
    fun changesToRoutingLocaleTimeZoneAndDeletionBoundaryInvalidateCoverage() = runTest {
        val fixture = RollingFixture()
        fixture.roll()
        fixture.llm.route = "different model parameters"
        assertTrue(fixture.roll().changed)
        assertTrue(fixture.roll(locale = "en-US").changed)
        assertTrue(fixture.roll(locale = "en-US", timeZone = "Asia/Tokyo").changed)
        assertTrue(fixture.roll(locale = "en-US", timeZone = "Asia/Tokyo", mutationVersion = 1).changed)
        val deletion = Instant.ofEpochMilli(1L)
        assertTrue(fixture.roll(locale = "en-US", timeZone = "Asia/Tokyo", cutoff = deletion, mutationVersion = 1).changed)
        assertTrue(fixture.roll(locale = "en-US", timeZone = "Asia/Tokyo", cutoff = deletion, mutationVersion = 1).reusedDirty)
        assertEquals(6, fixture.llm.requests.get())
    }

    @Test
    fun oldAuthorizationAndRestoredStateCannotReuseCoverage() = runTest {
        val fixture = RollingFixture()
        fixture.roll()
        ConversationMemoryAuthorization.changeSession(fixture.sessionId) {
            assertFalse(fixture.roll().changed)
        }
        assertEquals(1, fixture.llm.requests.get())
        fixture.refreshTicket()
        assertTrue(fixture.roll().changed)
        assertTrue(ProcessWriteGate.begin())
        try {
            assertFalse(fixture.roll().changed)
        } finally {
            ProcessWriteGate.end()
        }
        fixture.refreshTicket()
        assertTrue(fixture.roll().changed)
        assertEquals(3, fixture.llm.requests.get())
    }

    @Test
    fun concurrentDuplicateWaitsForTheResultAndOnlySuccessfulCommitCanBeReused() = runTest {
        val fixture = RollingFixture()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        fixture.llm.beforeResponse = {
            entered.complete(Unit)
            release.await()
        }
        val first = async { fixture.roll() }
        entered.await()
        val second = async { fixture.roll() }
        release.complete(Unit)
        assertTrue(first.await().changed)
        assertTrue(second.await().reusedDirty)
        assertEquals(1, fixture.llm.requests.get())
    }

    @Test
    fun cancellationReleasesTheSessionAndDoesNotEstablishCoverage() = runTest {
        val fixture = RollingFixture()
        fixture.llm.beforeResponse = { throw CancellationException("撤销本次摘要") }
        val cancelled = async { fixture.roll() }
        cancelled.join()
        assertTrue(cancelled.isCancelled)
        assertEquals(null, fixture.manager.getSummary(fixture.sessionId))

        fixture.llm.beforeResponse = {}
        assertTrue(fixture.roll().changed)
        assertTrue(fixture.roll().reusedDirty)
        assertEquals(2, fixture.llm.requests.get())
    }

    @Test
    fun spaceAndAssistantCannotReuseAnotherOwnersCoverage() = runTest {
        val fixture = RollingFixture()
        fixture.roll()
        assertFalse(fixture.roll(ownership = fixture.owner.copy(spaceId = "other")).changed)
        assertFalse(fixture.roll(ownership = fixture.owner.copy(assistantId = "other")).changed)
        assertEquals(1, fixture.llm.requests.get())
        assertTrue(fixture.manager.delete(fixture.sessionId))
        assertTrue(fixture.roll(ownership = fixture.owner.copy(spaceId = "other")).changed)
        assertEquals(2, fixture.llm.requests.get())
        assertEquals("other", fixture.manager.getSummary(fixture.sessionId)?.spaceId)
    }
}

private const val VALID_ROLLING_RESPONSE = "### 重要事实\n- 确认了偏好\n### 事情经过\n- 用户讲述偏好"

private class RollingFixture {
    val sessionId = java.util.UUID.randomUUID().toString()
    val owner = SessionSummaryManager.SummaryOwnership("assistant", "space")
    val dao = InMemorySessionSummaryDao()
    val llm = CountingRollingSummaryLlm()
    val manager = SessionSummaryManager(dao, llm, DefaultMemoryWriteGate())
    var history = listOf(
        UIMessage(role = MessageRole.USER, content = "用户正文", createdAt = 1L),
        UIMessage(role = MessageRole.ASSISTANT, content = "助手回复", createdAt = 2L),
    )
    private var ticket = requireNotNull(ConversationMemoryAuthorization.capture(owner.assistantId, sessionId))

    fun refreshTicket() {
        ticket = requireNotNull(ConversationMemoryAuthorization.capture(owner.assistantId, sessionId))
    }

    suspend fun roll(
        messages: List<UIMessage> = history,
        manager: SessionSummaryManager = this.manager,
        ownership: SessionSummaryManager.SummaryOwnership = owner,
        locale: String = "zh-CN",
        timeZone: String = "UTC",
        cutoff: Instant? = null,
        mutationVersion: Long = 0,
    ): SessionSummaryManager.RollingResult {
        val authorization = ticket
        val source = RollingSummarySource(authorization, ownership.spaceId) { history }
        return manager.rollingSummary(
            sessionId,
            messages.filter { cutoff == null || it.createdAt > cutoff.toEpochMilli() },
            model = null,
            locale = locale,
            timeZone = timeZone,
            ownership = ownership,
            isAuthorized = authorization::isCurrent,
            resetBefore = cutoff,
            sourceCheck = RollingSummarySourceCheck(source, rollingSourceFingerprint(messages), mutationVersion, authorization::isCurrent),
        )
    }
}

private class CountingRollingSummaryLlm : MemoryLlmClient, RollingSummaryModelRoute {
    val requests = AtomicInteger()
    var response = VALID_ROLLING_RESPONSE
    var route = "model configuration"
    var actualRoute: String? = null
    var beforeResponse: suspend () -> Unit = {}

    override suspend fun rollingSummaryModelIdentity(model: Model?): String = route

    override suspend fun callText(
        systemPrompt: String,
        userContent: String,
        model: Model?,
        temperature: Float,
        maxTokens: Int,
        timeoutMs: Long,
    ): String {
        requests.incrementAndGet()
        beforeResponse()
        RollingSummaryRouteCapture.record(actualRoute ?: route)
        return response
    }
}

private class EmptySessionSummaryDao : SessionSummaryDao {
    override suspend fun upsert(entity: SessionSummaryEntity) = Unit
    override suspend fun get(sessionId: String): SessionSummaryEntity? = null
    override suspend fun getAll(): List<SessionSummaryEntity> = emptyList()
    override suspend fun getInRange(
        startISO: String,
        endISO: String,
        since: String?,
        assistantId: String?,
        spaceId: String?,
    ): List<SessionSummaryEntity> = emptyList()
    override suspend fun getDirty(): List<SessionSummaryEntity> = emptyList()
    override suspend fun markProcessed(sessionId: String, now: String) = Unit
    override suspend fun deleteAll() = Unit
    override suspend fun deleteById(sessionId: String) = Unit

    // 助手被删除时要清掉它名下的摘要；空数据 fake 里没有可删的行。
    override suspend fun deleteByAssistant(assistantId: String): Int = 0
    override suspend fun assistantIdsForSpace(spaceId: String): List<String> = emptyList()
    override suspend fun migrateSpace(sourceSpaceId: String, targetSpaceId: String): Int = 0
    override suspend fun revisionOf(sessionId: String): Long? = null
    override suspend fun bumpRevisionIfCurrent(sessionId: String, expectedRevision: Long, sourceFingerprint: String): Int = 0
    override suspend fun markProcessedIfCurrent(sessionId: String, expectedRevision: Long, now: String): Int = 0
    override suspend fun markBranchChanged(sessionId: String, retainedMessageCount: Int): Int = 0
}

private class CapturingMemoryLlmClient(
    private val response: String,
) : MemoryLlmClient {
    var userContent: String = ""
        private set

    override suspend fun callText(
        systemPrompt: String,
        userContent: String,
        model: Model?,
        temperature: Float,
        maxTokens: Int,
        timeoutMs: Long,
    ): String {
        this.userContent = userContent
        return response
    }
}

/** v2.6.2: 可读写的内存 DAO，用于验证并发写入后的最终状态。 */
private class InMemorySessionSummaryDao : SessionSummaryDao {
    private val rows = mutableMapOf<String, SessionSummaryEntity>()
    var rejectSave = false

    override suspend fun saveDraftIfCurrent(draft: SessionSummaryEntity, expectedRevision: Long?, keepSnapshot: Boolean): Boolean =
        !rejectSave && super<SessionSummaryDao>.saveDraftIfCurrent(draft, expectedRevision, keepSnapshot)

    override suspend fun upsert(entity: SessionSummaryEntity) {
        rows[entity.sessionId] = entity
    }

    override suspend fun get(sessionId: String): SessionSummaryEntity? = rows[sessionId]

    override suspend fun getAll(): List<SessionSummaryEntity> = rows.values.toList()

    override suspend fun getInRange(
        startISO: String,
        endISO: String,
        since: String?,
        assistantId: String?,
        spaceId: String?,
    ): List<SessionSummaryEntity> = rows.values.toList()

    override suspend fun getDirty(): List<SessionSummaryEntity> = rows.values.toList()

    override suspend fun markProcessed(sessionId: String, now: String) = Unit

    override suspend fun deleteAll() {
        rows.clear()
    }

    override suspend fun deleteById(sessionId: String) {
        rows.remove(sessionId)
    }

    override suspend fun deleteByAssistant(assistantId: String): Int {
        val victims = rows.filterValues { it.assistantId == assistantId }.keys.toList()
        victims.forEach { rows.remove(it) }
        return victims.size
    }
    override suspend fun assistantIdsForSpace(spaceId: String): List<String> =
        rows.values.filter { it.spaceId == spaceId }.map { it.assistantId }.distinct()
    override suspend fun migrateSpace(sourceSpaceId: String, targetSpaceId: String): Int {
        val victims = rows.values.filter { it.spaceId == sourceSpaceId }
        victims.forEach { rows[it.sessionId] = it.copy(spaceId = targetSpaceId) }
        return victims.size
    }
    override suspend fun revisionOf(sessionId: String): Long? = rows[sessionId]?.summaryRevision
    override suspend fun bumpRevisionIfCurrent(sessionId: String, expectedRevision: Long, sourceFingerprint: String): Int {
        val current = rows[sessionId]
        if (current == null || current.summaryRevision != expectedRevision) return 0
        rows[sessionId] = current.copy(
            summaryRevision = expectedRevision + 1,
            sourceFingerprint = sourceFingerprint,
        )
        return 1
    }
    override suspend fun markProcessedIfCurrent(sessionId: String, expectedRevision: Long, now: String): Int {
        val current = rows[sessionId]
        if (current == null || current.summaryRevision != expectedRevision) return 0
        rows[sessionId] = current.copy(snapshot = current.summary, snapshotAt = now, factReplacementRequired = false)
        return 1
    }
    override suspend fun markBranchChanged(sessionId: String, retainedMessageCount: Int): Int {
        val current = rows[sessionId] ?: return 0
        rows[sessionId] = current.copy(
            summaryRevision = current.summaryRevision + 1,
            messageCount = retainedMessageCount,
            factReplacementRequired = true,
        )
        return 1
    }
}

/** v2.6.2: 探测同一 session 临界区内 LLM 调用是否交叠。 */
private class ConcurrencyProbeLlmClient : MemoryLlmClient {
    private var concurrent = 0
    var maxConcurrent = 0
        private set

    override suspend fun callText(
        systemPrompt: String,
        userContent: String,
        model: Model?,
        temperature: Float,
        maxTokens: Int,
        timeoutMs: Long,
    ): String {
        concurrent++
        maxConcurrent = maxOf(maxConcurrent, concurrent)
        // 固定窗口:无锁时第二个同 session 调用会在此窗口内进入,从而暴露交叠。
        delay(200)
        concurrent--
        return "### 重要事实\n- 事实\n### 事情经过\n- 经过"
    }
}
