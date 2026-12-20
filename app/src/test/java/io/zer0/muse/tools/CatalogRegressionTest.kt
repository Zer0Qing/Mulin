package io.zer0.muse.tools

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.mockk
import io.zer0.muse.automation.core.AutomationManager
import io.zer0.muse.computenode.ComputeTarget
import io.zer0.muse.computenode.ExecutionReadiness
import io.zer0.muse.data.skill.SkillEntity
import io.zer0.muse.data.skill.SkillRepository
import io.zer0.muse.notification.MuseNotificationManager
import io.zer0.muse.notification.ToolAlertPriority
import io.zer0.muse.tools.ToolRequirements.Channel
import io.zer0.muse.workspace.WorkspaceManager
import io.zer0.muse.workspace.WorkspaceSessionBindingStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CatalogRegressionTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun outputReferenceNeverSwitchesRootsOrListsPrivateSiblings() = runBlocking {
        val root = folder.newFolder()
        val canonical = File(context.filesDir, "$TOOL_OUTPUTS_DIR/sample.txt")
        canonical.parentFile?.mkdirs()
        canonical.writeText("actual")
        File(context.filesDir, "$TOOL_OUTPUTS_DIR/fixture-sibling").writeText("hidden")
        val shadow = File(root, "$TOOL_OUTPUTS_DIR/sample.txt")
        shadow.parentFile?.mkdirs()
        shadow.writeText("shadow")
        suspend fun read(path: String) = FileTools.execute(FileTools.NAME_READ_FILE, mapOf("path" to path), context, root)
        assertEquals("actual", read("tool_outputs:/sample.txt"))
        assertTrue(read("tool_outputs/sample.txt").contains("同名"))
        assertTrue(read("tool_outputs:/../sample.txt").startsWith("[错误]"))
        val skills = SkillFileToolsImpl(context, OkHttpClient())
        assertEquals("actual", skills.execReadFile(mapOf("path" to "tool_outputs:/sample.txt")))
        skills.execWriteFile(mapOf("path" to "tool_outputs/sample.txt", "content" to "overwrite"))
        skills.execDeleteFile(mapOf("path" to "tool_outputs:/sample.txt"))
        assertEquals("actual", canonical.readText())
        assertTrue(canonical.delete())
        for (ref in listOf("tool_outputs/sample.txt", "tool_outputs:/sample.txt")) {
            val failed = read(ref)
            assertTrue(failed.contains("workspace_mounts"))
            assertFalse(failed.contains("fixture-sibling"))
            assertFalse(failed.contains(context.filesDir.path))
        }
    }

    @Test
    fun revokedDirectoryCannotUseOutputReceipt() = runBlocking {
        val sid = "test-bound"
        val registry = ToolRegistry(context)
        FileToolsRegistrar(registry, context, folder.newFolder())
        val file = File(context.filesDir, "tool_outputs/bound.txt")
        file.parentFile?.mkdirs()
        file.writeText("sample-output")
        val execution = ToolExecutionContext("main", "test", sessionId = sid)
        val args = """{"path":"tool_outputs:/bound.txt"}"""
        assertEquals("sample-output", registry.executeFromJson("read_file", args, execution))
        WorkspaceSessionBindingStore(context).setAllowed(sid, setOf("main"))
        assertFalse(registry.executeFromJson("read_file", args, execution).contains("sample-output"))
        assertFalse(WorkspaceTool.execute("workspace_mounts", emptyMap(), WorkspaceManager(context), sid).contains("tool_outputs"))
    }

    @Test
    fun exactNameAndSmallCursorPagesDoNotLoseOrRepeatRows() {
        val manager = WorkspaceManager(context)
        val dir = File(manager.rootDir, "fixture").apply { mkdirs() }
        repeat(211) { File(dir, "entry-$it.txt").writeText("x") }
        fun page(args: Map<String, String>) = WorkspaceTool.execute("workspace_list", args + ("path" to "fixture"), manager)
        val hit = page(mapOf("name" to "entry-2.txt"))
        assertTrue(hit.contains("entry-2.txt"))
        assertFalse(hit.contains("entry-20.txt"))
        assertTrue(page(mapOf("limit" to "201")).startsWith("Error:"))
        val seen = mutableSetOf<String>()
        var cursor: String? = null
        do {
            val result = page(mapOf("limit" to "13", "cursor" to cursor.orEmpty()))
            val names = result.lines().filter { " | file | " in it }.map { it.substringBefore(" | ") }
            assertTrue(names.size in 1..13)
            names.forEach { assertTrue(seen.add(it)) }
            cursor = result.substringAfter("cursor=", "").substringBefore("，").ifEmpty { null }
        } while (cursor != null)
        assertEquals(211, seen.size)
    }

    @Test
    fun structuredDataAcceptedOnceAndBadTypesNeverReachWriter() = runBlocking {
        val registry = ToolRegistry(context)
        val writes = mutableListOf<String>()
        val def = ShowCardTool.toolDef().copy(name = "update_card_data", required = setOf("data"))
        assertEquals("object", def.parameterTypes["data"])
        registry.register(def) { args ->
            writes.add(args.getValue("data"))
            "ok"
        }
        val data = """{"items":[{"label":"item"}]}"""
        for (value in listOf(data, JsonPrimitive(data).toString())) {
            assertEquals("ok", registry.executeFromJson(def.name, """{"data":$value}"""))
        }
        assertEquals(listOf(data, data), writes)
        for (bad in listOf("null", "true", "0", "[]", JsonPrimitive(JsonPrimitive(data).toString()).toString(), "{")) {
            val error = registry.executeFromJson(def.name, """{"data":$bad}""")
            assertTrue(error, "JSON" in error)
        }
        registry.executeFromJson(def.name, """{"data":$data}{"extra":1}""")
        assertEquals(2, writes.size)
    }

    @Test
    fun notificationReadAndPostAreIndependentAndRevocationReusesTheTask() {
        assertTrue(ToolRequirements.isUsable("get_recent_notifications", setOf(Channel.NOTIFICATION_LISTENER)))
        assertFalse(ToolRequirements.isUsable("notify", setOf(Channel.NOTIFICATION_LISTENER)))
        assertTrue(ToolRequirements.isUsable("notify", setOf(Channel.NOTIFICATION_POST)))
        assertFalse(ToolRequirements.isUsable("get_recent_notifications", setOf(Channel.NOTIFICATION_POST)))
        val allowed: (ToolAlertPriority) -> Boolean = { it == ToolAlertPriority.LOW }
        assertNull(NotifyTool.preflight("low", allowed))
        val blocked = NotifyTool.preflight("urgent", allowed)
        assertTrue(NotifyTool.needsTaskFollowUp(requireNotNull(blocked).message))
        val manager = MuseNotificationManager(context)
        manager.ensureChannels()
        val args = mapOf("title" to "sample", "body" to "sensitive fixture", "priority" to "low")
        assertFalse(NotifyTool.needsTaskFollowUp(NotifyTool.execute(args, manager)))
        context.getSystemService(android.app.NotificationManager::class.java)?.deleteNotificationChannel(ToolAlertPriority.LOW.channel)
        val result = NotifyTool.execute(args, manager)
        assertTrue(NotifyTool.needsTaskFollowUp(result))
        assertFalse(result.contains("sensitive fixture"))
        assertFalse(NotifyTool.needsTaskFollowUp(NotifyTool.execute(emptyMap(), manager)))
    }

    @Test
    fun snapshotCountsIncludeOnlyScopedNamesAndReadyChoices() = runBlocking {
        val registry = ToolRegistry(context)
        val original = registry.listTools().size
        val sid = "catalog-scope"
        for (name in listOf("notify", "get_recent_notifications", "unselected", "hidden")) {
            registry.register(NotifyTool.toolDef().copy(name = name, hiddenFromSchema = name == "hidden")) { "ok" }
        }
        val visible = setOf("notify", "get_recent_notifications")
        registry.setVisibleTools(sid, visible)
        registry.toolAlertAvailable = { false }
        registry.catalogPermissions = { mapOf(Channel.NOTIFICATION_LISTENER to true) }
        val ctx = ToolExecutionContext("main", "test", sessionId = sid, offeredToolNames = setOf("get_recent_notifications"))
        val automation = mockk<AutomationManager>()
        coEvery { automation.refreshPermissions() } returns AutomationManager.PermissionState(false, false, false)
        val report = ToolStatusTool.execute(
            mapOf("detail" to "full"),
            registry,
            automation,
            mapOf(Channel.NOTIFICATION_LISTENER to true),
            ctx,
        )
        assertTrue(report, report.contains("已注册 ${original + 4}（隐藏 1"))
        assertTrue(report.contains("可发现 2，本轮下发 1，未下发 1"))
        assertTrue(report.contains("满足已检查通道条件 1 个，受阻 1 个"))
        assertFalse(report.contains("unselected"))
        val choice = FindToolsTool.execute(mapOf("query" to "读取通知"), registry, ctx)
        assertTrue(choice, choice.contains("首选 get_recent_notifications"))
        val denied = FindToolsTool.execute(mapOf("query" to "发送通知"), registry, ctx)
        assertTrue(denied, denied.contains("NOT READY"))
        assertFalse("notify" in SessionToolLoadRegistry.loadedFor(sid))
        registry.toolAlertAvailable = { true }
        val readOnly = FindToolsTool.execute(mapOf("query" to "只读，不要发送通知"), registry, ctx)
        assertFalse(readOnly.contains("首选 notify"))
    }

    @Test
    fun skillDependenciesAndInstallationAreRevalidated() = runBlocking {
        val repository = mockk<SkillRepository>()
        val skill = SkillEntity("fixture-read", "fixture", "fixture", implementationKotlin = "read_file")
        var installed = listOf(skill)
        coEvery { repository.listEnabledByIds(any()) } answers { installed }
        fun executor(file: SkillFileToolsImpl?) = SkillExecutor(
            context,
            OkHttpClient(),
            skillRepository = repository,
            chatService = mockk(),
            assistantRepository = mockk(),
            agentConcurrencyLimiter = mockk(),
            fileTools = file,
        )
        val tools = mapOf(skill.id to skill)
        assertTrue(skill.id in executor(null).catalogChecks(tools, tools.keys).blocked)
        val ready = executor(SkillFileToolsImpl(context, OkHttpClient()))
        assertTrue(ready.catalogChecks(tools, tools.keys).blocked.isEmpty())
        installed = listOf(skill.copy(implementationKotlin = "write_file"))
        assertTrue(ready.execute(skill, "{}").contains("版本变化"))
        installed = emptyList()
        assertTrue(ready.execute(skill, "{}").contains("移除"))
        val cloud = CatalogChecks(localRuntime = mapOf("python" to "未安装"), cloud = listOf(ExecutionReadiness.OFFLINE))
        assertTrue(requireNotNull(cloud.runtimeHint("python")).contains("云端离线"))
        assertTrue(requireNotNull(cloud.runtimeBlock("python", "cloud")).contains("离线"))
        assertNull(cloud.copy(cloud = null).runtimeBlock("python", "cloud"))
        assertTrue(requireNotNull(cloud.runtimeBlock("python", "local")).contains("未安装"))
    }

    @Test
    fun missingOrAutomaticModelTargetCannotSilentlySwitchComputers() {
        assertEquals("local", scriptTarget("", null))
        assertEquals("local", scriptTarget("", "auto"))
        assertEquals("local", scriptTarget("local", "cloud"))
        assertEquals("auto", scriptTarget("auto", "local"))
        assertNull(scriptTarget("", "node:fixture"))
        assertFalse(scriptTargetMatches("local", ComputeTarget.RemoteNode("fixture")))
        assertFalse(scriptTargetMatches("cloud", ComputeTarget.LocalProot))
        assertFalse(scriptTargetMatches("node:first", ComputeTarget.RemoteNode("second")))
    }

    @Test
    fun timeReportsExactOffsetsWithoutChoosingAServiceDeadline() {
        val first = Instant.parse("2026-11-01T05:30:00Z")
        fun stamp(zone: String) = deviceTimeStatus(first, ZoneId.of(zone))
        val key = mapOf("action" to "get", "key" to "time")
        assertTrue(CurrentStatusTool.execute(key + ("timezone" to "fixture/unknown"), context).contains("utcOffset: unknown"))
        assertTrue(CurrentStatusTool.execute(key + ("timezone" to "Asia/Kathmandu"), context).contains("+05:45"))
        assertTrue(stamp("Asia/Kathmandu").contains("+05:45"))
        assertTrue(stamp("Asia/Kolkata").contains("+05:30"))
        assertTrue(stamp("Pacific/Honolulu").contains("2026-10-31"))
        assertTrue(stamp("America/New_York").contains("-04:00"))
        assertTrue(deviceTimeStatus(first.plusSeconds(3600), ZoneId.of("America/New_York")).contains("-05:00"))
        assertTrue(deviceTimeStatus(first, null).contains("utcOffset: unknown"))
        assertTrue(deviceTimeStatus(first, null).contains("不能推定已过期"))
    }
}
