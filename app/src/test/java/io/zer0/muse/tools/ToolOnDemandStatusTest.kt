package io.zer0.muse.tools

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.mockk
import io.zer0.muse.automation.core.AutomationManager
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 按需工具的可见性、装载作用域与不可用原因。
 *
 * 目录、检索和状态查询必须共用同一份会话作用域；拿不到可信目录时宁可不列名称，
 * 也不能把其他助手、后台任务或仅供前台使用的工具泄露给模型。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ToolOnDemandStatusTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun registry(screenEnabled: Boolean = true): ToolRegistry =
        ToolRegistry(context, screenAutomationEnabled = { screenEnabled })

    private fun def(
        name: String,
        description: String = "测试工具 $name",
        hidden: Boolean = false,
    ) = ToolRegistry.ToolDef(
        name = name,
        description = description,
        parameters = emptyMap(),
        riskLevel = ToolPermissionResolver.riskLevelFor(name),
        hiddenFromSchema = hidden,
    )

    private fun automationState(
        accessibility: Boolean = false,
        shell: Boolean = false,
        root: Boolean = false,
    ) = AutomationManager.PermissionState(
        accessibilityEnabled = accessibility,
        shellEnabled = shell,
        rootEnabled = root,
    )

    private fun contextFor(
        sessionId: String?,
        taskId: String? = null,
        appUiCurrent: Boolean? = null,
        subagent: Boolean = false,
    ): ToolExecutionContext = ToolExecutionContext(
        scope = "main",
        spaceId = "default",
        sessionId = sessionId,
        taskId = taskId,
        isSubagentContext = subagent,
        appUiVisibility = appUiCurrent?.let { current -> AppUiVisibilityAccess(current = { current }) },
    )

    @Test
    fun load_registry_retain_and_scope_cleanup_are_isolated() {
        val base = "toolset-scope-session"
        val scoped = base + TOOL_SCOPE_SEPARATOR + "task-1"
        SessionToolLoadRegistry.clear(base)
        SessionToolLoadRegistry.markLoaded(base, listOf("alpha", "beta"))
        SessionToolLoadRegistry.markLoaded(scoped, listOf("gamma"))
        assertEquals(setOf("alpha", "beta"), SessionToolLoadRegistry.loadedFor(base))
        assertEquals(setOf("gamma"), SessionToolLoadRegistry.loadedFor(scoped))

        SessionToolLoadRegistry.retain(base, setOf("alpha"))
        assertEquals(setOf("alpha"), SessionToolLoadRegistry.loadedFor(base))
        assertEquals("任务作用域不受宿主目录裁剪影响", setOf("gamma"), SessionToolLoadRegistry.loadedFor(scoped))

        SessionToolLoadRegistry.retain(base, emptySet())
        assertTrue(SessionToolLoadRegistry.loadedFor(base).isEmpty())
        SessionToolLoadRegistry.clear(base)
        assertTrue(SessionToolLoadRegistry.loadedFor(scoped).isEmpty())
    }

    @Test
    fun set_visible_tools_prunes_loaded_tools_and_clears_scope() {
        val registry = registry()
        val sid = "toolset-visible-session"
        SessionToolLoadRegistry.clear(sid)
        SessionToolLoadRegistry.markLoaded(sid, listOf("alpha", "beta"))
        registry.setVisibleTools(sid, setOf("alpha"), ToolSchemaRules.Criteria(configuredToolIds = setOf("alpha")))
        assertEquals(setOf("alpha"), SessionToolLoadRegistry.loadedFor(sid))
        assertEquals(setOf("alpha"), registry.visibleTools(sid))
        assertEquals(setOf("alpha"), registry.visibilityCriteria(sid)?.configuredToolIds)

        SessionToolLoadRegistry.markLoaded(sid, listOf("beta"))
        registry.clearVisibleTools(sid)
        assertNull(registry.visibleTools(sid))
        assertTrue(SessionToolLoadRegistry.loadedFor(sid).isEmpty())
    }

    @Test
    fun find_tools_reports_blocked_channel_without_loading_until_ready() = runTest {
        val registry = registry()
        val sid = "toolset-find-screen"
        SessionToolLoadRegistry.clear(sid)
        registry.register(def("screen_tap", "点击屏幕元素")) { "" }
        registry.setVisibleTools(sid, setOf("screen_tap"))
        registry.permissionStatusProvider = { ToolPermissionStatus(accessibility = false, shellTier = false, termux = false) }
        val ctx = contextFor(sid)

        val blocked = FindToolsTool.execute(mapOf("query" to "screen"), registry, ctx)
        assertTrue("需要说明未就绪原因", blocked.contains("NOT READY"))
        assertTrue("命中工具仍应可发现", blocked.contains("screen_tap"))
        assertTrue("应带出恢复路径", blocked.contains("无障碍"))
        assertFalse("未授权时不能声称立即可用", blocked.startsWith("Matched "))
        assertTrue("未就绪时不得写入装载记录", SessionToolLoadRegistry.loadedFor(sid).isEmpty())

        registry.permissionStatusProvider = { ToolPermissionStatus(accessibility = true, shellTier = false, termux = false) }
        val ready = FindToolsTool.execute(mapOf("query" to "screen"), registry, ctx)
        assertTrue(ready.startsWith("Matched 1 tool(s)"))
        assertEquals(setOf("screen_tap"), SessionToolLoadRegistry.loadedFor(sid))
        SessionToolLoadRegistry.clear(sid)
    }

    @Test
    fun find_tools_scoped_background_marks_do_not_leak_into_host_session() = runTest {
        val registry = registry()
        val host = "toolset-host-session"
        val taskCtx = contextFor(host, taskId = "task-9")
        val scopeKey = toolScopeKey(host, taskCtx) ?: error("task scope required")
        SessionToolLoadRegistry.clear(host)
        registry.register(def("echo_like_tool", "回显测试")) { "" }
        registry.setVisibleTools(host, setOf("echo_like_tool"))

        val missing = FindToolsTool.execute(mapOf("query" to "echo_like_tool"), registry, taskCtx)
        assertFalse(missing.contains("echo_like_tool"))
        assertTrue("未登记任务不能加载宿主工具", SessionToolLoadRegistry.loadedFor(scopeKey).isEmpty())

        registry.setVisibleTools(scopeKey, setOf("echo_like_tool"))
        FindToolsTool.execute(mapOf("query" to "echo_like_tool"), registry, taskCtx)
        assertTrue("后台任务不能污染宿主会话装载记录", SessionToolLoadRegistry.loadedFor(host).isEmpty())
        assertEquals(setOf("echo_like_tool"), SessionToolLoadRegistry.loadedFor(scopeKey))
        SessionToolLoadRegistry.clear(host)
    }

    @Test
    fun screen_automation_off_reports_recovery_without_loading() = runTest {
        val registry = registry(screenEnabled = false)
        val sid = "toolset-screen-switch"
        SessionToolLoadRegistry.clear(sid)
        registry.register(def("screen_tap", "点击屏幕")) { "" }
        registry.setVisibleTools(sid, setOf("screen_tap"))
        registry.permissionStatusProvider = { ToolPermissionStatus(accessibility = true, shellTier = false, termux = false) }

        val blocked = FindToolsTool.execute(mapOf("query" to "screen"), registry, contextFor(sid))
        assertTrue("总闸关闭时应说明原因与恢复入口", blocked.contains("自动化总闸") && blocked.contains("设置 → 自动化"))
        assertTrue(SessionToolLoadRegistry.loadedFor(sid).isEmpty())
    }

    @Test
    fun unavailable_hints_do_not_name_denied_or_hidden_tools() = runTest {
        val registry = registry()
        val sid = "toolset-hint-session"
        SessionToolLoadRegistry.clear(sid)
        registry.register(def("set_alarm", "设置闹钟")) { "" }
        registry.register(def("compat_alias", "兼容别名", hidden = true)) { "" }
        registry.setVisibleTools(
            sid,
            emptySet(),
            ToolSchemaRules.Criteria(configuredToolIds = setOf("echo"), deniedToolNames = setOf("set_alarm")),
        )
        val ctx = contextFor(sid)

        val denied = FindToolsTool.execute(mapOf("query" to "alarm"), registry, ctx)
        assertTrue(denied.contains("disabled"))
        assertFalse("被禁用工具不得泄露名称", denied.contains("set_alarm"))

        val hidden = FindToolsTool.execute(mapOf("query" to "compat_alias"), registry, ctx)
        assertTrue(hidden.contains("compatibility"))
        assertFalse("兼容别名不得泄露名称", hidden.contains("compat_alias"))
    }

    @Test
    fun tool_status_uses_session_catalog_and_hides_unscoped_and_foreground_only_tools() = runTest {
        val registry = registry()
        val automation = mockk<AutomationManager>(relaxed = true)
        coEvery { automation.refreshPermissions() } returns automationState()
        val sid = "toolset-status-session"
        registry.register(def("alpha_tool", "会话内工具")) { "" }
        registry.register(def("beta_tool", "会话外工具")) { "" }
        registry.register(def(AppUiVisibilityTool.NAME, "界面设置")) { "" }
        registry.setVisibleTools(sid, setOf("alpha_tool", AppUiVisibilityTool.NAME))

        val unscoped = ToolStatusTool.execute(mapOf("detail" to "full"), registry, automation)
        assertFalse("无会话目录时不得列出工具名", unscoped.contains("alpha_tool"))
        assertFalse("无上下文时不得列出前台界面工具", unscoped.contains(AppUiVisibilityTool.NAME))

        val foreground = ToolStatusTool.execute(
            mapOf("detail" to "full"),
            registry,
            automation,
            executionContext = contextFor(sid),
        )
        assertTrue(foreground.contains("alpha_tool"))
        assertFalse("会话外工具不得出现", foreground.contains("beta_tool"))
        assertFalse("非前台上下文不得出现界面工具", foreground.contains(AppUiVisibilityTool.NAME))

        val frontUi = ToolStatusTool.execute(
            mapOf("detail" to "full"),
            registry,
            automation,
            executionContext = contextFor(sid, appUiCurrent = true),
        )
        assertTrue("前台上下文可列出界面工具", frontUi.contains(AppUiVisibilityTool.NAME))

        val subagent = ToolStatusTool.execute(
            mapOf("detail" to "full"),
            registry,
            automation,
            executionContext = contextFor(sid, subagent = true),
        )
        assertFalse("子代理上下文不能借用宿主目录", subagent.contains("alpha_tool"))

        val taskCtx = contextFor(sid, taskId = "task-status")
        val taskScope = toolScopeKey(sid, taskCtx) ?: error("task scope required")
        registry.setVisibleTools(taskScope, setOf("alpha_tool"))
        val taskScoped = ToolStatusTool.execute(
            mapOf("detail" to "full"),
            registry,
            automation,
            executionContext = taskCtx,
        )
        assertTrue("任务作用域只显示自己的目录", taskScoped.contains("alpha_tool"))
        assertFalse(taskScoped.contains(AppUiVisibilityTool.NAME))
    }

    @Test
    fun tool_status_reports_recovery_paths_and_loaded_breakdown() = runTest {
        val registry = registry()
        val automation = mockk<AutomationManager>(relaxed = true)
        coEvery { automation.refreshPermissions() } returns automationState()
        val sid = "toolset-status-recovery"
        SessionToolLoadRegistry.clear(sid)
        registry.register(def("screen_tap", "点击屏幕")) { "" }
        registry.register(def("device_shell", "设备命令")) { "" }
        registry.setVisibleTools(sid, setOf("screen_tap", "device_shell"))
        registry.permissionStatusProvider = { ToolPermissionStatus(accessibility = false, shellTier = false, termux = false) }
        SessionToolLoadRegistry.markLoaded(sid, listOf("screen_tap"))

        val output = ToolStatusTool.execute(
            mapOf("detail" to "full"),
            registry,
            automation,
            executionContext = contextFor(sid),
        )
        assertTrue("受阻说明应列出缺失通道与恢复入口", output.contains("无障碍") && output.contains("设置 → 辅助功能"))
        assertTrue("应区分已装载与未加载", output.contains("已按需装载") && output.contains("未加载（可发现）"))
        assertTrue("应给出按助手与对话的工具可用清单", output.contains("工具可用清单") && output.contains("生效时间："))
        assertTrue("不可用工具应带原因", output.contains("UNAVAILABLE:") && output.contains("通道条件未满足"))
        SessionToolLoadRegistry.clear(sid)
    }

    @Test
    fun missing_requirement_channels_only_concludes_for_probed_channels() {
        val probed = setOf(
            ToolRequirements.Channel.ACCESSIBILITY,
            ToolRequirements.Channel.SHELL,
            ToolRequirements.Channel.ROOT,
            ToolRequirements.Channel.TERMUX,
        )
        assertEquals(
            setOf(
                ToolRequirements.Channel.ACCESSIBILITY,
                ToolRequirements.Channel.SHELL,
                ToolRequirements.Channel.ROOT,
            ),
            missingRequirementChannels("screen_tap", emptySet(), probed),
        )
        assertTrue(
            "未探测通道不能当作缺失",
            missingRequirementChannels("get_contacts_list", emptySet(), probed).isEmpty(),
        )
        assertTrue(
            "任一候选就绪即可",
            missingRequirementChannels("device_shell", setOf(ToolRequirements.Channel.ROOT), probed).isEmpty(),
        )
        assertEquals(
            setOf(ToolRequirements.Channel.TERMUX),
            missingRequirementChannels("termux_exec", emptySet(), probed),
        )
    }
}
