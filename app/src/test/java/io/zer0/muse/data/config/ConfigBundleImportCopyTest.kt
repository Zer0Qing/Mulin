package io.zer0.muse.data.config

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.tools.ToolSchemaRules
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ConfigBundleImportCopyTest {
    @Test
    fun repeatedImportDoesNotOverwriteEditedCopyOrGlobalWorldbook() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        try {
            val current = ConfigBundleTestData.assistant(systemPrompt = "我的提示词")
            val global = ConfigBundleTestData.worldBook(content = "本机词条")
            db.assistantDao().upsert(current)
            db.worldBookDao().upsert(global)
            val bundle = ConfigBundleTestData.bundle()
            assertTrue(ConfigBundleImporter.importCopy(db, bundle, emptyList()))
            val copy = db.assistantDao().getAll().single { it.id != current.id }
            db.assistantDao().upsert(copy.copy(systemPrompt = "编辑过的副本"))
            assertFalse(ConfigBundleImporter.importCopy(db, bundle.copy(exportedAt = bundle.exportedAt + 1L), emptyList()))
            assertEquals(2, db.assistantDao().getAll().size)
            assertEquals("编辑过的副本", db.assistantDao().getById(copy.id)?.systemPrompt)
            assertEquals(current, db.assistantDao().getById(current.id))
            assertEquals(global, db.worldBookDao().getById(global.id))
            val importedBook = db.worldBookDao().getAll().single { it.id != global.id }
            assertEquals(copy.id, importedBook.assistantId)
            assertTrue(ToolSchemaRules.parseIdList(copy.lorebookIdsJson).isEmpty())
        } finally {
            db.close()
        }
    }

    @Test
    fun invalidReferencesCannotExpandToEveryLocalSkill() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        try {
            val available = ConfigBundleTestData.skill(id = "available")
            val disabled = ConfigBundleTestData.skill(id = "paused").copy(enabled = false)
            db.skillDao().upsert(available)
            db.skillDao().upsert(disabled)
            db.skillDao().upsert(ConfigBundleTestData.skill(id = "other"))
            suspend fun candidates(bundle: MuseConfigBundle): Set<String> {
                val before = db.assistantDao().getAll().map { it.id }.toSet()
                assertTrue(ConfigBundleImporter.importCopy(db, bundle, emptyList()))
                val copy = db.assistantDao().getAll().single { it.id !in before }
                return ToolSchemaRules.selectSkills(db.skillDao().listEnabled(), emptySet(), ToolSchemaRules.criteriaFor(copy))
                    .map { it.id }.toSet()
            }
            val missing = BundleSkillRef("absent", "missing")
            val paused = BundleSkillRef("paused", "paused")
            val active = BundleSkillRef("available", "active")
            assertEquals(setOf("available", "other"), candidates(ConfigBundleTestData.bundle(skillRefs = emptyList())))
            assertEquals(setOf("available"), candidates(ConfigBundleTestData.bundle(skillRefs = listOf(missing, active))))
            assertTrue(candidates(ConfigBundleTestData.bundle(skillRefs = listOf(missing, paused))).isEmpty())
            db.skillDao().upsert(ConfigBundleTestData.skill(id = ToolSchemaRules.UNRESOLVED_SKILL_PREFIX + "available"))
            val blocked = active.copy(source = BundleSkillSource.PLUGIN, pluginId = "plugin")
            assertTrue(
                candidates(
                    ConfigBundleTestData.bundle(
                        skillRefs = listOf(blocked),
                        pluginRequirements = listOf(BundlePluginRequirement("plugin", "1.0.0")),
                    ),
                ).isEmpty(),
            )
        } finally {
            db.close()
        }
    }
}
