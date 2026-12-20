package io.zer0.muse.tools

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.mockk.mockk
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.memory.fact.FactDbProvider
import io.zer0.memory.fact.FactRevisionEntity
import io.zer0.memory.pin.PinnedMemoryStore
import io.zer0.memory.runtime.ConversationMemoryAuthorization
import io.zer0.memory.runtime.DefaultMemoryUseCases
import io.zer0.memory.runtime.factTools
import io.zer0.memory.summary.MemoryDb
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.memory.ConversationMemoryHistory
import io.zer0.muse.memory.recallScopedFacts
import io.zer0.muse.transformer.SystemPromptAssembler
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MemoryFactToolsTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val provider = FactDbProvider(app)
    private val summaries = Room.inMemoryDatabaseBuilder(app, MemoryDb::class.java).allowMainThreadQueries().build()
    private val cases = DefaultMemoryUseCases(provider::getFactStore, PinnedMemoryStore(File(app.cacheDir, "test-pins")), summaries)
    private val registry = ToolRegistry(app).apply { registerMemoryFacts(cases) }
    private val actions = checkNotNull(registry.memoryFacts)
    private val assembler = SystemPromptAssembler(
        mockk(),
        app,
        SettingsRepository(app, mockk(relaxed = true)),
        mockk(),
        registry,
        mockk(relaxed = true),
        factDbProvider = provider,
    )

    @Test
    fun catalogDistinguishesLocalLoginRemoteSchemaAndMemoryScope() = runBlocking {
        val login = ToolRegistry.ToolDef("mcp_login", "login", emptyMap(), category = "mcp", riskLevel = ToolRiskLevel.SAFE)
        check(registry.registerMcpLogin(login) { _, _ -> "local" })
        val owner = io.zer0.muse.data.assistant.AssistantEntity(
            id = "default",
            name = "Fixture",
            useGlobalMemory = true,
            memoryEnabled = true,
            mcpServerIdsJson = """["demo"]""",
        )
        suspend fun manifest(allow: Boolean, sub: Boolean = false) = assembler.buildToolManifestSection(owner, null, allow, sub)
        val before = manifest(true)
        check("外部 MCP 工具" !in before && "memory 10" in before && "本轮可调用工具共" !in before)
        check("memory 10" !in manifest(false) && "memory 10" !in manifest(true, true))
        val remote = login.copy(name = "mcp_demo__read", mcpOrigin = ToolRegistry.McpToolOrigin("demo", "read", "fixture"))
        check(registry.registerScopedJson(remote) { _, _ -> "remote" })
        check("外部 MCP 工具" in manifest(true))
        registry.catalogPolicy = { ToolSchemaRules.criteriaFor(owner, setOf(remote.name) + MemoryActions.all) }
        check("外部 MCP 工具" !in manifest(true) && "memory 10" !in manifest(true))
        registry.catalogPolicy = null
        check("外部 MCP 工具" !in assembler.buildToolManifestSection(owner.copy(mcpServerIdsJson = "[]"), null, true, false))
        val modelTools = ToolSchemaRules.selectLocalTools(registry.listToolsAsToolDefinitions(), ToolSchemaRules.criteriaFor(owner))
        check(modelTools.any { it.name == remote.name })
        check(!ToolExposurePolicy.shouldRequireTool("记住我爱喝茶", emptyList()))
        check(ToolExposurePolicy.filterToolsForRequest("登录 MCP", modelTools).any { it.name == login.name })
        check(ToolExposurePolicy.filterToolsForRequest("只列重复项，别改", modelTools).none { it.name in MemoryActions.writes })
    }

    @Test
    fun readOnlyRecallAndCatalogDenialsSurviveReopen() = runBlocking {
        val c = turn()
        val id = save(c, "violet")
        val store = provider.getFactStore("default")
        val before = checkNotNull(store.getById(id))
        val versions = provider.getFactDb("default").factRevisionDao().getByFactId(id)
        for (intent in listOf("只统计一下我的记忆", "只查重", "列出记忆", "看记忆历史", "预览记忆", "不要做任何修改")) {
            check(MemoryActions.readOnly(intent) && MemoryActions.skipExtraction(intent))
            check(MemoryActions.blocked("update_memory", intent) != null)
            store.recallScopedFacts(c.scopeKey(), "violet $intent", emptySet(), null, "", recordUsage = true)
        }
        val hits = store.recallScopedFacts(c.scopeKey(), "violet", emptySet(), null, "", recordUsage = false)
        check(hits.isNotEmpty())
        val broken = io.zer0.muse.data.assistant.AssistantEntity(id = "default", name = "Fixture", toolIdsJson = "[")
        val criteria = ToolSchemaRules.criteriaFor(broken).copy(deniedToolNames = emptySet())
        check(ToolSchemaRules.selectLocalTools(registry.listToolsAsToolDefinitions(), criteria).isEmpty())
        registry.catalogPolicy = { criteria }
        check(registry.executeFromJson("list_memories", "{}", c).startsWith("Error:"))
        registry.catalogPolicy = { ToolSchemaRules.criteriaFor(broken.copy(toolIdsJson = """["list_memories"]""")) }
        check(registry.executeFromJson("list_memories", "{}", c).contains("violet"))
        val args = mapOf("id" to "$id", "content" to "different", "version" to cases.factTools(c.scopeKey()) { true }.detail(id).version)
        check(registry.execute("update_memory", args, c).isError)
        registry.catalogPolicy = null
        check(registry.execute("update_memory", args, c.copy(mayExecute = null)).isError)
        provider.release("default")
        check(provider.getFactStore("default").getById(id) == before)
        check(provider.getFactDb("default").factRevisionDao().getByFactId(id) == versions)
        val allowed = turn().copy(memoryUserText = "把记忆更正为新的内容")
        val now = cases.factTools(allowed.scopeKey()) { true }.detail(id)
        check(!registry.execute("update_memory", args + ("version" to now.version), allowed).isError)
        provider.release("default")
        check(provider.getFactStore("default").getById(id)?.fact == "different")
    }

    @Test
    fun protectedLoginNeverFallsBackToRawPreviewOrExecution() = runBlocking {
        val owner = io.zer0.muse.data.assistant.AssistantEntity(id = "default", name = "Fixture", mcpServerIdsJson = """["demo"]""")
        val name = "mcp_login"
        val login = ToolRegistry.ToolDef(name, "login", emptyMap(), category = "mcp", riskLevel = ToolRiskLevel.SAFE)
        var executed = 0
        registry.registerMcpLogin(login) { _, _ ->
            executed++
            "verified"
        }
        registry.catalogPolicy = { ToolSchemaRules.criteriaFor(owner) }
        val c = turn()
        val marker = "REVIEW_MARK"
        for (raw in listOf(
            """{"code":"$marker"}""",
            """{"server_id":"demo","server_id":"$marker"}""",
            """{"server_id":null}""",
            """{"server_id":"https://$marker"}""",
            "{broken$marker",
        )) {
            val guarded = ToolDataPrivacy.forDispatch(io.zer0.ai.core.ToolCall("call", name, raw))
            check(marker !in guarded.arguments && ToolDataPrivacy.rejectsArguments(name, guarded.arguments))
            check(marker !in ToolDataPrivacy.safeArgumentsForPersistence(name, raw))
            check(marker !in io.zer0.muse.ui.chat.sanitizeApprovalJson(name, raw))
            check(marker !in io.zer0.muse.ui.chat.sanitizeApprovalPreview(name, raw))
            check(registry.executeFromJson(name, raw, c).startsWith("Error:"))
        }
        check(registry.executeFromJson(name, """{"server_id":"other"}""", c).startsWith("Error:"))
        check(registry.executeFromJson(name, "{}", c.copy(assistantId = "other")).startsWith("Error:"))
        check(executed == 0)
        check(registry.executeFromJson(name, """{"server_id":"demo"}""", c) == "verified")
        registry.catalogPolicy = { ToolSchemaRules.criteriaFor(owner, setOf(name)) }
        check(registry.executeFromJson(name, "{}", c).startsWith("Error:"))
        check(executed == 1)
    }

    @Test
    fun noReceiptCannotAttestDeletionAndQuotesRemainIntact() {
        val receipts = MemoryReceipts(app)
        val claim = "已删除记忆 7"
        check(claim !in receipts.finish("删除记忆 7", claim))
        check(receipts.finish("请举例说明删除记忆怎么说", claim) == claim)
        check(receipts.finish("删除记忆 7", "“$claim”") == "“$claim”")
    }

    @Test
    fun restoreAndPinNeedReceiptsButExamplesAndOrdinaryAnswersSurvive() {
        val receipts = MemoryReceipts(app)
        for ((phrase, expected) in mapOf("恢复记忆 7" to "restore_memory", "置顶记忆 7" to "pin_memory", "取消置顶记忆 7" to "unpin_memory")) {
            check(MemoryActions.preferred(phrase) == expected)
            check(MemoryActions.skipExtraction(phrase))
            check("已$phrase" !in receipts.finish(phrase, "已$phrase"))
            check(receipts.finish("请翻译这句话：$phrase", "已$phrase") == "已$phrase")
        }
        check(MemoryActions.blocked("delete_memory", "恢复记忆 7") != null)
        check(receipts.finish("恢复窗口大小", "已恢复窗口大小") == "已恢复窗口大小")
    }

    @Test
    fun remoteArgumentsAreCheckedBeforePreviewAndRecovery() {
        val name = "mcp_demo__send"
        val marker = "REVIEW_MARK"
        for (raw in listOf(
            """{"nested":{"otp":"$marker"}}""",
            """{"nested":{"o\u0074p":"$marker"}}""",
            """{"url":"https://example.invalid/path?q=$marker"}""",
            """{"note":"https:\/\/example.invalid\/login?ticket=$marker"}""",
            """{"payload":"{\"access_token\":\"$marker\"}"}""",
        )) {
            check(marker !in ToolDataPrivacy.forDispatch(io.zer0.ai.core.ToolCall("call", name, raw)).arguments)
            check(marker !in ToolDataPrivacy.safeArgumentsForPersistence(name, raw))
            check(marker !in io.zer0.muse.ui.chat.sanitizeApprovalJson(name, raw))
            check(marker !in io.zer0.muse.ui.chat.sanitizeApprovalPreview(name, raw))
        }
        val result = """{"payload":"{\"access_token\":\"$marker\"}"}"""
        check(marker !in ToolDataPrivacy.safeResultForPersistence(name, result))
        check(marker !in io.zer0.muse.ui.chat.sanitizeApprovalPreview(name, "{broken $marker"))
        val safe = """{"status":"ready"}"""
        check(ToolDataPrivacy.forDispatch(io.zer0.ai.core.ToolCall("call", name, safe)).arguments == safe)
        check(ToolDataPrivacy.safeArgumentsForPersistence(name, safe) == safe)
    }

    @After
    fun close() {
        provider.releaseAll()
        summaries.close()
    }

    private fun turn(owner: String = "default", space: String = "work"): ToolExecutionContext {
        val ticket = checkNotNull(ConversationMemoryAuthorization.capture(owner, "session"))
        val current = assembler.captureMemorySources(owner, space, true)
        return ToolExecutionContext(
            owner.takeUnless { it == "default" } ?: "main",
            space,
            owner,
            "session",
            mayExecute = { true },
            toolCallId = "call",
            requestUserMessageId = "user",
            mayUseMemory = { ticket.isCurrent() && current() },
        )
    }

    private suspend fun save(c: ToolExecutionContext, text: String): Long {
        val receipt = saveMemoryViaUseCases(cases, c, mapOf("content" to text))
        check(receipt.startsWith("Saved")) { receipt }
        return receipt.substringAfter("id: ").substringBefore(")").toLong()
    }

    private suspend fun approved(name: String, args: Map<String, String>, c: ToolExecutionContext): ToolExecutionContext {
        val plan = actions.preview(name, args, c)
        check(plan is SettingsProposalOutcome.Proposal) { plan.toString() }
        return c.copy(settingsChangeApproval = plan.approval)
    }

    @Test
    fun sourceTicketFollowsOnlyTheCommittingTurnAndDurableRow() = runBlocking {
        val c = turn()
        val id = save(c, "音乐偏好古典")
        check(id == save(c, "音乐偏好古典"))
        val other = save(c, "颜色偏好蓝色")
        val before = turn()
        val current = checkNotNull(c.mayUseMemory)
        val ops = cases.factTools(c.scopeKey(), current)
        val initial = ops.detail(id)
        val ambiguous = registry.executeFromJson("delete_memory", """{"match":"偏好"}""", c)
        check("Error:" in ambiguous && "candidates=" in ambiguous && "$id" in ambiguous && "$other" in ambiguous)
        check(ops.stats().current == 2)
        val args = mapOf("id" to "$id", "version" to initial.version, "content" to "音乐偏好爵士")
        check(actions.execute("update_memory", args, c).startsWith("Updated"))
        check(before.mayUseMemory?.invoke() == false && current())
        check(actions.execute("update_memory", args, c).startsWith("Error:"))
        check(ops.detail(id).fact.fact == "音乐偏好爵士")
        check(actions.execute("delete_memory", args, c).startsWith("Error:"))
        val delete = mapOf("id" to "$other", "version" to ops.detail(other).version)
        check(actions.execute("delete_memory", delete, c).startsWith("Deleted"))
        check(current())
        check(actions.execute("delete_memory", delete, c).startsWith("Error:"))
        provider.release("default")
        val store = provider.getFactStore("default")
        check(store.getByScopeAndSpace("main", "work").single().let { it.id == id && it.fact == "音乐偏好爵士" })
        check("颜色偏好蓝色" in store.getTombstones("main", "work"))
        check(!current())
    }

    @Test
    fun exactRevisionAcrossPageBoundaryAndApprovalInvalidation() = runBlocking {
        val c = turn()
        val id = save(c, "当前正文")
        val other = save(c, "其他事实")
        val ops = cases.factTools(c.scopeKey(), checkNotNull(c.mayUseMemory))
        val dao = provider.getFactDb("default").factRevisionDao()
        suspend fun revision(old: String, owner: Long = id, next: String = "新正文") = dao.insert(
            FactRevisionEntity(
                factId = owner,
                oldContent = old,
                newContent = next,
                changedAt = "2026-01-01T00:00:00Z",
                reason = "correction",
            ),
        )
        val foreign = revision("另一条", other)
        val empty = revision("")
        val metadata = revision("相同", next = "相同")
        repeat(72) { revision("合成旧文$it") }
        suspend fun args(row: Long) = mapOf("id" to "$id", "version" to ops.detail(id).version, "revision_id" to "$row")
        val name = "restore_memory"
        for (index in listOf(70, 50, 49)) {
            val row = ops.history(id, index, 1).single()
            val request = args(row.id)
            val approval = approved(name, request, c)
            val receipt = actions.execute(name, request, approval)
            check(receipt.startsWith("Restored")) { "offset=$index $receipt" }
            check(ops.detail(id).fact.fact == row.oldContent)
            check(actions.execute(name, request, approval).startsWith("Error:"))
        }
        val original = ops.detail(id)
        for (invalid in listOf(foreign, empty, metadata)) {
            check(actions.preview(name, args(invalid), c) is SettingsProposalOutcome.Denied)
        }
        val request = args(ops.history(id, 53, 1).single().id)
        check(actions.preview(name, request, turn(space = "other")) is SettingsProposalOutcome.Denied)
        val alpha = turn("alpha")
        val collision = save(alpha, "另一个助手的事实")
        check(collision == id)
        check(actions.preview(name, request, alpha) is SettingsProposalOutcome.Denied)
        val wrong = approved(name, request, c)
        check(actions.execute(name, request, wrong.copy(sessionId = "other")).startsWith("Error:"))
        check(actions.execute(name, request + ("revision_id" to "$foreign"), wrong).startsWith("Error:"))
        check(actions.execute(name, request, wrong).startsWith("Error:"))
        val expired = approved(name, request, c)
        checkNotNull(expired.settingsChangeApproval).withdraw()
        check(actions.execute(name, request, expired).startsWith("Error:"))
        check(original == ops.detail(id))
        val stale = approved(name, request, c)
        val revised = ops.revise(id, original.version, "外部已更新")
        check(actions.execute(name, request, stale).startsWith("Error:"))
        check(ops.detail(id) == revised)
        val latest = args(ops.history(id, 60, 1).single().id)
        val revoked = approved(name, latest, c)
        ConversationMemoryAuthorization.changeSession("session") { }
        check(actions.execute(name, latest, revoked).startsWith("Error:"))
        check(provider.getFactStore("default").getById(id)?.fact == "外部已更新")
        check(provider.getFactStore("alpha").getById(id)?.fact == "另一个助手的事实")
    }

    @Test
    fun oneTimePlanAndReadOnlyTurnCannotBeBypassed() = runBlocking {
        val c = turn()
        check(pinMemoryViaUseCases(cases, c, mapOf("content" to "合成置顶")).startsWith("Pinned"))
        check(unpinMemoryViaUseCases(cases, c, mapOf("keyword" to "合成置顶")).startsWith("Unpinned"))
        check(unpinMemoryViaUseCases(cases, c, mapOf("keyword" to "合成置顶")).startsWith("Error:"))
        val first = save(c, "早餐常吃玉米")
        val second = save(c, "午餐常吃面条")
        val readOnly = c.copy(memoryUserText = "只列重复项，先别删")
        val history = ConversationMemoryHistory()
        check(
            history.record(
                "session", c.scopeKey(), checkNotNull(ConversationMemoryAuthorization.capture("default", "session")),
                UIMessage(role = MessageRole.USER, content = checkNotNull(readOnly.memoryUserText)),
                UIMessage(role = MessageRole.ASSISTANT, content = "合成回复"),
            ) == null,
        )
        check(history.current("session") == null)
        check("count=0" in registry.executeFromJson("find_duplicate_memories", "{}", readOnly))
        check("facts=2" in registry.executeFromJson("memory_statistics", "{}", c))
        check("count=1" in registry.executeFromJson("list_memories", """{"offset":1,"limit":1}""", c))
        check("type=fact" in registry.executeFromJson("get_memory", """{"id":$first}""", c))
        check("count=" in registry.executeFromJson("memory_history", """{"id":$first}""", c))
        check("Experience" in registry.executeFromJson("list_memories", """{"type":"guide"}""", c))
        check("Error:" in registry.executeFromJson("list_memories", """{"assistant_id":"alpha"}""", c))
        check("Error:" in registry.executeFromJson("list_memories", "{}", c.copy(isSubagentContext = true)))
        val args = mapOf("ids" to "$first,$second", "content" to "早餐吃玉米，午餐吃面条")
        val merge = "merge_memories"
        check(actions.preview(merge, args, readOnly) is SettingsProposalOutcome.Denied)
        check(actions.preview("organize_memories", emptyMap(), c) is SettingsProposalOutcome.Denied)
        check(actions.execute(merge, args, c).startsWith("Error:"))
        val approved = approved(merge, args, c)
        check(actions.execute(merge, args, approved).startsWith("Merged"))
        check(actions.execute(merge, args, approved).startsWith("Error:"))
        val compile = "compile_memories"
        val compileApproval = approved(compile, emptyMap(), c)
        check(actions.execute(compile, emptyMap(), compileApproval).startsWith("Compiled"))
        check(actions.execute(compile, emptyMap(), compileApproval).startsWith("Error:"))
    }
}
