package io.zer0.muse.data.plugin

import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.workspace.WorkspaceManager
import io.zer0.muse.workspace.WorkspaceMount
import io.zer0.muse.workspace.WorkspacePathParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

internal class ToolPkgTemplates(
    private val host: ToolPkgHost,
    private val workspace: WorkspaceManager,
    private val sessions: SessionRepository,
    private val scratch: File,
) {
    enum class Kind { WORKFLOW, PROJECT }

    data class Entry(
        val packageId: String,
        val packageName: String,
        val version: String,
        val identity: String,
        val id: String,
        val kind: Kind,
        val name: JsonElement?,
        val description: JsonElement?,
        val projectType: String?,
    )

    sealed interface Contents {
        data class Workflow(val graph: ToolPkgTemplateAssets.Workflow) : Contents
        data class Project(val tree: ToolPkgTemplateAssets.Project) : Contents
    }

    class Preview internal constructor(val entry: Entry, val contents: Contents, internal val sessionId: String?) {
        internal val consumed = AtomicBoolean(false)
    }

    sealed interface Receipt {
        data class Workflow(val id: String, val graph: JsonObject) : Receipt
        data class Project(val path: String, val files: Int) : Receipt
    }

    private val manager get() = host.manager

    suspend fun list(kind: Kind, packageId: String? = null): List<Entry> = withContext(Dispatchers.IO) {
        if (!host.enabled()) return@withContext emptyList()
        manager.list().asSequence()
            .filter { it.enabled && it.toolPkgApi != null && (packageId == null || packageId == it.id) }
            .mapNotNull { manager.loadVerifiedPlugin(it.id) }
            .filter { hasPermission(it, "resource.read") }
            .flatMap { entries(it, kind).asSequence() }.toList()
    }

    suspend fun preview(entry: Entry, sessionId: String?): Preview = withContext(Dispatchers.IO) {
        manager.withToolPkgFiles(entry.packageId) {
            val plugin = verified(entry)
            checkSession(sessionId, entry.kind)
            check(hasPermission(plugin, "resource.read")) { "Template read permission is required" }
            val asset = asset(plugin, entry)
            val contents = when (entry.kind) {
                Kind.WORKFLOW -> Contents.Workflow(ToolPkgTemplateAssets.readWorkflow(plugin, asset))
                Kind.PROJECT -> Contents.Project(ToolPkgTemplateAssets.readProject(plugin, asset, scratch))
            }
            verified(entry)
            check(hasPermission(plugin, "resource.read")) { "Template read permission has changed" }
            Preview(entry, contents, sessionId)
        }
    }

    suspend fun confirm(preview: Preview, sourceSessionId: String?, folder: String = ""): Receipt = withContext(Dispatchers.IO) {
        val entry = preview.entry
        check(preview.sessionId == sourceSessionId && preview.consumed.compareAndSet(false, true)) { "Preview has expired" }
        if (entry.kind == Kind.PROJECT) check(validFolder(folder)) { "Choose a valid workspace folder name" }
        manager.withToolPkgFiles(entry.packageId) {
            val plugin = verified(entry)
            checkSession(sourceSessionId, entry.kind)
            val permissionVersion = host.ledger.permissions.value
            check(host.ledger.claimToolPkg(plugin.id, plugin.capabilities, setOf("resource.read", "resource.write"))) {
                "Template read and write permissions are required"
            }
            val call = coroutineContext
            val checkSnapshot = {
                call.ensureActive()
                check(host.currentPackage(plugin.id, entry.identity) && host.ledger.permissions.value == permissionVersion) {
                    "The package or its permissions changed"
                }
            }
            val checkActive: suspend () -> Unit = {
                checkSnapshot()
                verified(entry)
                checkSession(sourceSessionId, entry.kind)
                checkSnapshot()
            }
            when (val contents = preview.contents) {
                is Contents.Workflow -> {
                    val workflow = contents.graph.imported(entry.id, System.currentTimeMillis())
                    manager.importToolPkgWorkflow(plugin, workflow, checkActive)
                    Receipt.Workflow(requireNotNull(workflow.string("id")), workflow)
                }
                is Contents.Project -> {
                    val asset = asset(plugin, entry)
                    val (path, files) = workspace.instantiateToolPkgProject(folder, sourceSessionId, checkActive) { stage ->
                        ToolPkgTemplateAssets.writeProject(plugin, asset, scratch, stage, checkSnapshot)
                    }
                    Receipt.Project(path, files)
                }
            }
        }
    }

    suspend fun imported(entry: Entry): List<JsonObject> = withContext(Dispatchers.IO) {
        val plugin = verified(entry)
        check(hasPermission(plugin, "resource.read")) { "Template read permission is required" }
        manager.importedToolPkgWorkflows(plugin.id).filter { it.string("templateId") == entry.id }
    }

    private suspend fun verified(entry: Entry): PluginManager.VerifiedPlugin {
        coroutineContext.ensureActive()
        check(host.enabled()) { "Plugins are disabled" }
        val plugin = checkNotNull(manager.loadVerifiedPlugin(entry.packageId)) { "Signed package is unavailable" }
        check(plugin.contentIdentity == entry.identity && entry in entries(plugin, entry.kind)) { "The template changed. Preview it again" }
        return plugin
    }

    private suspend fun checkSession(sessionId: String?, kind: Kind) {
        if (sessionId == null) return
        check(sessionId.isNotBlank() && sessions.getSessionById(sessionId)?.let { it.deletedAt == null } == true) {
            "The source chat is unavailable"
        }
        if (kind == Kind.PROJECT) {
            check(workspace.sessionMountIds(sessionId)?.contains(WorkspaceMount.MAIN_ID) != false) {
                "The source chat cannot write to the default workspace"
            }
        }
    }

    private fun hasPermission(plugin: PluginManager.VerifiedPlugin, capability: String): Boolean =
        capability in host.ledger.grantedCapabilities(plugin.id, plugin.capabilities)

    private fun entries(plugin: PluginManager.VerifiedPlugin, kind: Kind): List<Entry> {
        val bundle = ToolPkgBundle.decode(plugin.extraFiles)
        val declarations = if (kind == Kind.WORKFLOW) bundle.workflows else bundle.workspaces
        return declarations.map { item ->
            Entry(
                plugin.id, plugin.manifest.name, plugin.manifest.version, plugin.contentIdentity,
                requireNotNull(item.string("id")), kind, item["display_name"], item["description"], item.string("project_type"),
            )
        }
    }

    private fun asset(plugin: PluginManager.VerifiedPlugin, entry: Entry): ToolPkgBundle.Asset {
        val bundle = ToolPkgBundle.decode(plugin.extraFiles)
        val declarations = if (entry.kind == Kind.WORKFLOW) bundle.workflows else bundle.workspaces
        val record = declarations.single { it.string("id") == entry.id }
        return bundle.resources.single { it.key.equals(record.string("resource_key"), true) }
    }

    companion object {
        fun hostCatalog(value: JsonElement): JsonElement {
            val response = value as? JsonObject ?: return value
            val pages = response["pages"] as? JsonArray ?: return response
            val nativePages = pages.filterNot { (it as? JsonObject)?.string("kind") == "Template" }
            return JsonObject(response + ("pages" to JsonArray(nativePages)))
        }

        fun validFolder(name: String): Boolean = name.length in 1..96 && WorkspacePathParser.entryName(name) == name &&
            !name.startsWith('.') && ':' !in name && !name.equals("plugins", true)
    }
}
