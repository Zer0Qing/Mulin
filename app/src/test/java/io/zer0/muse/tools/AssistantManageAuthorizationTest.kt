package io.zer0.muse.tools

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.data.assistant.AssistantDao
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class AssistantManageAuthorizationTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Context>()
        settingsChangeProposalLedger.clear()
    }

    @Test
    fun createRejectsAuthorizationFieldsAndWritesOnlySafeDefaults() = runBlocking {
        val store = FakeAssistantStore(AssistantEntity(id = "caller", name = "Caller", toolIdsJson = """["tool-a"]"""))
        val repository = AssistantRepository(store.dao, context)
        val registry = ToolRegistry(context).also { AssistantManageTools(repository).register(it) }
        val execution = execution()

        for ((key, value) in listOf(
            "toolIdsJson" to """["tool-a"]""",
            "tool_ids" to "tool-a",
            "skillIdsJson" to """["skill-a"]""",
            "skill_ids" to "skill-a",
            "mcpServerIdsJson" to """["mcp-a"]""",
            "mcp_server_ids" to "mcp-a",
            "modelId" to "paid-model",
            "providerId" to "paid-provider",
            "reasoningLevel" to "HIGH",
            "temperature" to "1.0",
            "knowledgeBaseIdsJson" to """["kb"]""",
            "enabled" to "true",
        )) {
            val payload = buildJsonObject {
                put("name", "New Assistant")
                put("system_prompt", "synthetic")
                put(key, value)
            }.toString()
            val result = registry.executeFromJson("assistant_manage_create", payload, execution)
            assertTrue("应拒绝授权字段 $key: $result", result.contains("\"ok\":false"))
            assertTrue(result.contains(AssistantManageTools.AUTHORIZATION_FIELDS_REJECTED))
            assertEquals(0, store.writes)
        }

        val okPayload = buildJsonObject {
            put("name", "Safe Assistant")
            put("system_prompt", "synthetic")
            put("assistant_id", "new-safe")
        }.toString()
        val created = registry.executeFromJson("assistant_manage_create", okPayload, execution)
        assertTrue(created.contains("\"ok\":true"))
        assertEquals(1, store.inserts)
        assertEquals(0, store.upserts)
        val row = store.rows.getValue("new-safe")
        assertEquals("Safe Assistant", row.name)
        assertEquals("synthetic", row.systemPrompt)
        // 新建助手不继承调用方授权，也不以空数组表示「全部」：显式最小权限。
        assertEquals(repository.serializeStringList(AssistantManageTools.MINIMAL_TOOL_IDS), row.toolIdsJson)
        assertEquals(repository.serializeStringList(AssistantManageTools.MINIMAL_SKILL_IDS), row.skillIdsJson)
        assertEquals(listOf("find_tools"), repository.parseToolIds(row))
        assertEquals(listOf("unresolved:assistant-manage-none"), repository.parseSkillIds(row))
        assertEquals("[]", row.mcpServerIdsJson)
        assertEquals(null, row.modelId)
        assertEquals(null, row.providerId)
        assertEquals("AUTO", row.reasoningLevel)

        // 实际下发规则：只开放 find_tools，其他工具与全部技能（包括占位本身）都不可用。
        val criteria = ToolSchemaRules.criteriaFor(row)
        assertTrue(ToolSchemaRules.localSelected("find_tools", criteria))
        assertFalse(ToolSchemaRules.localSelected("web_search", criteria))
        assertFalse(ToolSchemaRules.localSelected("assistant_manage_create", criteria))
        assertFalse(ToolSchemaRules.localSelected("assistant_manage_delete", criteria))
        assertFalse(
            ToolSchemaRules.localSelected(
                "assistant_manage_delete",
                ToolSchemaRules.criteriaFor(AssistantEntity(id = "default", name = "Default")),
            ),
        )
        assertFalse(ToolSchemaRules.localSelected("mcp_any__tool", criteria.copy(mcpServerIds = setOf("any"))))
        val localNames = setOf("find_tools", "web_search", "assistant_manage_create")
        assertTrue(row.skillIdsJson.contains(ToolSchemaRules.UNRESOLVED_SKILL_PREFIX))
        assertFalse(ToolSchemaRules.skillSelected(repository.parseSkillIds(row).single(), localNames, criteria))
        assertFalse(ToolSchemaRules.skillSelected("synthetic_skill", localNames, criteria))
        assertFalse(ToolSchemaRules.skillSelected("unresolved:other", localNames, criteria))

        // 用户在助手设置页恢复：工具页初始选项非空（落在「指定工具」页签），可切回「使用默认工具」保存空列表；
        // 技能页可点「恢复默认」保存空列表；空列表才回到默认全集语义。
        val restoredTools = repository.serializeStringList(emptyList())
        val restoredSkills = repository.serializeStringList(emptyList())
        assertTrue(
            ToolSchemaRules.localSelected(
                "web_search",
                ToolSchemaRules.criteriaFor(row.copy(toolIdsJson = restoredTools, skillIdsJson = restoredSkills)),
            ),
        )
        assertTrue(
            ToolSchemaRules.skillSelected(
                "synthetic_skill",
                localNames,
                ToolSchemaRules.criteriaFor(row.copy(toolIdsJson = restoredTools, skillIdsJson = restoredSkills)),
            ),
        )
        assertTrue(
            ToolSchemaRules.skillSelected(
                "synthetic_skill",
                localNames,
                ToolSchemaRules.criteriaFor(row.copy(skillIdsJson = repository.serializeStringList(listOf("synthetic_skill")))),
            ),
        )
    }

    @Test
    fun createIsAtomicAndNeverOverwritesAnExistingAssistant() = runBlocking {
        val existing = AssistantEntity(id = "race", name = "Existing", systemPrompt = "keep", toolIdsJson = "[\"web_search\"]")
        val store = FakeAssistantStore(AssistantEntity(id = "default", name = "Default"))
        // 模拟竞态：检查之后、写入之前另一路写入了同一 id。
        store.beforeInsertIgnore = {
            store.rows[existing.id] = existing
        }
        val repository = AssistantRepository(store.dao, context)
        val registry = ToolRegistry(context).also { AssistantManageTools(repository).register(it) }
        val payload = buildJsonObject {
            put("name", "Racer")
            put("system_prompt", "overwrite")
            put("assistant_id", "race")
        }.toString()
        val result = registry.executeFromJson("assistant_manage_create", payload, execution())
        assertTrue(result.contains("\"ok\":false"))
        assertEquals(0, store.inserts)
        assertEquals(0, store.upserts)
        assertEquals(0, store.writes)
        assertEquals(existing, store.rows.getValue("race"))

        // 已存在时直接走 insertIgnore 冲突返回，不做先查后写。
        store.beforeInsertIgnore = {}
        val duplicate = registry.executeFromJson("assistant_manage_create", payload, execution())
        assertTrue(duplicate.contains("\"ok\":false"))
        assertTrue(duplicate.contains("已存在"))
        assertEquals(existing, store.rows.getValue("race"))
        assertEquals(0, store.writes)
    }

    @Test
    fun updatePersonaRejectsAuthorizationFieldsEvenWithApprovedProposal() = runBlocking {
        val oldPrompt = "synthetic-alpha"
        val store = FakeAssistantStore(
            AssistantEntity(id = "target", name = "Target", systemPrompt = oldPrompt, toolIdsJson = """["tool-a"]"""),
        )
        val repository = AssistantRepository(store.dao, context)
        val registry = ToolRegistry(context).also { AssistantManageTools(repository).register(it) }
        val callId = "call-auth-field"
        val execution = execution(callId)
        val outcome = AssistantManageTools.preparePersonaUpdateApproval(
            repository,
            mapOf("assistant_id" to "target", "system_prompt" to "synthetic-beta"),
            callId,
            execution,
        )
        val approval = requireNotNull(outcome as? SettingsProposalOutcome.Proposal).approval

        for (key in listOf("toolIdsJson", "skillIdsJson", "mcpServerIdsJson", "modelId", "providerId", "reasoningLevel")) {
            val payload = buildJsonObject {
                put("assistant_id", "target")
                put("system_prompt", "synthetic-beta")
                put(key, "[]")
            }.toString()
            val result = registry.executeFromJson(
                AssistantManageTools.NAME_UPDATE_PERSONA,
                payload,
                execution.copy(settingsChangeApproval = approval),
            )
            assertTrue("应拒绝更新夹带 $key: $result", result.contains("\"ok\":false"))
            assertEquals(0, store.writes)
            assertEquals(oldPrompt, store.rows.getValue("target").systemPrompt)
            assertEquals("""["tool-a"]""", store.rows.getValue("target").toolIdsJson)
        }
    }

    @Test
    fun deleteIsDeniedForModelEvenInTrustedContext() = runBlocking {
        val store = FakeAssistantStore(AssistantEntity(id = "default", name = "Default"))
        store.rows["other"] = AssistantEntity(id = "other", name = "Other")
        val repository = AssistantRepository(store.dao, context)
        val registry = ToolRegistry(context).also { AssistantManageTools(repository).register(it) }
        val execution = execution()

        val payload = buildJsonObject { put("assistant_id", "other") }.toString()
        for (callContext in listOf(
            execution,
            // 无宿主确认凭据、仅声称可信/复用调用方人设的上下文同样拒绝。
            execution.copy(scope = "main", assistantId = "other"),
            execution.copy(assistantId = null, sessionId = null),
        )) {
            val result = registry.executeFromJson("assistant_manage_delete", payload, callContext)
            assertTrue(result.contains("\"ok\":false"))
            assertTrue(result.contains(AssistantManageTools.DELETE_REQUIRES_USER))
            // 明确可用的用户确认指引：长按/更多操作 → 删除 → 确认对话框。
            assertTrue(result.contains("长按"))
            assertTrue(result.contains("更多操作"))
            assertTrue(result.contains("删除确认对话框"))
        }
        // 模型参数无法指定删除通道或绕过确认。
        val spoofed = buildJsonObject {
            put("assistant_id", "other")
            put("confirmed", "true")
        }.toString()
        val spoofedResult = registry.executeFromJson("assistant_manage_delete", spoofed, execution)
        assertTrue(spoofedResult.contains("\"ok\":false"))
        assertFalse(store.rows.containsKey("missing"))
        assertTrue(store.rows.containsKey("other"))
        assertEquals(0, store.deletes)
        assertEquals(0, store.writes)
        // 工具仍以旧名称暴露给模型，由模型转述用户确认指引。
        val def = registry.listTools().single { it.name == "assistant_manage_delete" }
        assertTrue(def.description.contains("长按"))
        assertTrue(def.description.contains("更多操作"))
        assertTrue(def.description.contains("删除确认对话框"))
    }

    private fun execution(callId: String = "synthetic-call") = ToolExecutionContext(
        scope = "assistant",
        spaceId = "synthetic-space",
        assistantId = "synthetic-caller",
        sessionId = "synthetic-session",
        toolCallId = callId,
    )

    private class FakeAssistantStore(initial: AssistantEntity) {
        val rows = linkedMapOf(initial.id to initial)
        var writes = 0
        var deletes = 0
        var inserts = 0
        var upserts = 0
        var beforeInsertIgnore: () -> Unit = {}

        val dao: AssistantDao = requireNotNull(
            Proxy.newProxyInstance(
                AssistantDao::class.java.classLoader,
                arrayOf(AssistantDao::class.java),
            ) { proxy, method, args ->
                when (method.name) {
                    "observeAll" -> flowOf(rows.values.toList())
                    "getAll" -> rows.values.toList()
                    "getById" -> rows[args?.get(0) as? String]
                    "upsert" -> {
                        val assistant = args?.get(0) as? AssistantEntity
                            ?: throw UnsupportedOperationException("AssistantDao.upsert requires an entity")
                        writes++
                        upserts++
                        rows[assistant.id] = assistant
                        Unit
                    }
                    "insertIgnore" -> {
                        val assistant = args?.get(0) as? AssistantEntity
                            ?: throw UnsupportedOperationException("AssistantDao.insertIgnore requires an entity")
                        beforeInsertIgnore()
                        if (rows.containsKey(assistant.id)) {
                            -1L
                        } else {
                            writes++
                            inserts++
                            rows[assistant.id] = assistant
                            1L
                        }
                    }
                    "delete" -> {
                        val assistant = args?.get(0) as? AssistantEntity
                        deletes++
                        if (assistant != null) rows.remove(assistant.id)
                        Unit
                    }
                    "deleteById" -> {
                        deletes++
                        rows.remove(args?.get(0) as? String)
                        Unit
                    }
                    "toString" -> "FakeAssistantDao"
                    "hashCode" -> System.identityHashCode(proxy)
                    "equals" -> proxy === args?.get(0)
                    else -> throw UnsupportedOperationException("Unexpected AssistantDao.${method.name}")
                }
            } as? AssistantDao,
        ) { "AssistantDao proxy was not created" }
    }
}
