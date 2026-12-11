package io.zer0.muse.data.assistant

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.tools.SkillExecutor
import io.zer0.muse.tools.ToolRegistry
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
@Config(sdk = [33])
class AssistantToolSelectionTest {
    private val newCatalog = listOf("calculator", "automation_workflow", "workspace_generate_file")
    private lateinit var db: MuseDb
    private lateinit var repo: AssistantRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        repo = AssistantRepository(db.assistantDao(), context, database = db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun startupPreservesBothAnExplicitToolSelectionAndTheRestoredDefault() = runBlocking {
        val chosen = repo.serializeStringList(listOf("calculator"))
        val chosenSkills = repo.serializeStringList(listOf("saved_skill"))
        repo.upsert(AssistantEntity(id = "default", name = "Default", toolIdsJson = chosen, skillIdsJson = chosenSkills))
        repo.ensureDefaultExists("default", newCatalog)
        val migrated = requireNotNull(repo.getById("default"))
        assertEquals(chosen, migrated.toolIdsJson)
        assertEquals(chosenSkills, migrated.skillIdsJson)

        assertTrue(repo.updateToolIdsIfCurrent("default", chosen, emptyList()))
        repo.ensureDefaultExists("default", newCatalog)
        assertEquals("[]", repo.getById("default")?.toolIdsJson)
    }

    @Test
    fun firstInstallUsesActualToolAndBuiltInSkillCatalogs() = runBlocking {
        repo.ensureDefaultExists(catalogToolIds = newCatalog)
        val result = requireNotNull(repo.getById("default"))
        assertEquals(newCatalog, repo.parseToolIds(result))
        assertEquals(SkillExecutor.BUILT_IN_SKILLS.map { it.id }, repo.parseSkillIds(result))
    }

    @Test
    fun upgradesAnUntouchedSeedWhileKeepingSkillEditsAndTheUserDefault() = runBlocking {
        val oldTools = repo.serializeStringList(ToolRegistry.BUILT_IN_TOOL_IDS)
        val chosenSkills = repo.serializeStringList(listOf("saved_skill"))
        repo.upsert(AssistantEntity(id = "default", name = "Renamed", toolIdsJson = oldTools, skillIdsJson = chosenSkills))
        val custom = AssistantEntity(id = "custom", name = "Custom", toolIdsJson = oldTools, enabled = false)
        repo.upsert(custom)

        assertEquals(custom.id, repo.ensureDefaultExists(custom.id, newCatalog))
        val upgraded = requireNotNull(repo.getById("default"))
        assertEquals(newCatalog, repo.parseToolIds(upgraded))
        assertEquals("Renamed", upgraded.name)
        assertEquals(chosenSkills, upgraded.skillIdsJson)
        assertEquals(custom, repo.getById(custom.id))

        assertTrue(repo.updateToolIdsIfCurrent(upgraded.id, upgraded.toolIdsJson, ToolRegistry.BUILT_IN_TOOL_IDS))
        repo.ensureDefaultExists(custom.id, newCatalog)
        assertEquals(oldTools, repo.getById(upgraded.id)?.toolIdsJson)
    }

    @Test
    fun laterStartKeepsTheDeletedBuiltInAssistantAbsent() = runBlocking {
        val custom = AssistantEntity(id = "custom", name = "Custom")
        repo.upsert(custom)
        repo.ensureDefaultExists("default", newCatalog)
        assertEquals(listOf(custom), repo.getAll())
    }

    @Test
    fun rejectsAnOutdatedToolEditAndKeepsChangesToOtherFields() = runBlocking {
        repo.upsert(AssistantEntity(id = "fixture", name = "Initial"))
        repo.update("fixture") { it.copy(name = "Renamed") }
        assertTrue(repo.updateToolIdsIfCurrent("fixture", "[]", listOf("calculator")))
        assertFalse(repo.updateToolIdsIfCurrent("fixture", "[]", listOf("translate")))
        val result = requireNotNull(repo.getById("fixture"))
        assertEquals("Renamed", result.name)
        assertEquals(listOf("calculator"), repo.parseToolIds(result))
    }
}
