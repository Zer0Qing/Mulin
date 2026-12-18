package io.zer0.muse.tools

import android.Manifest
import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.mockk
import io.zer0.muse.automation.core.AutomationManager
import kotlinx.coroutines.test.runTest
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/**
 * 工具目录、可见集与按需装载的复合接线。
 *
 * 同一宿主会话可能同时运行多个后台任务；任务作用域必须用真实的会话、助手和任务 id
 * 分开存放。撤权或换目录后，旧的装载记录不能继续占位，隐身工具和被禁用工具的名称、
 * 参数也不能出现在返回给模型的文本里。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ToolWireCompositeTest {

    private val sessionId = "wire-session-real"
    private val assistantA = "wire-assistant-a"
    private val assistantB = "wire-assistant-b"
    private val taskA = "wire-task-a"
    private val taskB = "wire-task-b"

    private lateinit var context: Context
    private lateinit var registry: ToolRegistry

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        registry = ToolRegistry(context, screenAutomationEnabled = { true })
        registry.permissionStatusProvider = {
            ToolPermissionStatus(accessibility = true, shellTier = true, termux = true)
        }
        SessionToolLoadRegistry.clear(sessionId)
    }

    @After
    fun tearDown() {
        registry.clearVisibleTools(sessionId)
        SessionToolLoadRegistry.clear(sessionId)
    }

    private fun taskContext(assistantId: String, taskId: String): ToolExecutionContext = ToolExecutionContext(
        scope = "main",
        spaceId = "default",
        assistantId = assistantId,
        sessionId = sessionId,
        taskId = taskId,
        isSubagentContext = true,
    )

    private fun hostContext(assistantId: String): ToolExecutionContext = ToolExecutionContext(
        scope = "main",
        spaceId = "default",
        assistantId = assistantId,
        sessionId = sessionId,
    )

    private fun registerTools() {
        listOf(
            ToolRegistry.ToolDef("alpha_tool", "alpha private", emptyMap(), riskLevel = ToolRiskLevel.SAFE),
            ToolRegistry.ToolDef("beta_tool", "beta private", emptyMap(), riskLevel = ToolRiskLevel.SAFE),
            ToolRegistry.ToolDef("shared_tool", "shared fixture", emptyMap(), riskLevel = ToolRiskLevel.SAFE),
            ToolRegistry.ToolDef(
                "approval_only_tool",
                "approval fixture",
                mapOf("api_key" to "secret parameter"),
                riskLevel = ToolRiskLevel.SAFE,
            ),
            ToolRegistry.ToolDef(
                "compat_alias",
                "compatibility alias",
                emptyMap(),
                riskLevel = ToolRiskLevel.SAFE,
                hiddenFromSchema = true,
            ),
            ToolRegistry.ToolDef(AppUiVisibilityTool.NAME, "foreground ui", emptyMap(), riskLevel = ToolRiskLevel.SAFE),
        ).forEach { def -> registry.register(def) { "" } }
    }

    private fun automation(): AutomationManager {
        val manager = mockk<AutomationManager>(relaxed = true)
        coEvery { manager.refreshPermissions() } returns AutomationManager.PermissionState(
            accessibilityEnabled = true,
            shellEnabled = false,
            rootEnabled = false,
        )
        return manager
    }

    @Test
    fun `same session tasks keep loads and revocation isolated`() = runTest {
        registerTools()
        val ctxA = taskContext(assistantA, taskA)
        // 同一助手在同一会话并发两个任务，只有 taskId 不同：隔离必须由任务作用域提供。
        val ctxB = taskContext(assistantA, taskB)
        val keyA = requireNotNull(toolScopeKey(sessionId, ctxA))
        val keyB = requireNotNull(toolScopeKey(sessionId, ctxB))
        assertEquals("$sessionId$TOOL_SCOPE_SEPARATOR$taskA", keyA)
        assertEquals("$sessionId$TOOL_SCOPE_SEPARATOR$taskB", keyB)
        assertNotEquals("同一会话的两个任务必须有独立作用域", keyA, keyB)

        val criteriaA = ToolSchemaRules.Criteria(configuredToolIds = setOf("alpha_tool", "shared_tool"))
        val criteriaB = ToolSchemaRules.Criteria(configuredToolIds = setOf("beta_tool", "shared_tool"))
        registry.setVisibleTools(keyA, setOf("alpha_tool", "shared_tool", AppUiVisibilityTool.NAME), criteriaA)
        registry.setVisibleTools(keyB, setOf("beta_tool", "shared_tool"), criteriaB)

        assertTrue(FindToolsTool.execute(mapOf("query" to "shared"), registry, ctxA).startsWith("Matched "))
        assertTrue(FindToolsTool.execute(mapOf("query" to "shared"), registry, ctxB).startsWith("Matched "))
        assertEquals("同名工具在两个任务各自装载", setOf("shared_tool"), SessionToolLoadRegistry.loadedFor(keyA))
        assertEquals(setOf("shared_tool"), SessionToolLoadRegistry.loadedFor(keyB))

        assertTrue(FindToolsTool.execute(mapOf("query" to "alpha"), registry, ctxA).startsWith("Matched "))
        assertTrue(FindToolsTool.execute(mapOf("query" to "beta"), registry, ctxB).startsWith("Matched "))
        assertEquals(setOf("alpha_tool", "shared_tool"), SessionToolLoadRegistry.loadedFor(keyA))
        assertEquals(setOf("beta_tool", "shared_tool"), SessionToolLoadRegistry.loadedFor(keyB))
        assertTrue("任务装载不能写进宿主会话", SessionToolLoadRegistry.loadedFor(sessionId).isEmpty())

        val manager = automation()
        val statusA = ToolStatusTool.execute(mapOf("detail" to "full"), registry, manager, executionContext = ctxA)
        assertTrue(statusA.contains("alpha_tool"))
        assertTrue(statusA.contains("shared_tool"))
        assertFalse("任务 A 不能看到任务 B 的工具", statusA.contains("beta_tool"))
        assertFalse("任务上下文不能看到前台界面工具", statusA.contains(AppUiVisibilityTool.NAME))
        assertFalse("隐身工具名不得出现", statusA.contains("compat_alias"))
        assertFalse("未授权工具名不得出现", statusA.contains("approval_only_tool"))
        assertFalse("未授权参数不得出现", statusA.contains("api_key") || statusA.contains("secret parameter"))

        registry.setVisibleTools(
            keyA,
            setOf("shared_tool"),
            ToolSchemaRules.Criteria(configuredToolIds = setOf("shared_tool"), deniedToolNames = setOf("alpha_tool")),
        )
        assertEquals("撤权后旧装载不能继续占位", setOf("shared_tool"), SessionToolLoadRegistry.loadedFor(keyA))
        assertEquals("任务 B 不受任务 A 撤权影响", setOf("beta_tool", "shared_tool"), SessionToolLoadRegistry.loadedFor(keyB))
        assertTrue("宿主会话仍未被污染", SessionToolLoadRegistry.loadedFor(sessionId).isEmpty())

        registry.setVisibleTools(
            keyA,
            emptySet(),
            ToolSchemaRules.Criteria(deniedToolNames = setOf("alpha_tool", "shared_tool")),
        )
        assertTrue("任务 A 全部撤权后装载清空", SessionToolLoadRegistry.loadedFor(keyA).isEmpty())
        assertEquals("任务 B 的同名装载保留", setOf("beta_tool", "shared_tool"), SessionToolLoadRegistry.loadedFor(keyB))
        assertTrue(
            "任务 B 仍能检索同名工具",
            FindToolsTool.execute(mapOf("query" to "shared"), registry, ctxB).startsWith("Matched "),
        )

        val denied = FindToolsTool.execute(mapOf("query" to "alpha"), registry, ctxA)
        assertFalse("被禁用工具名不得回显", denied.contains("alpha_tool"))
        assertTrue("应说明是审批策略禁用", denied.contains("disabled"))

        val hidden = FindToolsTool.execute(mapOf("query" to "compat"), registry, ctxA)
        assertFalse("隐身工具名不得回显", hidden.contains("compat_alias"))
        assertTrue("任务只拿到本作用域的匹配提示", hidden.startsWith("No tools matched"))

        val unauthorized = FindToolsTool.execute(mapOf("query" to "approval"), registry, ctxA)
        assertFalse("未授权工具名不得回显", unauthorized.contains("approval_only_tool"))
        assertFalse("未授权参数名不得回显", unauthorized.contains("api_key"))
        assertFalse("未授权参数说明不得回显", unauthorized.contains("secret parameter"))

        val host = hostContext(assistantA).copy(
            appUiVisibility = AppUiVisibilityAccess(current = { true }),
        )
        registry.setVisibleTools(
            sessionId,
            setOf("shared_tool", AppUiVisibilityTool.NAME),
            criteriaA.copy(allowsAppUiVisibility = true),
        )
        assertTrue(FindToolsTool.execute(mapOf("query" to "shared"), registry, host).startsWith("Matched "))
        assertEquals(setOf("shared_tool"), SessionToolLoadRegistry.loadedFor(sessionId))
        val hostStatus = ToolStatusTool.execute(mapOf("detail" to "full"), registry, manager, executionContext = host)
        assertTrue("前台正常调用仍应看到共享工具", hostStatus.contains("shared_tool"))
        assertTrue("前台上下文可看到界面工具", hostStatus.contains(AppUiVisibilityTool.NAME))

        registry.clearVisibleTools(sessionId)
        assertNull(registry.visibleTools(sessionId))
        assertTrue(SessionToolLoadRegistry.loadedFor(keyB).isEmpty())
    }

    @Test
    fun `unscoped calls keep working without listing names`() = runTest {
        registerTools()
        val manager = automation()
        val status = ToolStatusTool.execute(mapOf("detail" to "full"), registry, manager)
        assertTrue("无上下文仍应返回通道段", status.contains("工具通道条件"))
        assertFalse("无上下文不得列出会话内工具", status.contains("alpha_tool"))
        assertFalse("无上下文不得列出界面工具", status.contains(AppUiVisibilityTool.NAME))

        val legacySession = "wire-legacy-session"
        SessionToolLoadRegistry.clear(legacySession)
        val legacy = FindToolsTool.execute(mapOf("query" to "alpha"), registry, hostContext(assistantA).copy(sessionId = legacySession))
        assertTrue("未登记可见集的旧调用仍可检索", legacy.startsWith("Matched "))
        assertEquals(setOf("alpha_tool"), SessionToolLoadRegistry.loadedFor(legacySession))
        SessionToolLoadRegistry.clear(legacySession)
    }

    @Test
    fun `assistant switch prunes loads instead of reusing the previous catalog`() = runTest {
        registerTools()
        val criteriaA = ToolSchemaRules.Criteria(configuredToolIds = setOf("shared_tool"))
        val criteriaB = ToolSchemaRules.Criteria(configuredToolIds = setOf("beta_tool"))
        val hostA = hostContext(assistantA)
        val hostB = hostContext(assistantB)

        registry.setVisibleTools(sessionId, setOf("shared_tool"), criteriaA)
        assertTrue(FindToolsTool.execute(mapOf("query" to "shared"), registry, hostA).startsWith("Matched "))
        assertEquals(setOf("shared_tool"), SessionToolLoadRegistry.loadedFor(sessionId))

        registry.setVisibleTools(sessionId, setOf("beta_tool"), criteriaB)
        assertTrue("换助手后旧目录的装载不能继续占位", SessionToolLoadRegistry.loadedFor(sessionId).isEmpty())
        val switched = FindToolsTool.execute(mapOf("query" to "shared"), registry, hostB)
        assertFalse("旧助手的工具不能在新助手下被回显", switched.contains("shared_tool"))

        assertTrue(FindToolsTool.execute(mapOf("query" to "beta"), registry, hostB).startsWith("Matched "))
        assertEquals(setOf("beta_tool"), SessionToolLoadRegistry.loadedFor(sessionId))

        registry.setVisibleTools(sessionId, setOf("shared_tool"), criteriaA)
        assertTrue("切回原助手也不能复用另一助手的装载", SessionToolLoadRegistry.loadedFor(sessionId).isEmpty())
        assertTrue(FindToolsTool.execute(mapOf("query" to "shared"), registry, hostA).startsWith("Matched "))
        assertEquals(setOf("shared_tool"), SessionToolLoadRegistry.loadedFor(sessionId))
        SessionToolLoadRegistry.clear(sessionId)
    }

    @Test
    fun `tool status permission probes are read on every call`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val shadow = shadowOf(app)

        shadow.denyPermissions(Manifest.permission.READ_CONTACTS)
        assertFalse(toolStatusRuntimePermissionChecks(context)[ToolRequirements.Channel.CONTACTS] ?: true)
        shadow.grantPermissions(Manifest.permission.READ_CONTACTS)
        assertTrue(toolStatusRuntimePermissionChecks(context)[ToolRequirements.Channel.CONTACTS] ?: false)
        shadow.denyPermissions(Manifest.permission.READ_CONTACTS)
        assertFalse(
            "撤权后下一次查询必须反映新状态",
            toolStatusRuntimePermissionChecks(context)[ToolRequirements.Channel.CONTACTS] ?: true,
        )
    }

    @Test
    fun `registrar passes live context and probes permissions inside the handler`() {
        val source = readSource("app/src/main/java/io/zer0/muse/tools/AgentToolsRegistrar.kt")
        val start = source.indexOf("registerOutcomeWithContext(ToolStatusTool.toolDef())")
        assertTrue("tool_status 必须走带上下文的注册通道", start >= 0)
        val end = source.indexOf("// Phase 1C", start)
        assertTrue("未找到 tool_status 注册段结束锚点", end > start)
        val handler = source.substring(start, end)
        assertTrue("必须把宿主执行上下文传给 tool_status", handler.contains("executionContext = executionContext"))
        assertTrue("权限探针必须在处理函数内读取", handler.contains("toolStatusRuntimePermissionChecks(context)"))
        assertFalse("权限探针不能在注册时定格", handler.contains("val runtimePermissionChecks"))
    }

    @Test
    fun `foreground visibility criteria keep approval denials without local search switch`() {
        val source = readSource("app/src/main/java/io/zer0/muse/data/agentbot/AgentStreamCoordinator.kt")
        val start = source.indexOf("private suspend fun buildHostToolset")
        assertTrue("未找到 buildHostToolset", start >= 0)
        val end = source.indexOf("private suspend fun executeForegroundHostTool", start)
        assertTrue("未找到 buildHostToolset 结束锚点", end > start)
        val body = source.substring(start, end)
        assertTrue(
            "可见性条件必须只保留真实审批禁用项",
            body.contains("val visibilityCriteria = criteria.copy(deniedToolNames = deniedToolNames)"),
        )
        assertTrue("setVisibleTools 必须收到筛选条件", body.contains("visibilityCriteria,"))
        assertFalse(
            "不能把叠加了本地搜索开关的 criteria 直接登记为可见性条件",
            body.contains("registry.setVisibleTools(sessionId, registeredDefs.map { it.name }.toSet() + enabledSkills.map { it.id })"),
        )
    }

    @Test
    fun `subagent runner assembles and queries with the task scope`() {
        val source = readSource("app/src/main/java/io/zer0/muse/tools/SubagentRunner.kt")
        val runStart = source.indexOf("private suspend fun runInternal")
        val capStart = source.indexOf("private suspend fun buildAgentCapabilities", runStart)
        assertTrue("未找到 runInternal 与 buildAgentCapabilities", runStart >= 0 && capStart > runStart)
        val runBody = source.substring(runStart, capStart)
        assertTrue(
            "任务装配必须计算任务作用域",
            runBody.contains("val toolScope = toolScopeKey(effectiveSessionId, params.toolExecutionContext)"),
        )
        assertTrue("任务装配必须把作用域传给能力构建", runBody.contains("scopeKey = toolScope"))
        assertTrue(
            "find_tools 查询差量必须读取任务作用域",
            runBody.contains("val loadedKey = if (tc.name == FindToolsTool.TOOL_NAME)") &&
                runBody.contains("toolScope") &&
                runBody.contains("SessionToolLoadRegistry.loadedFor(loadedKey)"),
        )

        val capEnd = source.indexOf("private fun buildAllowedToolDefinitions", capStart)
        assertTrue("未找到 buildAgentCapabilities 结束锚点", capEnd > capStart)
        val capBody = source.substring(capStart, capEnd)
        assertTrue("能力构建必须接受任务作用域", capBody.contains("scopeKey: String? = null"))
        assertTrue(
            "任务作用域优先于宿主会话键",
            capBody.contains("val sid = scopeKey?.takeIf { it.isNotBlank() } ?: sessionId?.takeIf { it.isNotBlank() }"),
        )
        assertTrue("可见集必须登记到作用域键", capBody.contains("toolRegistry.setVisibleTools("))
        assertTrue("可见集必须携带真实筛选条件", capBody.contains("criteria,"))
    }

    @Test
    fun `task identity is bound by the scheduler instead of a placeholder`() {
        val source = readSource("app/src/main/java/io/zer0/muse/data/agentbot/BotTaskScheduler.kt")
        assertTrue("会话身份必须来自任务来源会话", source.contains("sessionId = task.originSessionId"))
        assertTrue("助手身份必须来自任务绑定的助手", source.contains("assistantId = task.botId"))
        assertTrue("任务身份必须来自任务自身 id", source.contains("taskId = task.taskId"))
        assertFalse(
            "工具作用域不能退回子助手线程的占位身份",
            source.contains("sessionId = \"subagent_run\"") || source.contains("assistantId = \"passive_subagent\""),
        )
    }

    private fun readSource(relative: String): String {
        val moduleRelative = relative.removePrefix("app/")
        val candidates = listOf(
            File(relative),
            File(moduleRelative),
            File("../$relative"),
            File("../../$relative"),
        )
        return candidates.firstOrNull { it.isFile }?.readText() ?: error("找不到源文件: $relative")
    }
}
