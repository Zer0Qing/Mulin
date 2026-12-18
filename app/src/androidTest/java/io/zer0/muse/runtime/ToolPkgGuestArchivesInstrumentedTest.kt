package io.zer0.muse.runtime

import android.Manifest
import android.app.Activity
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import io.zer0.ai.core.AttachmentRef
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ToolCall
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import io.zer0.common.Hashing
import io.zer0.muse.MainActivity
import io.zer0.muse.R
import io.zer0.muse.data.plugin.PluginCapabilityGateway
import io.zer0.muse.data.plugin.PluginManager
import io.zer0.muse.data.plugin.PluginSecurityGate
import io.zer0.muse.data.plugin.ToolPkgBinaryArchive
import io.zer0.muse.data.plugin.ToolPkgBundle
import io.zer0.muse.data.plugin.ToolPkgFeatures
import io.zer0.muse.data.plugin.ToolPkgHost
import io.zer0.muse.data.plugin.ToolPkgPrompt
import io.zer0.muse.data.plugin.ToolPkgPrompts
import io.zer0.muse.data.plugin.ToolPkgTemplates
import io.zer0.muse.data.plugin.string
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.plugin.ToolPkgDesktopWidgetProvider
import io.zer0.muse.ui.plugin.ToolPkgDesktopWidgets
import io.zer0.muse.ui.plugin.ToolPkgPanels
import io.zer0.muse.ui.plugin.ToolPkgWidgetConfigureActivity
import io.zer0.muse.workspace.WorkspaceManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.zip.ZipFile

@RunWith(AndroidJUnit4::class)
class ToolPkgGuestArchivesInstrumentedTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test
    fun originalHistoryLimiterTrimsFloorsAndPreservesRetainedMessageIdentity() = runBlocking(Dispatchers.IO) {
        withArchive(Sample.LIMITER) { host, plugin, _ ->
            withSession { source ->
                val system = UIMessage(role = MessageRole.SYSTEM, content = "Synthetic assistant identity")
                val olderAttachment = AttachmentRef(name = "old.txt", extractedText = "older attachment")
                val retainedAttachment = AttachmentRef(name = "kept.txt", extractedText = "retained attachment")
                val call = ToolCall("fixture-call-6", "fixture_read", """{"name":"synthetic"}""")
                val transcript = listOf(
                    UIMessage(role = MessageRole.ASSISTANT, content = "", toolCalls = listOf(call)),
                    UIMessage(role = MessageRole.TOOL, content = "synthetic tool result", toolCallId = call.id),
                )
                val floors = (1..10).map { floor ->
                    val attachments = when (floor) {
                        1 -> listOf(olderAttachment)
                        6 -> listOf(retainedAttachment)
                        else -> emptyList()
                    }
                    val user = UIMessage(role = MessageRole.USER, content = "synthetic user floor $floor", attachments = attachments)
                    val answer = UIMessage(role = MessageRole.ASSISTANT, content = "synthetic reply floor $floor")
                    if (floor == 6) listOf(user) + transcript + answer else listOf(user, answer)
                }
                val input = ToolPkgPrompt(listOf(system) + floors.flatten())
                suspend fun prepare() = ToolPkgPrompts.prepare(input, source, "default").modelHistory()
                suspend fun toggles() = sendToggle(host, plugin, "create").getValue("toggles").jsonArray
                    .map { it.jsonObject }.associateBy { requireNotNull(it.string("id")) }

                assertEquals(23, input.history.size)
                assertEquals(input.history, prepare())
                grant(host, plugin, PluginCapabilityGateway.UI_INTERACTIVE)
                grant(host, plugin, ToolPkgFeatures.TOGGLE)
                grant(host, plugin, "config.write")
                grant(host, plugin, ToolPkgFeatures.PROMPT)
                val initial = toggles()
                assertEquals(setOf("ctx_limiter_toggle", "ctx_limiter_adjust"), initial.keys)
                assertEquals(JsonPrimitive(true), initial.getValue("ctx_limiter_toggle")["checked"])
                assertTrue(requireNotNull(initial.getValue("ctx_limiter_adjust").string("title")).endsWith("5"))
                val lastFive = prepare()
                assertEquals(13, lastFive.size)
                assertEquals(listOf(system) + floors.takeLast(5).flatten(), lastFive)
                assertEquals(retainedAttachment, lastFive[1].attachments.single())
                assertEquals(transcript, lastFive.subList(2, 4))

                sendToggle(host, plugin, "toggle", "ctx_limiter_adjust")
                assertTrue(requireNotNull(toggles().getValue("ctx_limiter_adjust").string("title")).endsWith("8"))
                val lastEight = prepare()
                assertEquals(19, lastEight.size)
                assertEquals(listOf(system) + floors.takeLast(8).flatten(), lastEight)
                sendToggle(host, plugin, "toggle", "ctx_limiter_toggle")
                assertEquals(JsonPrimitive(false), toggles().getValue("ctx_limiter_toggle")["checked"])
                assertTrue(requireNotNull(toggles().getValue("ctx_limiter_adjust").string("title")).endsWith("8"))
                assertEquals(input.history, prepare())
                assertEquals(olderAttachment, prepare()[1].attachments.single())

                grant(host, plugin, "config.write", false)
                assertTrue(runCatching { sendToggle(host, plugin, "toggle", "ctx_limiter_toggle") }.isFailure)
                assertEquals(JsonPrimitive(false), toggles().getValue("ctx_limiter_toggle")["checked"])
                grant(host, plugin, "config.write")
                sendToggle(host, plugin, "toggle", "ctx_limiter_toggle")
                assertEquals(lastEight, prepare())
                grant(host, plugin, ToolPkgFeatures.PROMPT, false)
                assertEquals(input.history, prepare())
            }
        }
    }

    @Test
    fun originalDumpWritesOrderedPrivateArtifactsOnlyWhileGranted() = runBlocking(Dispatchers.IO) {
        withArchive(Sample.DUMP) { host, plugin, _ ->
            withSession { source ->
                val root = host.manager.toolPkgPrivateDir(plugin.id)
                val folder = File(root, "config/dumps")
                val history = listOf(
                    UIMessage(role = MessageRole.SYSTEM, content = "synthetic dump identity"),
                    UIMessage(role = MessageRole.USER, content = "synthetic dump question"),
                    UIMessage(role = MessageRole.ASSISTANT, content = "synthetic dump answer"),
                    UIMessage(role = MessageRole.USER, content = "synthetic dump follow-up"),
                )
                grant(host, plugin, ToolPkgFeatures.PROMPT)
                suspend fun prepare(estimate: Boolean = false, messages: List<UIMessage> = history) {
                    val prompt = ToolPkgPrompt(messages, toolPrompt = "synthetic tool instructions")
                    assertEquals(prompt, ToolPkgPrompts.prepare(prompt, source, "default", estimate))
                }
                fun writes() = host.ledger.recentFor(plugin.id).filter { it.action == "toolpkg_files_write" }
                val stages = listOf("after_prepare_history", "before_finalize_prompt", "before_send_to_model")
                // Staged prompt registration leaves the deferred mkdir unrun. The first allowed file write creates its parents.
                val deniedWrites = List(stages.size) { false }

                assertFalse(folder.exists())
                val previous = writes().size
                prepare()
                assertFalse(folder.exists())
                assertEquals(
                    "Every stage must be denied without explicit consent",
                    deniedWrites,
                    writes().drop(previous).map { it.allowed },
                )

                grant(host, plugin, "resource.write")
                val beforeEstimate = writes()
                prepare(estimate = true)
                assertFalse(folder.exists())
                assertEquals(beforeEstimate, writes())
                val beforeSend = writes().size
                prepare()
                val artifacts = requireNotNull(folder.listFiles()).sortedBy { it.name.substringAfter('_') }
                assertEquals(3, artifacts.size)
                assertEquals("One allowed write per artifact", List(stages.size) { true }, writes().drop(beforeSend).map { it.allowed })
                assertEquals(
                    (listOf("config", "config/dumps") + artifacts.map { "config/dumps/${it.name}" }).toSet(),
                    root.walkTopDown().drop(1).map { it.relativeTo(root).invariantSeparatorsPath }.toSet(),
                )
                for ((index, stage) in stages.withIndex()) {
                    val artifact = artifacts[index]
                    val prefix = if (index == 0) "history" else "finalize"
                    assertEquals(File(folder.canonicalFile, artifact.name), artifact.canonicalFile)
                    assertTrue(Regex("""${prefix}_\d{4}-\d{2}-\d{2}T\d{2}-\d{2}-\d{2}-\d{3}Z\.txt""").matches(artifact.name))
                    val body = artifact.readText().lines()
                    assertEquals(
                        listOf("  Stage: $stage", "  Event: $stage"),
                        body.filter {
                            it.startsWith("  Stage:") || it.startsWith("  Event:")
                        },
                    )
                    assertEquals(history.map { "│ Kind: ${it.role.name}" }, body.filter { it.startsWith("│ Kind:") })
                    assertEquals(
                        history.map { it.content },
                        body.dropWhile { !it.startsWith("║    MESSAGES") }
                            .filter { it in history.map(UIMessage::content) },
                    )
                    assertTrue("║    MESSAGES (Total: 4)" in body)
                    assertTrue("synthetic tool instructions" in body)
                    assertEquals("========== END OF DUMP ==========", body.last())
                }

                val beforeRevoke = writes().size
                val digests = artifacts.associate { it.name to Hashing.sha256Hex(it) }
                grant(host, plugin, "resource.write", false)
                prepare(messages = history + UIMessage(role = MessageRole.USER, content = "revoked write marker"))
                assertEquals(digests, requireNotNull(folder.listFiles()).associate { it.name to Hashing.sha256Hex(it) })
                assertEquals("Every stage must be denied after revocation", deniedWrites, writes().drop(beforeRevoke).map { it.allowed })
            }
        }
    }

    @Test
    fun originalWidgetRefreshesAndroidBindingAndClickReturnsToItsRoute() = runBlocking(Dispatchers.IO) {
        withArchive(Sample.WIDGET) { host, plugin, _ ->
            grant(host, plugin, PluginCapabilityGateway.UI_INTERACTIVE)
            val widget = "today_hub_home"
            assertEquals(widget, ToolPkgDesktopWidgets.choices(host).single { it.plugin.id == plugin.id }.id)
            val launcher = AppWidgetHost(context, 79_732)
            val widgetManager = AppWidgetManager.getInstance(context)
            val provider = ComponentName(context, ToolPkgDesktopWidgetProvider::class.java)
            val id = launcher.allocateAppWidgetId()
            val monitor = instrumentation.addMonitor(MainActivity::class.java.name, null, false)
            var main: Activity? = null
            try {
                instrumentation.uiAutomation.adoptShellPermissionIdentity(Manifest.permission.BIND_APPWIDGET)
                try {
                    assertTrue("Android rejected the fixture widget bind", widgetManager.bindAppWidgetIdIfAllowed(id, provider))
                } finally {
                    instrumentation.uiAutomation.dropShellPermissionIdentity()
                }
                val info = requireNotNull(widgetManager.getAppWidgetInfo(id))
                assertEquals(provider, info.provider)
                val configureIntent = Intent(context, ToolPkgWidgetConfigureActivity::class.java)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                ActivityScenario.launch<ToolPkgWidgetConfigureActivity>(configureIntent).use { scenario ->
                    val binding = ToolPkgDesktopWidgets.Binding(plugin.id, plugin.contentSha256, widget)
                    val firstRefresh = CompletableDeferred<Unit>()
                    lateinit var view: AppWidgetHostView
                    scenario.onActivity { activity ->
                        view = launcher.createView(activity, id, info)
                        activity.setContentView(FrameLayout(activity).apply { addView(view) })
                        launcher.startListening()
                        assertTrue(ToolPkgDesktopWidgets.configure(context, id, binding))
                        ToolPkgDesktopWidgets.update(context, id) { firstRefresh.complete(Unit) }
                    }
                    assertEquals(binding, ToolPkgDesktopWidgets.binding(context, id))
                    val body = awaitWidgetBody(view, "First widget refresh", firstRefresh) { it.endsWith("打开今日面板") }
                    val lines = body.lines()
                    assertEquals(5, lines.size)
                    assertTrue(Regex("""\d{1,2}月\d{1,2}日 周[日一二三四五六]""").matches(lines[0]))
                    val progress = requireNotNull(lines[3].removePrefix("今日进度 ").removeSuffix("%").toIntOrNull())
                    assertTrue(progress in 8..96)
                    scenario.onActivity {
                        val progressView = requireNotNull(view.findViewById<ProgressBar>(R.id.toolpkg_widget_progress))
                        assertEquals(View.VISIBLE, progressView.visibility)
                        assertEquals(progress, progressView.progress)
                        assertTrue(
                            "RemoteViews has no click action",
                            requireNotNull(view.findViewById<View>(R.id.toolpkg_widget_root)).performClick(),
                        )
                    }
                    main = requireNotNull(instrumentation.waitForMonitorWithTimeout(monitor, 15_000)) {
                        "The RemoteViews click did not return to MainActivity"
                    }
                    val key = "widget:$widget"
                    var route = widgetRouteState()
                    var window = WidgetWindowState(null, null, false)
                    val ready = withTimeoutOrNull(15_000) {
                        while (!route.matches(plugin.id, key)) {
                            delay(50)
                            route = widgetRouteState()
                        }
                        window = widgetWindowState()
                        while (!window.detailVisible) {
                            delay(50)
                            window = widgetWindowState()
                        }
                        true
                    }
                    assertTrue("Widget clickback expected owner=${plugin.id}, key=$key; route=$route; window=$window", ready == true)
                    val screen = host.dispatch(
                        plugin.id,
                        plugin.contentSha256,
                        buildJsonObject {
                            put("op", "open")
                            put("key", key)
                        },
                    ).jsonObject
                    assertEquals("toolpkg:com.operit.desktop_widget_demo:ui:today_hub", screen.string("route"))

                    grant(host, plugin, PluginCapabilityGateway.UI_INTERACTIVE, false)
                    val uri = ToolPkgDesktopWidgets.clickUri(id, binding)
                    assertNull(ToolPkgDesktopWidgets.clickTarget(context, host, id, uri))
                    val revokedRefresh = CompletableDeferred<Unit>()
                    instrumentation.runOnMainSync { ToolPkgDesktopWidgets.update(context, id) { revokedRefresh.complete(Unit) } }
                    awaitWidgetBody(view, "Widget refresh after revocation", revokedRefresh) {
                        it == context.getString(R.string.toolpkg_widget_unavailable)
                    }
                }
            } finally {
                instrumentation.removeMonitor(monitor)
                instrumentation.runOnMainSync {
                    ToolPkgPanels.launch = null
                    main?.finish()
                    launcher.stopListening()
                    ToolPkgDesktopWidgets.delete(context, id)
                    launcher.deleteAppWidgetId(id)
                }
                assertNull(widgetManager.getAppWidgetInfo(id))
                assertNull(ToolPkgDesktopWidgets.binding(context, id))
            }
        }
    }

    @Test
    fun originalTemplatesImportDisabledGraphAndExactProjectFiles() = runBlocking(Dispatchers.IO) {
        withArchive(Sample.TEMPLATE) { host, plugin, file ->
            val sessions = GlobalContext.get().get<SessionRepository>()
            val workspace = GlobalContext.get().get<WorkspaceManager>()
            val scratch = Files.createTempDirectory(context.cacheDir.toPath(), "guest-template-").toFile()
            try {
                val templates = ToolPkgTemplates(host, workspace, sessions, scratch)
                val name = "guest-template-${UUID.randomUUID()}"
                val folder = File(workspace.rootDir, name)
                assertFalse(folder.exists())
                assertFalse(ToolPkgFeatures.LIFECYCLE in host.ledger.grantedCapabilities(plugin.id, plugin.capabilities))
                grant(host, plugin, "resource.read")
                grant(host, plugin, "resource.write", false)
                withSession { source ->
                    try {
                        val workflow = templates.list(ToolPkgTemplates.Kind.WORKFLOW, plugin.id).single()
                        val project = templates.list(ToolPkgTemplates.Kind.PROJECT, plugin.id).single()
                        assertEquals("quick_chat_workflow", workflow.id)
                        assertEquals("quick_start_workspace", project.id)
                        assertEquals("template_try", project.projectType)
                        for (entry in listOf(workflow, project)) {
                            assertEquals(plugin.contentSha256, entry.identity)
                            assertEquals(plugin.version, entry.version)
                        }
                        assertTrue(templates.imported(workflow).isEmpty())
                        val denied = templates.preview(project, source)
                        assertTrue(runCatching { templates.confirm(denied, source, name) }.isFailure)
                        assertFalse(folder.exists())
                        grant(host, plugin, "resource.write")
                        val preview = templates.preview(workflow, source)
                        val imported = templates.confirm(preview, source)
                        check(imported is ToolPkgTemplates.Receipt.Workflow)
                        val saved = templates.imported(workflow).single()
                        assertEquals(imported.graph, saved)
                        assertEquals(imported.id, saved.string("id"))
                        assertEquals(JsonPrimitive(false), saved["enabled"])
                        assertEquals(JsonPrimitive(0), saved["totalExecutions"])
                        assertTrue(runCatching { templates.confirm(preview, source) }.isFailure)
                        ZipFile(file).use { original ->
                            val graph = AppJson.parseToJsonElement(
                                original.readAsset("resources/workflow_template.json")
                                    .decodeToString(),
                            ).jsonObject
                            assertEquals(JsonPrimitive(true), graph["enabled"])
                            assertNotEquals(graph["id"], saved["id"])
                            assertEquals(graph["nodes"], saved["nodes"])
                            assertEquals(graph["connections"], saved["connections"])
                            assertEquals(2, saved.getValue("nodes").jsonArray.size)
                            assertEquals(1, saved.getValue("connections").jsonArray.size)
                            assertEquals("send_message_to_ai", saved.getValue("nodes").jsonArray[1].jsonObject.string("actionType"))

                            val result = templates.confirm(templates.preview(project, source), source, name)
                            assertEquals(ToolPkgTemplates.Receipt.Project(name, 2), result)
                            assertEquals(File(workspace.rootDir.canonicalFile, name), folder.canonicalFile)
                            val expected = setOf("README.md", ".operit/config.json")
                            assertEquals(
                                expected,
                                folder.walkTopDown().filter { it.isFile }
                                    .map { it.relativeTo(folder).invariantSeparatorsPath }.toSet(),
                            )
                            for (relative in expected) {
                                val installed = File(folder, relative)
                                assertEquals(File(folder.canonicalFile, relative), installed.canonicalFile)
                                assertEquals(
                                    Hashing.sha256Hex(original.readAsset("resources/workspaces/quick_start/$relative")),
                                    Hashing.sha256Hex(installed),
                                )
                            }
                        }
                        val stale = templates.preview(project, source)
                        grant(host, plugin, "resource.write", false)
                        assertTrue(runCatching { templates.confirm(stale, source, name + "-revoked") }.isFailure)
                        assertFalse(File(workspace.rootDir, name + "-revoked").exists())
                        assertEquals(saved, templates.imported(workflow).single())
                    } finally {
                        withContext(NonCancellable) {
                            if (folder.exists()) assertEquals(WorkspaceManager.OpResult.Success, workspace.delete(name))
                            assertFalse(folder.exists())
                            val revokedFolder = File(workspace.rootDir, name + "-revoked")
                            if (revokedFolder.exists()) {
                                assertEquals(WorkspaceManager.OpResult.Success, workspace.delete(revokedFolder.name))
                            }
                            assertFalse(revokedFolder.exists())
                        }
                    }
                }
            } finally {
                assertTrue(scratch.deleteRecursively())
                assertFalse(scratch.exists())
            }
        }
    }

    private suspend fun awaitWidgetBody(
        view: AppWidgetHostView,
        stage: String,
        refresh: CompletableDeferred<Unit>,
        matches: (String) -> Boolean,
    ): String {
        var body = ""
        var title = ""
        var attached = false
        val observed = withTimeoutOrNull(15_000) {
            while (!matches(body)) {
                instrumentation.runOnMainSync {
                    body = view.findViewById<TextView>(R.id.toolpkg_widget_body)?.text?.toString().orEmpty()
                    title = view.findViewById<TextView>(R.id.toolpkg_widget_title)?.text?.toString().orEmpty()
                    attached = view.isAttachedToWindow
                }
                if (!matches(body)) delay(50)
            }
            body
        }
        return observed ?: throw AssertionError(
            "$stage timed out for id=${view.appWidgetId}, settled=${refresh.isCompleted}, attached=$attached, title=$title, body=$body",
        )
    }

    private data class WidgetRouteState(val owner: String?, val key: String?, val mainResumed: Boolean) {
        fun matches(expectedOwner: String, expectedKey: String) = owner == expectedOwner && key == expectedKey && mainResumed
    }

    private data class WidgetWindowState(val owner: String?, val rootClass: String?, val detailVisible: Boolean)

    private fun widgetWindowState(): WidgetWindowState {
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return WidgetWindowState(null, null, false)
        val owner = root.packageName?.toString()
        val rootClass = root.className?.toString()
        if (owner != context.packageName) return WidgetWindowState(owner, rootClass, false)
        val nodes = ArrayDeque<AccessibilityNodeInfo>()
        nodes.add(root)
        // Compose exposes virtual descendants through child IDs even when the provider does not implement text search.
        repeat(512) {
            val node = nodes.removeFirstOrNull() ?: return WidgetWindowState(owner, rootClass, false)
            if (node.isVisibleToUser && node.text?.contains("一个桌面小组件的真实示例") == true) {
                return WidgetWindowState(owner, rootClass, true)
            }
            for (index in 0 until node.childCount) {
                node.getChild(index)?.let(nodes::addLast)
            }
        }
        return WidgetWindowState(owner, rootClass, false)
    }

    private fun widgetRouteState(): WidgetRouteState {
        lateinit var state: WidgetRouteState
        instrumentation.runOnMainSync {
            val launch = ToolPkgPanels.launch
            val resumed = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
            state = WidgetRouteState(launch?.plugin?.id, launch?.openKey, resumed.any { it is MainActivity })
        }
        return state
    }

    private suspend fun sendToggle(host: ToolPkgHost, plugin: PluginManager.InstalledPlugin, action: String, toggleId: String? = null) =
        host.dispatch(
            plugin.id,
            plugin.contentSha256,
            buildJsonObject {
                put("op", "toggle")
                if (toggleId != null) put("id", "ctx_limiter_c_menu")
                put(
                    "event",
                    buildJsonObject {
                        put("action", action)
                        if (toggleId != null) put("toggleId", toggleId)
                    },
                )
            },
        ).jsonObject

    private fun grant(host: ToolPkgHost, plugin: PluginManager.InstalledPlugin, capability: String, allowed: Boolean = true) {
        check(capability in plugin.capabilities) { "Undeclared fixture capability: $capability" }
        host.ledger.grant(plugin.id, capability, allowed, plugin.capabilities)
    }

    private suspend fun withSession(block: suspend (String) -> Unit) {
        val sessions = GlobalContext.get().get<SessionRepository>()
        val id = sessions.createSession()
        try {
            block(id)
        } finally {
            withContext(NonCancellable) { sessions.deleteSession(id) }
        }
    }

    private suspend fun withArchive(sample: Sample, block: suspend (ToolPkgHost, PluginManager.InstalledPlugin, File) -> Unit) {
        MuseRuntime.ensureData(context).getOrThrow()
        val host = requireNotNull(ToolPkgHost.current())
        check(host.enabled())
        val expectedId = ToolPkgBundle.pluginId(sample.packageId)
        check(host.manager.list().none { it.id == expectedId || (it.enabled && it.toolPkgApi != null) }) {
            "Run the archives on a clean, dedicated offline test instance"
        }
        val privateRoot = host.manager.toolPkgPrivateDir(expectedId)
        val installedRoot = host.manager.pluginDirFor(expectedId)
        assertFalse(privateRoot.exists())
        assertFalse(installedRoot.exists())
        val cache = Files.createTempDirectory(context.cacheDir.toPath(), "guest-archive-").toFile()
        val file = File(cache, "${sample.nameOnDisk}.toolpkg")
        val assets = instrumentation.context.assets
        val asset = "toolpkg-guest/${file.name}"
        var installedId: String? = null
        try {
            assets.open(asset).use { original ->
                assertEquals(sample.digest, Hashing.sha256Hex(original))
            }
            assets.open(asset).use { original -> file.outputStream().use { original.copyTo(it) } }
            assertEquals(File(cache.canonicalFile, file.name), file.canonicalFile)
            assertEquals(sample.digest, Hashing.sha256Hex(file))
            val draft = installToolPkgTestDraft(host.manager, file)
            installedId = draft.id
            assertEquals(expectedId, draft.id)
            assertEquals(sample.version, draft.version)
            assertEquals("1.0.0", draft.toolPkgApi)
            assertFalse(draft.enabled)
            assertEquals(PluginSecurityGate.SignatureStatus.UNSIGNED, draft.signatureStatus)
            val plugin = host.manager.signAndEnableDraft(draft.id).getOrThrow()
            assertEquals(draft.id, plugin.id)
            assertEquals(draft.version, plugin.version)
            assertEquals(draft.toolPkgApi, plugin.toolPkgApi)
            assertEquals(PluginSecurityGate.SignatureStatus.VALID_TRUSTED, plugin.signatureStatus)
            assertTrue(plugin.enabled && plugin.installationConfirmed)
            val verified = requireNotNull(host.manager.loadVerifiedPlugin(plugin.id))
            assertEquals(plugin.contentSha256, verified.contentIdentity)
            val installedArchive = requireNotNull(verified.toolPkgArchive)
            assertEquals(sample.packageId, ToolPkgBundle.decode(verified.extraFiles).packageId)
            assertEquals(File(installedRoot.canonicalFile, ToolPkgBinaryArchive.FILE_NAME), installedArchive.canonicalFile)
            assertEquals(sample.digest, Hashing.sha256Hex(installedArchive))
            try {
                block(host, plugin, file)
            } finally {
                assertEquals(sample.digest, Hashing.sha256Hex(file))
                assertEquals(sample.digest, Hashing.sha256Hex(installedArchive))
                assets.open(asset).use { assertEquals(sample.digest, Hashing.sha256Hex(it)) }
            }
        } finally {
            withContext(NonCancellable) {
                try {
                    installedId?.let { id -> host.manager.uninstall(id).getOrThrow() }
                    assertTrue(host.manager.list().none { it.id == expectedId })
                    assertFalse(privateRoot.exists())
                    assertFalse(installedRoot.exists())
                } finally {
                    assertTrue(cache.deleteRecursively())
                    assertFalse(cache.exists())
                }
            }
        }
    }

    private fun ZipFile.readAsset(path: String): ByteArray = getInputStream(requireNotNull(getEntry(path))).use { it.readBytes() }

    private enum class Sample(val nameOnDisk: String, val packageId: String, val version: String, val digest: String) {
        LIMITER(
            "context_limiter_c",
            "com.operit.context_limiter_c",
            "1.0.0",
            "a48bd3cadbbbbd7a5ead2076991994349ea2eda48fe8c46180610fee73a50c36",
        ),
        DUMP(
            "debug_msg_dump",
            "com.operit.debug_msg_dump",
            "1.0.0",
            "243e1b053ee4faf34ef255e22502f303b4add77d4a1e7b0b65966af002883a69",
        ),
        WIDGET(
            "desktop_widget_demo",
            "com.operit.desktop_widget_demo",
            "0.1.0",
            "dcdf6ff70bcbb565e10f9bd4e7f112418e1abcf8aedc65b6f5c9439c0a1ecbb5",
        ),
        TEMPLATE(
            "template_try",
            "com.operit.template_try_bundle",
            "0.1.0",
            "3d32d12f7ba4513a3105be5c5fed982da80737657b9a557b20b9beddc311ef56",
        ),
    }
}

internal suspend fun installToolPkgTestDraft(manager: PluginManager, file: File): PluginManager.InstalledPlugin {
    val review = manager.reviewFromFile(file, allowToolPkg = true).getOrThrow()
    return manager.installDraftFromFile(file, review.preview, allowToolPkg = true).getOrThrow()
}
