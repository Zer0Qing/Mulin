package io.zer0.muse.data.assistant

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.mockk.mockk
import io.zer0.common.Hashing
import io.zer0.muse.currentToolCatalogPolicy
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.SettingsSnapshotPolicy
import io.zer0.muse.data.museSettingsDataStore
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.mcp.McpRegistry
import io.zer0.muse.tools.FindToolsTool
import io.zer0.muse.tools.MemoryActions
import io.zer0.muse.tools.ToolApprovalPolicy
import io.zer0.muse.tools.ToolCategories
import io.zer0.muse.tools.ToolCategory
import io.zer0.muse.tools.ToolConfigStore
import io.zer0.muse.tools.ToolExecutionContext
import io.zer0.muse.tools.ToolExposurePolicy
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.tools.ToolRequirements
import io.zer0.muse.tools.ToolRiskLevel
import io.zer0.muse.tools.ToolSchemaRules
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class DefaultAssistantToolsTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var db: MuseDb
    private lateinit var settings: SettingsRepository
    private lateinit var repo: AssistantRepository
    private lateinit var before: Preferences
    private lateinit var policiesBefore: Map<String, ToolApprovalPolicy?>
    private val actions = setOf(
        "list_memories", "get_memory", "update_memory", "find_duplicate_memories", "merge_memories",
        "organize_memories", "compile_memories", "memory_history", "restore_memory", "memory_statistics",
    )
    private val added = actions + "mcp_login"
    private val original = setOf(
        "save_memory", "search_memory", "delete_memory", "pin_memory", "unpin_memory",
        "remember_preference", "record_experience", "recall_experience", "search_conversation",
        "memory_config_get", "memory_config_set", "note_thought",
    )
    private val oldRuntime = (original + setOf("calculator", "find_tools", "web_search", "workspace_generate_file")).sorted()
    private val runtime = (oldRuntime + added).sorted()
    private val oldStatic = ToolRegistry.BUILT_IN_TOOL_IDS - added - "note_thought"

    @Before
    fun setup() {
        db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).allowMainThreadQueries().build()
        settings = SettingsRepository(context, mockk(relaxed = true))
        repo = reopen()
        runBlocking {
            before = context.museSettingsDataStore.data.first()
            settings.restoreLocalPreferencesForRecovery(emptyPreferences())
            val policies = ToolConfigStore(context)
            policiesBefore = listOf("mcp_login", "update_memory", "merge_memories").associateWith {
                policies.getConfiguredPolicy(it)
            }
            policiesBefore.keys.forEach { policies.setPolicy(it, null) }
        }
    }

    private fun reopen() = AssistantRepository(db.assistantDao(), context, settings, database = db)

    @After
    fun close() {
        db.close()
        runBlocking {
            val policies = ToolConfigStore(context)
            policiesBefore.forEach { (name, value) -> policies.setPolicy(name, value) }
            settings.restoreLocalPreferencesForRecovery(before)
        }
    }

    private fun row(id: String, tools: List<String> = oldRuntime) = AssistantEntity(
        id, "Same name", createdAt = 123L, updatedAt = 456L, toolIdsJson = repo.serializeStringList(tools),
        skillIdsJson = """["keep"]""", useGlobalMemory = id == "default",
    )

    private suspend fun saved(id: String) = requireNotNull(repo.getById(id))

    @Test
    fun corruptToolListsStayClosedAcrossReopenRestoreAndLiveDispatchUntilRepaired() = runBlocking {
        val policies = ToolConfigStore(context)
        val registry = ToolRegistry(context)
        registry.registerMemoryFacts(mockk(relaxed = true))
        val owner = row("default")
        registry.catalogPolicy = { currentToolCatalogPolicy(repo, policies, settings, owner.id) }
        val snapshot = registry.captureDefinitions()
        val routes = io.zer0.muse.tools.RouteTable.snapshot(snapshot.definitions, emptyList(), snapshot.registrations)
        val execution = ToolExecutionContext("main", "work", owner.id, "session", mayUseMemory = { true }, mayExecute = { true })
        val broken = listOf("""["search_memory",""", "{}", "null", "[null]", "[1]", """[""]""", " ", """["x",false]""")
        for (raw in broken) {
            val bad = owner.copy(toolIdsJson = raw, mcpServerIdsJson = """["demo"]""")
            db.assistantDao().upsert(bad)
            repeat(2) { reopen().ensureDefaultExists(catalogToolIds = runtime) }
            repo.reconcileAfterRestore(owner.id)
            val criteria = ToolSchemaRules.criteriaFor(saved(owner.id))
            assertTrue(ToolConfigStore.UNREADABLE in repo.parseToolIds(bad))
            assertFalse((original + added + "find_tools").any { ToolSchemaRules.localSelected(it, criteria) })
            assertFalse(ToolSchemaRules.skillSelected("other", emptySet(), criteria))
            assertTrue(registry.activeRequestTools(routes, snapshot.definitions, execution).isEmpty())
            assertTrue(requireNotNull(registry.toolCatalog(execution)).definitions.isEmpty())
            assertFalse(registry.currentSnapshotRoute(routes, "list_memories", execution))
            assertTrue(registry.execute("list_memories", emptyMap(), execution).isError)
            assertEquals(null, io.zer0.muse.channel.parseChannelToolAllowlist(raw))
            assertFalse(repo.updateMcpTrialAccess(bad, setOf("demo"), setOf("mcp_demo__read")))
            assertEquals(bad, saved(owner.id))
        }
        val expected = saved(owner.id).toolIdsJson
        assertFalse(repo.updateToolIdsIfCurrent(owner.id, "[]", emptyList()))
        assertTrue(repo.updateToolIdsIfCurrent(owner.id, expected, listOf("get_memory")))
        assertTrue(registry.currentSnapshotRoute(routes, "get_memory", execution))
        assertFalse(registry.currentSnapshotRoute(routes, "list_memories", execution))
        assertTrue(repo.updateToolIdsIfCurrent(owner.id, saved(owner.id).toolIdsJson, emptyList()))
        assertTrue(registry.currentSnapshotRoute(routes, "list_memories", execution))
        for (raw in listOf(null, "", "[]", " [ ] ")) assertEquals(emptyList<String>(), DefaultAssistantTools.parseSelection(raw))
    }

    @Test
    fun implicitDefaultUsesVisibleToolsWhenMcpRegistrationIsLate() = runBlocking {
        assertEquals("default", settings.getDefaultAssistantId())
        val id = repo.ensureDefaultExists(catalogToolIds = runtime - "mcp_login")
        val fresh = saved(id)
        assertEquals(runtime.toSet(), repo.parseToolIds(fresh).toSet())
        assertTrue(fresh.useGlobalMemory && fresh.memoryEnabled)
        assertEquals("[]", fresh.mcpServerIdsJson)
        assertTrue(ToolRegistry.BUILT_IN_TOOL_IDS.containsAll(original + added))
        assertEquals(actions, MemoryActions.names)
        assertEquals(original + added, DefaultAssistantTools.defaults)
        for (name in added) {
            assertEquals(ToolCategory.OPTIONAL, ToolCategories.categoryOf(name))
            assertTrue(name in ToolRequirements.registeredNames())
            assertTrue(ToolCategories.permissionOf(name).isEmpty())
            assertTrue(ToolRequirements.isUsable(name, emptySet()))
        }
    }

    @Test
    fun ordered329SnapshotsUpgradeOnceEvenWhenStartupAlreadyCheckedThem() = runBlocking {
        assertEquals("d42adf85e54b978ea94cc444b6a8e06df35cb8eeb17dabcd82c9aa20e25fae82",
            Hashing.sha256Hex(oldStatic.joinToString("\n")))
        val prefs = context.getSharedPreferences("muse_migration", Context.MODE_PRIVATE)
        prefs.edit().putLong("default_catalog_checked_creation", 123L).apply()
        for (snapshot in listOf(oldStatic, oldRuntime)) {
            val before = row("default", snapshot).copy(name = "My choice", memoryEnabled = false, useGlobalMemory = false)
            db.assistantDao().upsert(before)
            val expected = (snapshot + added + "note_thought").distinct()
            repeat(2) {
                reopen().ensureDefaultExists(catalogToolIds = runtime)
                val after = saved("default")
                assertEquals(before, after.copy(toolIdsJson = before.toolIdsJson))
                assertEquals(expected.toSet(), repo.parseToolIds(after).toSet())
                assertEquals(expected.size, repo.parseToolIds(after).size)
                assertEquals(snapshot, repo.parseToolIds(after).take(snapshot.size))
            }
        }
    }

    @Test
    fun boundTrialSuffixSurvivesButCannotTurnAPartialSelectionIntoADefault() = runBlocking {
        val trial = "mcp_demo__read"
        val original = row("default", oldRuntime + trial).copy(mcpServerIdsJson = """["demo"]""")
        db.assistantDao().upsert(original)
        repo.ensureDefaultExists(catalogToolIds = runtime)
        val migrated = saved("default")
        assertEquals(original, migrated.copy(toolIdsJson = original.toolIdsJson))
        assertEquals((runtime + trial).toSet(), repo.parseToolIds(migrated).toSet())
        for (row in listOf(
            original.copy(mcpServerIdsJson = "[]"),
            original.copy(toolIdsJson = repo.serializeStringList(oldRuntime - "pin_memory" + trial)),
        )) {
            db.assistantDao().upsert(row)
            repo.reconcileAfterRestore(row.id)
            assertEquals(row, saved(row.id))
        }
    }

    @Test
    fun partialReorderedInheritedAndRestrictedSelectionsAreNeverExpanded() = runBlocking {
        for (ids in listOf(
            emptyList(), listOf("find_tools"), oldRuntime - "save_memory", oldRuntime.reversed(),
            oldStatic - "pin_memory", runtime - "mcp_login", runtime - "get_memory", oldRuntime + "private_tool",
        )) {
            val current = row("default", ids)
            db.assistantDao().upsert(current)
            repo.ensureDefaultExists(catalogToolIds = runtime)
            repo.reconcileAfterRestore("default")
            assertEquals(current, saved("default"))
            if (ids.isEmpty()) {
                val inherited = ToolSchemaRules.criteriaFor(current)
                assertTrue(actions.all { ToolSchemaRules.localSelected(it, inherited) })
                assertFalse(ToolSchemaRules.localSelected("mcp_login", inherited))
                assertTrue(ToolSchemaRules.localSelected("mcp_login", inherited.copy(mcpServerIds = setOf("demo"))))
            }
        }
    }

    @Test
    fun switchingAndFallbackTargetOnlyTheActiveIdentityAcrossSpaces() = runBlocking {
        val first = row("default")
        val second = row("second")
        val third = row("third")
        db.assistantDao().insertAll(listOf(first, second, third))
        settings.saveDefaultAssistantId(second.id)
        assertEquals(second.id, repo.ensureDefaultExists(first.id, runtime))
        assertTrue(repo.parseToolIds(saved(second.id)).containsAll(added))
        assertEquals(first, saved(first.id))
        assertEquals(third, saved(third.id))
        settings.saveCurrentSpaceId("work")
        repo.selectDefault(first.id)
        assertTrue(repo.parseToolIds(saved(first.id)).containsAll(added))
        repo.selectDefault(third.id)
        val selected = saved(third.id)
        assertFalse(selected.useGlobalMemory)
        assertTrue(repo.parseToolIds(selected).containsAll(added))
        settings.saveCurrentSpaceId("home")
        assertEquals("home", settings.currentSpaceIdFlow.first())
        repo.ensureDefaultExists(catalogToolIds = runtime)
        assertEquals(selected, saved(third.id))
        repo.setEnabled(third.id, false)
        assertFalse(saved(third.id).enabled)
        assertTrue(settings.getDefaultAssistantId() != third.id)
    }

    @Test
    fun exactOptOutTravelsWithFullBackupAndAnOldSnapshotCanReenter() = runBlocking {
        val chosen = row("chosen")
        db.assistantDao().insertAll(listOf(chosen, row("default")))
        repo.ensureDefaultExists(catalogToolIds = runtime)
        repo.selectDefault(chosen.id)
        val migrated = saved(chosen.id)
        assertTrue(repo.parseToolIds(migrated).containsAll(added))
        assertTrue(repo.updateToolIdsIfCurrent(chosen.id, migrated.toolIdsJson, oldRuntime))
        repo.selectDefault("default")
        repo.selectDefault(chosen.id)
        reopen().ensureDefaultExists(catalogToolIds = runtime)
        assertEquals(chosen, saved(chosen.id))

        val snapshot = settings.exportSettingsSnapshot()
        val marker = SettingsSnapshotPolicy.STRING_SET_PREFIX + SettingsSnapshotPolicy.EXPLICIT_ASSISTANT_TOOLS
        assertEquals(chosen.id, snapshot["default_assistant_id"])
        assertTrue(marker in snapshot)
        val legacy = mapOf(SettingsSnapshotPolicy.PORTABLE_CONTENT to "1")
        settings.restoreSettingsSnapshot(legacy)
        assertEquals("default", settings.getDefaultAssistantId())
        assertFalse(marker in settings.exportSettingsSnapshot())
        settings.restoreSettingsSnapshot(snapshot)
        assertEquals(chosen.id, settings.getDefaultAssistantId())
        repo.reconcileAfterRestore(chosen.id)
        assertEquals(chosen, saved(chosen.id))
        settings.restoreSettingsSnapshot(legacy)
        db.assistantDao().upsert(row("default"))
        repeat(2) { repo.reconcileAfterRestore(settings.getDefaultAssistantId()) }
        assertEquals(runtime.toSet(), repo.parseToolIds(saved("default")).toSet())
        assertEquals(chosen, saved(chosen.id))
    }

    @Test
    fun failedUpgradeDoesNotConsumeTheSeedAndStaleEditsCannotUndoARetry() = runBlocking {
        val old = row("default")
        db.assistantDao().upsert(old)
        val sql = db.openHelper.writableDatabase
        sql.execSQL("CREATE TRIGGER block_tool_update BEFORE UPDATE OF toolIdsJson ON assistants BEGIN SELECT RAISE(ABORT, 'fixture'); END")
        try {
            assertTrue(runCatching { repo.ensureDefaultExists(catalogToolIds = runtime) }.isFailure)
            assertEquals(old, saved(old.id))
        } finally {
            sql.execSQL("DROP TRIGGER block_tool_update")
        }
        reopen().ensureDefaultExists(catalogToolIds = runtime)
        assertFalse(repo.updateToolIdsIfCurrent(old.id, old.toolIdsJson, listOf("find_tools")))
        assertEquals(runtime.toSet(), repo.parseToolIds(saved(old.id)).toSet())
    }

    @Test
    fun accountAndGuestTransitionsKeepLocalChoicesButNeverMatchAnotherCreation() = runBlocking {
        val owner = row("default")
        db.assistantDao().upsert(owner)
        settings.mockLogin("Fixture")
        repo.ensureDefaultExists(catalogToolIds = runtime)
        assertTrue(repo.updateToolIdsIfCurrent(owner.id, saved(owner.id).toolIdsJson, oldRuntime))
        settings.logout()
        settings.enterGuestMode()
        reopen().ensureDefaultExists(catalogToolIds = runtime)
        assertEquals(owner, saved(owner.id))
        settings.mockLogin("Other")
        val replacement = owner.copy(createdAt = owner.createdAt + 1)
        db.assistantDao().upsert(replacement)
        repo.reconcileAfterRestore(owner.id)
        assertTrue(repo.parseToolIds(saved(owner.id)).containsAll(added))
    }

    @Test
    fun currentCatalogRespectsMemorySwitchesAndDeniedToolsWithNoServer() = runBlocking {
        val owner = row("default", runtime).copy(mcpServerIdsJson = """["demo"]""")
        db.assistantDao().upsert(owner)
        val policies = ToolConfigStore(context)
        suspend fun allowed() = currentToolCatalogPolicy(repo, policies, settings, owner.id).let { criteria ->
            assertEquals(setOf("demo"), criteria.mcpServerIds)
            (original + added).filterTo(mutableSetOf()) { ToolSchemaRules.localSelected(it, criteria) }
        }
        val configAndLogin = setOf("memory_config_get", "memory_config_set", "mcp_login")
        settings.saveMemoryEnabled(false)
        assertEquals(configAndLogin, allowed())
        settings.saveMemoryEnabled(true)
        db.assistantDao().upsert(owner.copy(memoryEnabled = false))
        assertEquals(configAndLogin, allowed())
        db.assistantDao().upsert(owner.copy(useGlobalMemory = false))
        assertEquals(configAndLogin, allowed())
        db.assistantDao().upsert(owner)
        policies.setPolicy("mcp_login", ToolApprovalPolicy.ALWAYS_DENY)
        policies.setPolicy("update_memory", ToolApprovalPolicy.ALWAYS_DENY)
        repo.ensureDefaultExists(catalogToolIds = runtime)
        assertEquals((original + added) - "mcp_login" - "update_memory", allowed())
        assertEquals(ToolApprovalPolicy.ALWAYS_DENY, policies.getConfiguredPolicy("mcp_login"))
        assertEquals(null, policies.getConfiguredPolicy("merge_memories"))
        assertEquals(owner.mcpServerIdsJson, saved(owner.id).mcpServerIdsJson)
        val denied = ToolSchemaRules.criteriaFor(owner, setOf(ToolConfigStore.UNREADABLE))
        assertFalse(added.any { ToolSchemaRules.localSelected(it, denied) })
    }

    @Test
    fun unconfiguredLoginIsSelectedButCannotBeAdvertisedOrChangeBindings() = runBlocking {
        val registry = ToolRegistry(context)
        val mcp = McpRegistry(registry, settings, context, repo, ToolConfigStore(context))
        try {
            val registered = registry.defaultAssistantToolIds()
            assertTrue("mcp_login" in registered)
            assertFalse(registered.any { it.startsWith("mcp_mgmt_") })
            val owner = saved(repo.ensureDefaultExists(catalogToolIds = registered))
            assertTrue("mcp_login" in repo.parseToolIds(owner))
            assertFalse(ToolSchemaRules.localSelected("mcp_login", ToolSchemaRules.criteriaFor(owner)))
            assertEquals("[]", owner.mcpServerIdsJson)
            val execution = ToolExecutionContext(
                "main", "default", owner.id, "session", messageId = "turn", toolCallId = "call",
            )
            val reply = registry.executeFromJson("mcp_login", "{}", execution)
            assertTrue(reply.startsWith("Error:"))
            assertTrue(mcp.servers.value.isEmpty())
            assertTrue(mcp.serversState.value.isEmpty())
            assertTrue(settings.mcpServersFlow.first().isEmpty())
            assertEquals(owner, saved(owner.id))
        } finally {
            mcp.shutdown()
        }
    }

    @Test
    fun largeRegistryFiltersDiscoveryAndExecutionByCurrentAccess() = runBlocking {
        val registry = ToolRegistry(context)
        registry.registerMemoryFacts(mockk(relaxed = true))
        val login = ToolRegistry.ToolDef("mcp_login", "MCP login", emptyMap(),
            category = "mcp", riskLevel = ToolRiskLevel.SAFE)
        assertFalse(registry.registerScopedJson(login) { _, _ -> "wrong" })
        assertTrue(registry.registerMcpLogin(login) { _, _ -> "unconfigured" })
        registry.register(login.copy(name = "mcp_external__action")) { "external" }
        repeat(24) { registry.register(login.copy(name = "other_$it", category = "built-in")) { "unused" } }
        val names = registry.defaultAssistantToolIds()
        assertTrue(names.containsAll(added))
        assertFalse("mcp_external__action" in names)
        repo.ensureDefaultExists(catalogToolIds = names)
        val owner = saved("default").copy(mcpServerIdsJson = """["demo"]""")
        db.assistantDao().upsert(owner)
        val policies = ToolConfigStore(context)
        registry.catalogPolicy = { currentToolCatalogPolicy(repo, policies, settings, owner.id) }
        val criteria = ToolSchemaRules.criteriaFor(owner)
        val tools = ToolSchemaRules.selectLocalTools(registry.listToolsAsToolDefinitions(), criteria)
        assertTrue(tools.size > 20)
        fun visible(text: String) = ToolExposurePolicy.filterToolsForRequest(text, tools).map { it.name }
        assertTrue(visible("整理我的记忆").containsAll(actions))
        assertTrue("mcp_login" in visible("引导我登录 MCP"))
        assertFalse("mcp_login" in visible("你好"))
        assertTrue("find_duplicate_memories" in visible("只列出重复记忆"))
        assertFalse("merge_memories" in visible("只列出重复记忆"))
        assertFalse(ToolExposurePolicy.shouldRequireTool("帮我登录 MCP", emptyList()))
        registry.setVisibleTools("session", names.toSet(), criteria)
        val execution = ToolExecutionContext("main", "work", owner.id, "session", mayUseMemory = { true }, mayExecute = { true })
        val discovery = FindToolsTool.execute(mapOf("query" to "list_memories"), registry, execution)
        assertTrue(discovery.contains("list_memories"))
        val revoked = execution.copy(mayUseMemory = { false })
        assertTrue(registry.execute("list_memories", emptyMap(), revoked).isError)
        assertTrue(registry.execute("list_memories", mapOf("space_id" to "other"), execution).isError)
        assertTrue(registry.execute("list_memories", mapOf("assistant_id" to "other"), execution).isError)
        settings.saveMemoryEnabled(false)
        val paused = requireNotNull(registry.toolCatalog(execution)).definitions.map { it.name }
        assertFalse(paused.any { it in actions })
        assertTrue("mcp_login" in paused)
        assertFalse("mcp_external__action" in paused)
        policies.setPolicy("mcp_login", ToolApprovalPolicy.ALWAYS_DENY)
        assertFalse(requireNotNull(registry.toolCatalog(execution)).definitions.any { it.name == "mcp_login" })
        assertEquals(owner.mcpServerIdsJson, saved(owner.id).mcpServerIdsJson)
    }
}
