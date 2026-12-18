package io.zer0.muse.runtime

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.data.plugin.PluginFunctionInvoker
import io.zer0.muse.data.plugin.PluginManager
import io.zer0.muse.data.plugin.PluginSessionContext
import io.zer0.muse.data.plugin.ToolPkgBundle
import io.zer0.muse.data.plugin.ToolPkgHost
import io.zer0.muse.data.plugin.ToolPkgTemplates
import io.zer0.muse.data.plugin.string
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.data.skill.SkillRepository
import io.zer0.muse.tools.DelegationOrigin
import io.zer0.muse.tools.ToolApprovalBridge
import io.zer0.muse.tools.ToolApprovalRouter
import io.zer0.muse.tools.ToolApprovalState
import io.zer0.muse.tools.ToolExecutionContext
import io.zer0.muse.tools.script.SkillEngineResult
import io.zer0.muse.workspace.WorkspaceManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class ToolPkgPackagesInstrumentedTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun signedSubpackageStateGatesRegistrationFunctionAndDependencyAlias() = runBlocking(Dispatchers.IO) {
        MuseRuntime.ensureData(context).getOrThrow()
        val host = requireNotNull(ToolPkgHost.current())
        val manager = host.manager
        val targetId = "synthetic.target.${UUID.randomUUID()}"
        val callerId = "synthetic.caller.${UUID.randomUUID()}"
        val targetFile = fixture(targetId)
        val callerFile = fixture(callerId, requires = "$targetId:parts")
        val targetKey = ToolPkgBundle.pluginId(targetId)
        val callerKey = ToolPkgBundle.pluginId(callerId)
        val approvals = GlobalContext.get().get<ToolApprovalRouter>()
        val previousApprovalDelegate = approvals.delegate
        val sessions = GlobalContext.get().get<SessionRepository>()
        val sourceId = sessions.createSession()
        val origin = ToolExecutionContext(
            scope = "session",
            spaceId = host.settings.currentSpaceIdFlow.first(),
            assistantId = requireNotNull(sessions.getSessionById(sourceId)).assistantId,
            sessionId = sourceId,
            delegationOrigin = DelegationOrigin(
                DelegationOrigin.Surface.CHAT,
                sourceId,
                turnId = "fixture-turn",
                anchorMessageId = "fixture-anchor",
                runId = "fixture-run",
            ),
        )
        try {
            val target = install(manager, targetFile)
            assertTrue(requireNotNull(manager.loadVerifiedPlugin(target.id)).tools.isEmpty())
            val draft = installToolPkgTestDraft(manager, callerFile)
            assertTrue(manager.signAndEnableDraft(draft.id).isFailure)
            assertFalse(manager.findPlugin(draft.id)?.enabled == true)
            manager.setToolPkgSubpackageEnabled(target.id, "PARTS", true, target.contentSha256).getOrThrow()
            val caller = manager.signAndEnableDraft(draft.id).getOrThrow()
            val function = requireNotNull(manager.loadVerifiedPlugin(target.id)).tools.single().functionName
            val registered = PluginManager.skillId(target.id, "ping")
            val skills = GlobalContext.get().get<SkillRepository>()
            assertTrue(skills.listEnabled().any { it.id == registered })
            assertTrue(invoke(manager, target.id, function) is SkillEngineResult.Success)
            val verifiedCaller = requireNotNull(manager.loadVerifiedPlugin(caller.id))
            assertEquals(registered, manager.resolveToolPkgTool(verifiedCaller, "$targetId:parts:ping"))
            assertEquals(listOf(target.id, caller.id), manager.toolPkgDependencyOrder(listOf(caller, target)).map { it.id })
            manager.setToolPkgSubpackageEnabled(caller.id, "parts", true, caller.contentSha256).getOrThrow()
            host.ledger.grant(caller.id, "host.tool.invoke", true, caller.capabilities)
            var revokeDuringApproval = false
            var approvalsRequested = 0
            approvals.delegate = object : ToolApprovalBridge {
                override suspend fun requestToolApproval(
                    toolName: String,
                    toolCallId: String,
                    argsPreview: String,
                    args: Map<String, Any?>,
                ): ToolApprovalState {
                    assertEquals(registered, toolName)
                    approvalsRequested++
                    if (revokeDuringApproval) host.ledger.grant(caller.id, "host.tool.invoke", false, caller.capabilities)
                    return ToolApprovalState.Approved()
                }
            }
            assertTrue(invoke(manager, caller.id, function) is SkillEngineResult.Error)
            assertEquals(0, approvalsRequested)
            val crossed = withContext(PluginSessionContext(sourceId, origin)) {
                invoke(manager, caller.id, function)
            } as? SkillEngineResult.Success
            assertTrue(JSONObject(requireNotNull(crossed).valueJson).getBoolean("ok"))
            revokeDuringApproval = true
            val revoked = withContext(PluginSessionContext(sourceId, origin)) {
                invoke(manager, caller.id, function)
            }
            assertTrue(revoked is SkillEngineResult.Error)
            assertEquals(2, approvalsRequested)
            manager.setToolPkgSubpackageEnabled(target.id, "parts", false, target.contentSha256).getOrThrow()
            assertFalse(skills.listEnabled().any { it.id == registered })
            assertNull(manager.loadVerifiedFunction(target.id, function))
            assertNull(manager.loadVerifiedPlugin(caller.id))
            assertTrue(invoke(manager, target.id, function) is SkillEngineResult.Error)
            assertTrue(runCatching { manager.resolveToolPkgTool(verifiedCaller, "$targetId:parts:ping") }.isFailure)
        } finally {
            approvals.delegate = previousApprovalDelegate
            listOf(callerKey, targetKey).forEach { id -> if (manager.findPlugin(id) != null) manager.uninstall(id).getOrThrow() }
            sessions.deleteSession(sourceId)
            targetFile.delete()
            callerFile.delete()
        }
    }

    @Test fun previewsAreSessionBoundAndImportRealWorkspaceFilesAndDisabledWorkflow() = runBlocking(Dispatchers.IO) {
        MuseRuntime.ensureData(context).getOrThrow()
        val host = requireNotNull(ToolPkgHost.current())
        val workspace = GlobalContext.get().get<WorkspaceManager>()
        val sessions = GlobalContext.get().get<SessionRepository>()
        val templates = ToolPkgTemplates(host, workspace, sessions, context.cacheDir)
        val source = sessions.createSession()
        val name = "template-" + UUID.randomUUID()
        val file = fixture("synthetic.${UUID.randomUUID()}")
        var installed: PluginManager.InstalledPlugin? = null
        try {
            val plugin = install(host.manager, file).also { installed = it }
            val project = templates.list(ToolPkgTemplates.Kind.PROJECT, plugin.id).single()
            val workflow = templates.list(ToolPkgTemplates.Kind.WORKFLOW, plugin.id).single()
            val folder = File(workspace.rootDir, name)
            val preview = templates.preview(project, source)
            assertFalse(folder.exists())
            assertTrue(runCatching { templates.confirm(preview, "different", name) }.isFailure)
            assertFalse(folder.exists())
            val revoked = templates.preview(project, source)
            host.ledger.grant(plugin.id, "resource.write", false, plugin.capabilities)
            assertTrue(runCatching { templates.confirm(revoked, source, name) }.isFailure)
            assertFalse(folder.exists())
            host.ledger.grant(plugin.id, "resource.write", true, plugin.capabilities)
            val projectReceipt = templates.confirm(templates.preview(project, source), source, name) as? ToolPkgTemplates.Receipt.Project
            assertEquals(name, projectReceipt?.path)
            assertEquals(2, projectReceipt?.files)
            assertEquals("Starter project", File(folder, "README.md").readText())
            assertTrue(File(folder, ".operit/config.json").isFile)
            assertFalse(File(folder, "should-not-exist").exists())
            assertTrue(
                runCatching { templates.confirm(templates.preview(project, source), source, name) }.exceptionOrNull()
                    is WorkspaceManager.ToolPkgProjectNameConflict,
            )
            assertEquals("Starter project", File(folder, "README.md").readText())
            val workflowPreview = templates.preview(workflow, source)
            assertTrue(templates.imported(workflow).isEmpty())
            val saved = templates.confirm(workflowPreview, source) as? ToolPkgTemplates.Receipt.Workflow
            assertEquals("false", saved?.graph?.get("enabled").toString())
            assertEquals(saved?.id, templates.imported(workflow).single().string("id"))
            assertTrue(runCatching { templates.confirm(workflowPreview, source) }.isFailure)
            val cancelled = name + "-cancelled"
            assertTrue(
                runCatching {
                    workspace.instantiateToolPkgProject(cancelled, source, { throw CancellationException("fixture cancelled") }) { stage ->
                        File(stage, "fixture.txt").writeText("staged")
                        1
                    }
                }.exceptionOrNull() is CancellationException,
            )
            assertFalse(File(workspace.rootDir, cancelled).exists())
        } finally {
            installed?.let { host.manager.uninstall(it.id).getOrThrow() }
            if (File(workspace.rootDir, name).exists()) workspace.delete(name)
            sessions.deleteSession(source)
            file.delete()
        }
    }

    private suspend fun install(manager: PluginManager, file: File): PluginManager.InstalledPlugin =
        manager.signAndEnableDraft(installToolPkgTestDraft(manager, file).id).getOrThrow()

    private suspend fun invoke(manager: PluginManager, id: String, function: String): SkillEngineResult {
        val verified = requireNotNull(manager.loadVerifiedPlugin(id))
        return PluginFunctionInvoker(context).call(verified.manifest, verified.entryCode, function, "[{}]", null)
    }

    private fun fixture(id: String, requires: String? = null): File =
        File.createTempFile("toolpkg-container-", ".toolpkg", context.cacheDir).also { file ->
            val deps = requires?.let { """[{"id":"$it","description":"Uses fixture child","min_version":"1.0.0"}]""" } ?: "[]"
            val manifest = """
                {"toolpkg_id":"$id","api_version":"1.2.0","version":"1.0.0","main":"main.js","requires":$deps,
                 "subpackages":[{"id":"parts","entry":"tools.js"}],
                 "resources":[{"key":"wf","path":"workflow.json"},{"key":"dir","path":"workspace","mime":"inode/directory"}],
                 "workflow_templates":[{"id":"quick","resource_key":"wf"}],
                 "workspace_templates":[{"id":"starter","resource_key":"dir","project_type":"template_try"}]}
            """.trimIndent()
            val workflow = """
                {"id":"seed","name":"Quick Chat","enabled":true,
                 "nodes":[{"id":"start","type":"trigger","triggerType":"manual"},{"id":"send","type":"execute","actionType":"send_message_to_ai"}],
                 "connections":[{"id":"link","sourceNodeId":"start","targetNodeId":"send"}]}
            """.trimIndent()
            val body = if (requires == null) "({ok:true})" else "toolCall('$requires:ping',{})"
            val files = mapOf(
                "manifest.json" to manifest,
                "main.js" to "exports.registerToolPkg = () => {};",
                "tools.js" to """/* METADATA {"tools":[{"name":"ping"}]} */ exports.ping = () => $body;""",
                "workflow.json" to workflow,
                "workspace/README.md" to "Starter project",
                "workspace/.operit/config.json" to """{"projectType":"template_try","commands":[{"command":"touch should-not-exist"}]}""",
            )
            ZipOutputStream(file.outputStream()).use { zip ->
                for ((path, data) in files) {
                    zip.putNextEntry(ZipEntry(path))
                    zip.write(data.encodeToByteArray())
                    zip.closeEntry()
                }
            }
        }
}
