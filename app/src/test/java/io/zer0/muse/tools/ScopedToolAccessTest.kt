package io.zer0.muse.tools

import android.app.Application
import android.content.Context
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.R
import io.zer0.muse.automation.core.AutomationManager
import io.zer0.muse.mcp.McpToolName
import io.zer0.muse.workspace.WorkspaceSessionBindingStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class ScopedToolAccessTest {
    private val session = "fixture-session"
    private lateinit var android: Context
    private lateinit var registry: ToolRegistry
    private val mcpName = McpToolName.registeredName("fixture-connector", "shared")

    @Before
    fun setUp() {
        android = RuntimeEnvironment.getApplication()
        val registryContext = mockk<Context>(relaxed = true)
        every { registryContext.applicationContext } returns android
        every { registryContext.getString(R.string.tools_retry_context_changed) } returns "fixture authorization changed"
        registry = ToolRegistry(registryContext)
    }

    @After
    fun tearDown() {
        registry.clearVisibleTools(session)
    }

    @Test
    fun missingTaskCatalogCannotBorrowHostNamesOrLoads() = runBlocking {
        val host = caller("host")
        val task = caller("task", "one")
        registry.register(definition("host_probe")) { "host result" }
        registry.register(definition("task_probe")) { "task result" }
        val hostPool = assemble(host, setOf("host_probe"))
        val before = FindToolsTool.execute(mapOf("query" to "host"), registry, task)
        assertFalse(before.contains("host_probe"))
        assertTrue(SessionToolLoadRegistry.loadedFor(requireNotNull(toolScopeKey(session, task))).isEmpty())
        val manager = mockk<AutomationManager>(relaxed = true)
        coEvery { manager.refreshPermissions() } returns AutomationManager.PermissionState()
        assertFalse(ToolStatusTool.execute(mapOf("detail" to "full"), registry, manager, executionContext = task).contains("host_probe"))

        val taskPool = assemble(task, setOf("task_probe"))
        assertTrue(FindToolsTool.execute(mapOf("query" to "task"), registry, task).contains("task_probe"))
        assertEquals(setOf("task_probe"), registry.requestLoadedTools(taskPool, task))
        assertTrue(registry.requestLoadedTools(hostPool, host).isEmpty())
        assertEquals(listOf("host_probe"), registry.activeRequestTools(hostPool, hostPool.definitions, host).map { it.name })
        assertEquals(listOf("task_probe"), registry.activeRequestTools(taskPool, taskPool.definitions, task).map { it.name })
    }

    @Test
    fun sameRegistrationNameAndSchemaDoNotCarryLoadOrCallAcrossReconnect() = runBlocking {
        val caller = caller("alpha")
        val registration = definition(mcpName).copy(
            category = "mcp", mcpOrigin = ToolRegistry.McpToolOrigin("fixture-connector", "shared", "fixture"),
        )
        var writes = 0
        assertTrue(registry.registerScopedJson(registration) { _, _ -> writes++; "first" })
        val old = assemble(caller, setOf(mcpName))
        assertTrue(FindToolsTool.execute(mapOf("query" to mcpName), registry, caller).contains("已加载"))
        val grants = SessionPermissionStore(android).also { it.resolveGrant = registry::sessionGrant }
        grants.allowToolForSession(session, mcpName)
        assertTrue(grants.isAllowedThisSession(session, mcpName))
        assertEquals("first", ToolRouteExecutionGuard(registry).executeFromJson(mcpName, "{}", old, caller))

        registry.unregisterMcpTools("fixture-connector")
        assertTrue(registry.registerScopedJson(registration) { _, _ -> writes++; "reopened" })
        assertFalse(grants.isAllowedThisSession(session, mcpName))
        assertTrue(registry.activeRequestTools(old, old.definitions, caller).isEmpty())
        assertFalse(FindToolsTool.execute(mapOf("query" to mcpName), registry, caller).startsWith("Matched "))
        assertTrue(ToolRouteExecutionGuard(registry).executeFromJson(mcpName, "{}", old, caller).startsWith("Error:"))
        val fresh = assemble(caller, setOf(mcpName))
        assertTrue(registry.requestLoadedTools(fresh, caller).isEmpty())
        assertEquals("reopened", ToolRouteExecutionGuard(registry).executeFromJson(mcpName, "{}", fresh, caller))
        assertEquals(2, writes)
    }

    @Test
    fun sameSessionSwitchRejectsPreviousAssistantEvenWithSameName() = runBlocking {
        val a = caller("alpha")
        val b = caller("beta")
        registry.register(definition("shared_probe")) { "ok" }
        val aPool = assemble(a, setOf("shared_probe"))
        assertTrue(FindToolsTool.execute(mapOf("query" to "shared"), registry, a).contains("已加载"))

        val bPool = assemble(b, setOf("shared_probe"))
        assertTrue(registry.requestLoadedTools(bPool, b).isEmpty())
        assertTrue(registry.activeRequestTools(aPool, aPool.definitions, a).isEmpty())
        assertFalse(FindToolsTool.execute(mapOf("query" to "shared"), registry, a).contains("shared_probe"))
        assertTrue(FindToolsTool.execute(mapOf("query" to "shared"), registry, b).contains("已加载"))
        assertEquals(setOf("shared_probe"), registry.requestLoadedTools(bPool, b))
    }

    @Test
    fun revocationReachesRequestAssemblyAndFinalDispatch() = runBlocking {
        val execution = caller("alpha")
        val criteria = criteria(execution, setOf(mcpName))
        var policy = criteria
        registry.catalogPolicy = { policy }
        var calls = 0
        assertTrue(registry.registerScopedJson(definition(mcpName).copy(
            category = "mcp", mcpOrigin = ToolRegistry.McpToolOrigin("fixture-connector", "shared", "fixture"),
        )) { _, _ -> calls++; "fixture" })
        val snapshot = assemble(execution, setOf(mcpName))
        FindToolsTool.execute(mapOf("query" to mcpName), registry, execution)
        assertEquals(setOf(mcpName), registry.requestLoadedTools(snapshot, execution))
        val grants = SessionPermissionStore(android).also { it.resolveGrant = registry::sessionGrant }
        grants.allowToolForSession(session, mcpName)
        assertTrue(grants.isAllowedThisSession(session, mcpName))

        policy = criteria.copy(mcpServerIds = emptySet())
        val actual = registry.activeRequestTools(snapshot, snapshot.definitions, execution)
        val request = ToolExposurePolicy.filterToolsForRequest(
            userText = "fixture",
            tools = actual,
            stickyToolNames = setOf(mcpName),
            authorizedToolNames = setOf(mcpName),
            loadedToolNames = registry.requestLoadedTools(snapshot, execution),
        )
        assertTrue(request.isEmpty())
        assertTrue(ToolRouteExecutionGuard(registry).executeFromJson(mcpName, "{}", snapshot, execution).startsWith("Error:"))
        assertEquals(0, calls)
        policy = criteria
        val rebound = assemble(execution, setOf(mcpName))
        assertTrue(registry.requestLoadedTools(rebound, execution).isEmpty())
        assertFalse(grants.isAllowedThisSession(session, mcpName))
    }

    @Test
    fun directoryBindingChangesFileDiscoveryWithoutGrantingNetworkOrDeviceAccess() = runBlocking {
        val execution = caller("alpha")
        registry.register(definition("read_file")) { "unexpected" }
        var networkCalls = 0
        registry.register(definition("open_url")) { networkCalls++; "fixture network handler" }
        val snapshot = assemble(execution, setOf("read_file", "open_url"))
        val binding = WorkspaceSessionBindingStore(android)
        assertTrue(binding.setAllowed(session, setOf("fixture-mount")))
        val file = FindToolsTool.execute(mapOf("query" to "read_file"), registry, execution)
        assertTrue(file.contains("目录授权"))
        assertFalse(registry.requestLoadedTools(snapshot, execution).contains("read_file"))
        assertTrue(ToolRouteExecutionGuard(registry).executeFromJson("read_file", "{}", snapshot, execution).contains("目录授权"))
        val args = mapOf("url" to "https://fixture.invalid")
        val networkDecision = ToolPermissionResolver.resolve(
            "open_url", ToolRiskLevel.HIGH, SessionPermissionMode.ASK, ToolApprovalPolicy.ALWAYS_DENY, args,
        )
        assertTrue(networkDecision is ToolApprovalState.Denied)
        assertTrue("open_url" in registry.activeRequestTools(snapshot, snapshot.definitions, execution).map { it.name })
        val networkAttempt = ToolRouteExecutionGuard(registry).executeFromJson(
            "open_url", """{"url":"https://fixture.invalid"}""", snapshot,
            execution.copy(mayExecute = { networkDecision.isExecutable }),
        )
        assertTrue(networkAttempt.startsWith("Error:"))
        assertEquals(0, networkCalls)
        val offlineChannel = mockk<AutomationManager>(relaxed = true)
        coEvery { offlineChannel.refreshPermissions() } returns AutomationManager.PermissionState()
        val status = ToolStatusTool.execute(mapOf("detail" to "full"), registry, offlineChannel, executionContext = execution)
        assertTrue(status.contains("网络请求按工具批准"))
        assertTrue(status.contains("设备操作另需对应通道许可"))
        assertTrue(status.contains("改用工作区工具"))
    }

    @Test
    fun largeConnectorDirectoryLoadsOnlyTheDiscoveredRegistration() = runBlocking {
        val execution = caller("alpha")
        val names = (1..12).map { McpToolName.registeredName("fixture-connector", "fixture$it") }
        registry.register(FindToolsTool.toolDef()) { "" }
        names.forEach { name -> registry.register(definition(name)) { "fixture" } }
        val snapshot = assemble(execution, names.toSet())
        suspend fun modelToolNames() = ToolExposurePolicy.filterToolsForRequest(
            userText = "fixture question",
            tools = registry.activeRequestTools(snapshot, snapshot.definitions, execution),
            stickyToolNames = names.toSet(),
            loadedToolNames = registry.requestLoadedTools(snapshot, execution),
        ).map { it.name }.toSet()
        assertEquals(setOf(FindToolsTool.TOOL_NAME), modelToolNames())
        val selected = names.last()
        FindToolsTool.execute(mapOf("query" to selected), registry, execution)
        assertEquals(setOf(FindToolsTool.TOOL_NAME, selected), modelToolNames())

        registry.register(definition(selected)) { "replaced" }
        assertEquals(setOf(FindToolsTool.TOOL_NAME), modelToolNames())
        val smallDirectory = assemble(execution, setOf(selected))
        assertTrue(ToolExposurePolicy.filterToolsForRequest("fixture", smallDirectory.definitions).any { it.name == selected })
    }

    @Test
    fun legacyNonTaskFindStillLoadsRegisteredTools() = runBlocking {
        registry.register(definition("legacy_probe")) { "ok" }
        val caller = caller("alpha")
        assertTrue(FindToolsTool.execute(mapOf("query" to "legacy"), registry, caller).startsWith("Matched "))
        assertEquals(setOf("legacy_probe"), SessionToolLoadRegistry.loadedFor(session))
    }

    private fun assemble(execution: ToolExecutionContext, names: Set<String>): ToolRouteSnapshot {
        val pool = registry.captureDefinitions()
        val criteria = criteria(execution, names)
        val definitions = ToolSchemaRules.selectLocalTools(pool.definitions, criteria)
        val snapshot = RouteTable.snapshot(definitions, emptyList(), pool.registrations)
        registry.setVisibleTools(toolScopeKey(session, execution), snapshot.routes.keys, criteria, snapshot)
        return snapshot
    }

    private fun caller(assistant: String, task: String? = null): ToolExecutionContext = ToolExecutionContext(
        scope = assistant, spaceId = "fixture-space", assistantId = assistant, sessionId = session,
        taskId = task, isSubagentContext = task != null,
    )

    private fun criteria(execution: ToolExecutionContext, names: Set<String>) = ToolSchemaRules.Criteria(
        configuredToolIds = names, mcpServerIds = setOf("fixture-connector"),
        assistantId = execution.assistantId, assistantCreatedAt = 100L,
    )

    private fun definition(name: String) = ToolRegistry.ToolDef(
        name, name.replace('_', ' '), emptyMap(), riskLevel = ToolRiskLevel.SAFE,
    )
}
