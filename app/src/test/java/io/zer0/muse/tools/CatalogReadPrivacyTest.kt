package io.zer0.muse.tools

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.mockk
import io.zer0.muse.data.artifact.ArtifactRepository
import io.zer0.muse.data.skill.SkillEntity
import io.zer0.muse.data.skill.SkillRepository
import io.zer0.muse.workspace.MountProvider
import io.zer0.muse.workspace.WorkspaceDefaultDirectory
import io.zer0.muse.workspace.WorkspaceLocation
import io.zer0.muse.workspace.WorkspaceManager
import io.zer0.muse.workspace.WorkspaceMount
import io.zer0.muse.workspace.WorkspaceSessionBindingStore
import io.zer0.muse.workspace.artifactMoveIdentity
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CatalogReadPrivacyTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @get:Rule
    val folder = TemporaryFolder()

    private fun write(root: File, relative: String, text: String): File {
        return File(root, relative).apply {
            parentFile?.mkdirs()
            writeText(text, Charsets.UTF_8)
        }
    }

    private fun context(session: String): ToolExecutionContext {
        return ToolExecutionContext("main", "test", assistantId = "assistant-$session", sessionId = session)
    }

    @Test
    fun resolverOnlyReadsAuthorizedWorkspaceAndRealToolOutputs() {
        val workspace = folder.newFolder("workspace")
        val files = folder.newFolder("files")
        val cache = folder.newFolder("cache")
        val downloads = folder.newFolder("downloads")
        write(workspace, "notes/plan.txt", "workspace-plan")
        write(files, "tool_outputs/real.txt", "real-output")
        write(workspace, "tool_outputs/shadow.txt", "shadow-output")
        write(files, "tool_outputs/both.txt", "real-both")
        write(workspace, "tool_outputs/both.txt", "shadow-both")
        write(files, "conversation_tree_snapshots/item.json.drafts/root.json", "draft-secret")
        write(files, "workspace_session_mounts.json", "mount-secret")
        write(files, "connector_configs.json", "connector-secret")
        write(files, "datastore/muse_settings.preferences_pb", "settings-secret")
        write(cache, "private.txt", "cache-secret")
        write(downloads, "private.txt", "download-secret")
        val movedWorkspace = File(downloads, "Muse").apply { mkdirs() }
        write(movedWorkspace, "notes/moved.txt", "moved-workspace")

        fun read(path: String, root: File = workspace) = resolveToolRead(path, root, files, cache, downloads)

        assertEquals("workspace-plan", (read("notes/plan.txt") as ToolReadResolution.Found).file.readText())
        assertEquals("moved-workspace", (read("notes/moved.txt", movedWorkspace) as ToolReadResolution.Found).file.readText())
        assertEquals("real-output", (read("tool_outputs:/real.txt") as ToolReadResolution.Found).file.readText())
        assertEquals("real-output", (read("tool_outputs/real.txt") as ToolReadResolution.Found).file.readText())
        assertEquals("real-both", (read("tool_outputs:/both.txt") as ToolReadResolution.Found).file.readText())
        assertEquals(ToolReadResolution.Ambiguous, read("tool_outputs/both.txt"))
        assertEquals(ToolReadResolution.Missing, read("tool_outputs/shadow.txt"))

        for (private in listOf(
            "conversation_tree_snapshots/item.json.drafts/root.json",
            "workspace_session_mounts.json",
            "connector_configs.json",
            "datastore/muse_settings.preferences_pb",
            "private.txt",
        )) {
            assertFalse("$private 不得从 workspace/cache/downloads 回退命中", read(private) is ToolReadResolution.Found)
        }
        assertEquals(ToolReadResolution.Invalid, read("tool_outputs:/../real.txt"))
        assertEquals(ToolReadResolution.Invalid, read("../files/conversation_tree_snapshots/item.json.drafts/root.json"))
        assertEquals(ToolReadResolution.Invalid, read(files.absolutePath + "/conversation_tree_snapshots/item.json.drafts/root.json"))
        assertEquals(ToolReadResolution.Invalid, read("tool_outputs:/a\\b"))
        assertEquals(ToolReadResolution.Invalid, read("C:/private.txt"))
    }

    @Test
    fun readFileToolAndSkillEntryPointsRejectPrivateRecordsAndRevalidate() = runBlocking {
        val workspaceRoot = WorkspaceLocation.resolve(context)
        val filesDir = context.filesDir
        write(workspaceRoot, "notes/plan.txt", "workspace-plan")
        write(filesDir, "tool_outputs/capture.txt", "real-output")
        val privateFiles = mapOf(
            "conversation_tree_snapshots/item.json.drafts/root.json" to "draft-secret",
            "workspace_session_mounts.json" to "mount-secret",
            "connector_configs.json" to "connector-secret",
            "datastore/muse_settings.preferences_pb" to "settings-secret",
        )
        privateFiles.forEach { (path, secret) -> write(filesDir, path, secret) }
        write(context.cacheDir, "private-cache.txt", "cache-secret")

        suspend fun readTool(path: String): String {
            return FileTools.execute(FileTools.NAME_READ_FILE, mapOf("path" to path), context, workspaceRoot)
        }

        assertEquals("workspace-plan", readTool("notes/plan.txt"))
        assertEquals("real-output", readTool("tool_outputs:/capture.txt"))
        assertEquals("real-output", readTool("tool_outputs/capture.txt"))
        for ((path, secret) in privateFiles) {
            val denied = readTool(path)
            assertTrue("$path 应被拒绝: $denied", denied.startsWith("[错误]"))
            assertFalse("$path 不得泄露内容", denied.contains(secret))
        }
        assertFalse(readTool("private-cache.txt").contains("cache-secret"))
        assertFalse(readTool("../files/conversation_tree_snapshots/item.json.drafts/root.json").contains("draft-secret"))

        val skill = SkillFileToolsImpl(context, OkHttpClient())
        assertEquals("workspace-plan", skill.execReadFile(mapOf("path" to "notes/plan.txt")))
        assertEquals("real-output", skill.execReadFile(mapOf("path" to "tool_outputs:/capture.txt")))
        assertEquals("real-output", skill.execReadFile(mapOf("path" to "tool_outputs/capture.txt")))
        for ((path, secret) in privateFiles) {
            val denied = skill.execReadFile(mapOf("path" to path))
            assertFalse("$path 不得泄露内容", denied.contains(secret))
        }
        val listed = skill.execListDir(mapOf("path" to ""))
        assertTrue(listed, listed.contains("notes"))
        for (name in listOf("conversation_tree_snapshots", "datastore", "workspace_session_mounts.json", "connector_configs.json")) {
            assertFalse("$name 不得被列出: $listed", listed.contains(name))
        }
        assertFalse(skill.execListDir(mapOf("path" to "conversation_tree_snapshots")).contains("item.json.drafts"))
        assertTrue(skill.execListDir(mapOf("path" to "tool_outputs")).contains("capture.txt"))
        assertTrue(File(filesDir, "workspace_session_mounts.json").delete())

        val written = skill.execWriteFile(mapOf("path" to "notes/skill.txt", "content" to "skill-write"))
        assertFalse(written.contains("越权"))
        assertEquals("skill-write", File(workspaceRoot, "notes/skill.txt").readText())
        assertFalse(File(filesDir, "notes/skill.txt").exists())
        assertEquals("skill-write", skill.execReadFile(mapOf("path" to "notes/skill.txt")))

        val registry = ToolRegistry(context)
        FileToolsRegistrar(registry, context, workspaceRoot)
        val bindings = WorkspaceSessionBindingStore(context)
        val user = "fake-user-read"
        assertEquals(
            "workspace-plan",
            registry.executeFromJson("read_file", """{"path":"notes/plan.txt"}""", context(user)),
        )
        assertEquals(
            "real-output",
            registry.executeFromJson("read_file", """{"path":"tool_outputs:/capture.txt"}""", context(user)),
        )
        val draft = registry.executeFromJson(
            "read_file",
            """{"path":"conversation_tree_snapshots/item.json.drafts/root.json"}""",
            context(user),
        )
        assertTrue(draft.startsWith("[错误]"))
        assertFalse(draft.contains("draft-secret"))

        assertTrue(bindings.setAllowed(user, setOf("main")))
        val refused = registry.executeFromJson("read_file", """{"path":"notes/plan.txt"}""", context(user))
        assertTrue(refused, refused.contains("目录授权"))
        assertFalse(refused.contains("workspace-plan"))
        assertTrue(bindings.setAllowed(user, emptySet()))
        assertEquals(
            "workspace-plan",
            registry.executeFromJson("read_file", """{"path":"notes/plan.txt"}""", context(user)),
        )

        val repository = mockk<SkillRepository>()
        val skillEntity = SkillEntity("fixture-read", "fixture", "fixture", implementationKotlin = "read_file")
        coEvery { repository.listEnabledByIds(any()) } returns listOf(skillEntity)
        val executor = SkillExecutor(
            context,
            OkHttpClient(),
            skillRepository = repository,
            chatService = mockk(),
            assistantRepository = mockk(),
            agentConcurrencyLimiter = mockk(),
            fileTools = skill,
        )
        val skillUser = "fake-user-skill"
        assertTrue(executor.execute(skillEntity, """{"path":"notes/plan.txt"}""", sessionId = skillUser).contains("workspace-plan"))
        assertFalse(
            executor.execute(
                skillEntity,
                """{"path":"conversation_tree_snapshots/item.json.drafts/root.json"}""",
                sessionId = skillUser,
            ).contains("draft-secret"),
        )
        assertTrue(executor.execute(skillEntity, """{"path":"tool_outputs:/capture.txt"}""", sessionId = skillUser) == "real-output")
        assertTrue(bindings.setAllowed(skillUser, setOf("main")))
        val blockedSkill = executor.execute(skillEntity, """{"path":"notes/plan.txt"}""", sessionId = skillUser)
        assertTrue(blockedSkill, blockedSkill.contains("目录授权"))
        assertFalse(blockedSkill.contains("workspace-plan"))
        assertTrue(bindings.setAllowed(skillUser, emptySet()))
        assertTrue(executor.execute(skillEntity, """{"path":"notes/plan.txt"}""", sessionId = skillUser).contains("workspace-plan"))
    }

    @Test
    fun workspaceToolsAndBindingsRevalidateAcrossUsersAndAssistants() = runBlocking {
        val manager = WorkspaceManager(context)
        val workspaceRoot = WorkspaceLocation.resolve(context)
        write(workspaceRoot, "notes/main.txt", "main-note")
        write(context.filesDir, "tool_outputs/out-1.txt", "output-1")
        val dirA = folder.newFolder("dir-a")
        val dirB = folder.newFolder("dir-b")
        write(dirA, "alpha.txt", "alpha")
        write(dirB, "beta.txt", "beta")
        val mountA = WorkspaceMount("work-a", "A", MountProvider.LOCAL, rootPath = dirA.absolutePath, createdAt = 11)
        val mountB = WorkspaceMount("work-b", "B", MountProvider.LOCAL, rootPath = dirB.absolutePath, createdAt = 12)
        assertTrue(manager.upsertMount(mountA) is io.zer0.muse.workspace.WorkspaceMountStore.MountStoreResult.Success)
        assertTrue(manager.upsertMount(mountB) is io.zer0.muse.workspace.WorkspaceMountStore.MountStoreResult.Success)

        val registry = ToolRegistry(context)
        FileToolsRegistrar(registry, context, workspaceRoot)
        WorkspaceToolsRegistrar(registry, manager, mockk<ArtifactRepository>(relaxed = true))
        val bindings = WorkspaceSessionBindingStore(context)

        suspend fun readFile(session: String, path: String) =
            registry.executeFromJson("read_file", """{"path":"$path"}""", context(session))

        suspend fun workspaceRead(session: String, path: String) =
            registry.executeFromJson("workspace_read", """{"path":"$path"}""", context(session))

        suspend fun workspaceList(session: String, path: String) =
            registry.executeFromJson("workspace_list", """{"path":"$path"}""", context(session))

        suspend fun workspaceMounts(session: String): String {
            return registry.executeFromJson("workspace_mounts", "{}", context(session))
        }

        fun body(text: String) = text.lines().last()

        assertEquals("main-note", readFile("user-0", "notes/main.txt"))
        assertEquals("main-note", body(workspaceRead("user-0", "notes/main.txt")))
        assertEquals("output-1", body(workspaceRead("user-0", "tool_outputs:/out-1.txt")))

        assertTrue(bindings.setAllowed("user-a", setOf("work-a")))
        assertTrue(bindings.setAllowed("user-b", setOf("work-b")))
        assertEquals("alpha", body(workspaceRead("user-a", "work-a:/alpha.txt")))
        assertFalse(workspaceRead("user-a", "work-b:/beta.txt").contains("beta"))
        assertFalse(workspaceRead("user-a", "tool_outputs:/out-1.txt").contains("output-1"))
        assertFalse(workspaceRead("user-a", "notes/main.txt").contains("main-note"))
        val listA = workspaceList("user-a", "")
        assertTrue(listA, listA.contains("work-a"))
        assertFalse(listA, listA.contains("work-b"))
        assertFalse(listA, listA.contains("tool_outputs"))
        val mountsA = workspaceMounts("user-a")
        assertTrue(mountsA, mountsA.contains("work-a"))
        assertFalse(mountsA, mountsA.contains("work-b"))
        assertFalse(mountsA, mountsA.contains("tool_outputs"))
        assertTrue(workspaceList("user-a", "work-a:/").contains("alpha.txt"))
        assertEquals("beta", body(workspaceRead("user-b", "work-b:/beta.txt")))
        assertFalse(workspaceRead("user-b", "work-a:/alpha.txt").contains("alpha"))
        assertTrue(readFile("user-a", "notes/main.txt").contains("目录授权"))
        assertFalse(readFile("user-a", "tool_outputs:/out-1.txt").contains("output-1"))

        assertTrue(bindings.setAllowed("user-a", setOf("work-b")))
        assertFalse(workspaceRead("user-a", "work-a:/alpha.txt").contains("alpha"))
        assertEquals("beta", body(workspaceRead("user-a", "work-b:/beta.txt")))
        val switched = workspaceList("user-a", "")
        assertTrue(switched.contains("work-b"))
        assertFalse(switched.contains("work-a"))
        assertTrue(readFile("user-a", "notes/main.txt").contains("目录授权"))

        assertTrue(manager.replaceSessionMountScope("user-a", emptySet()))
        assertFalse(workspaceRead("user-a", "work-b:/beta.txt").contains("beta"))
        val revoked = workspaceList("user-a", "")
        assertFalse(revoked.contains("work-a"))
        assertFalse(revoked.contains("work-b"))
        assertTrue(readFile("user-a", "notes/main.txt").contains("目录授权"))
        assertTrue(bindings.setAllowed("user-a", setOf("work-a")))
        assertEquals("alpha", body(workspaceRead("user-a", "work-a:/alpha.txt")))

        assertTrue(
            bindings.setAssistantDirectory(
                "assistant-a",
                WorkspaceDefaultDirectory(22, mountA.id, mountA.artifactMoveIdentity(), mountA.label),
            ),
        )
        assertTrue(
            bindings.setAssistantDirectory(
                "assistant-b",
                WorkspaceDefaultDirectory(22, mountB.id, mountB.artifactMoveIdentity(), mountB.label),
            ),
        )
        bindings.seedAssistantDirectory("chat-a1", "assistant-a", 22)
        bindings.seedAssistantDirectory("chat-b1", "assistant-b", 22)
        assertEquals(setOf("work-a"), bindings.sessionDirectory("chat-a1").currentScope(mountA))
        assertEquals(emptySet<String>(), bindings.sessionDirectory("chat-a1").currentScope(mountB))
        assertEquals("alpha", body(workspaceRead("chat-a1", "work-a:/alpha.txt")))
        assertFalse(workspaceRead("chat-a1", "work-b:/beta.txt").contains("beta"))
        assertEquals("beta", body(workspaceRead("chat-b1", "work-b:/beta.txt")))
        assertFalse(workspaceRead("chat-b1", "work-a:/alpha.txt").contains("alpha"))
        val assistantMountsA = workspaceMounts("chat-a1")
        assertTrue(assistantMountsA, assistantMountsA.contains("work-a"))
        assertFalse(assistantMountsA, assistantMountsA.contains("work-b"))
        val assistantMountsB = workspaceMounts("chat-b1")
        assertTrue(assistantMountsB, assistantMountsB.contains("work-b"))
        assertFalse(assistantMountsB, assistantMountsB.contains("work-a"))
        assertTrue(readFile("chat-a1", "notes/main.txt").contains("目录授权"))

        assertTrue(
            bindings.setAssistantDirectory(
                "assistant-a",
                WorkspaceDefaultDirectory(22, mountB.id, mountB.artifactMoveIdentity(), mountB.label),
            ),
        )
        bindings.seedAssistantDirectory("chat-a2", "assistant-a", 22)
        assertEquals(setOf("work-b"), bindings.sessionDirectory("chat-a2").currentScope(mountB))
        assertEquals("beta", body(workspaceRead("chat-a2", "work-b:/beta.txt")))
        assertFalse(workspaceRead("chat-a2", "work-a:/alpha.txt").contains("alpha"))
        assertEquals("alpha", body(workspaceRead("chat-a1", "work-a:/alpha.txt")))
        assertFalse(workspaceRead("chat-a1", "work-b:/beta.txt").contains("beta"))

        assertTrue(manager.removeMount("work-a"))
        assertFalse(workspaceRead("user-a", "work-a:/alpha.txt").contains("alpha"))
        assertFalse(workspaceRead("chat-a1", "work-a:/alpha.txt").contains("alpha"))
        assertEquals(emptySet<String>(), bindings.sessionDirectory("user-a").allowed)
        assertTrue(readFile("user-a", "notes/main.txt").contains("目录授权"))
        assertEquals(emptySet<String>(), bindings.sessionDirectory("chat-a1").currentScope(null))
    }
}
