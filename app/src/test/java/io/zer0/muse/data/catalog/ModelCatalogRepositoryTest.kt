package io.zer0.muse.data.catalog

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelCatalog
import io.zer0.ai.core.ModelEditField
import io.zer0.ai.registry.ModelRegistry
import io.zer0.muse.data.preset.ModelCatalogStore
import io.zer0.common.AppJson
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ModelCatalogRepositoryTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @After
    fun clearRegistry() = ModelRegistry.installCatalog(ModelCatalog())

    @Test
    fun freshInstallOfflineUsesBuiltInCatalog() {
        val repo = ModelCatalogRepository(context) { null }
        assertFalse(repo.refresh().ok)
        assertFalse(repo.status().fromCache)
        assertNotNull(repo.current().entryOf("deepseek", "deepseek-v4-flash"))
    }

    @Test
    fun invalidFutureSchemaAndOfflineRestartKeepLastValidCache() {
        var response = document("2027-01-03", 128000)
        val repo = ModelCatalogRepository(context) { response }
        assertTrue(repo.refresh().updated)
        assertTrue(repo.status().fromCache)
        response = document("2027-01-04", 32000, schema = 2)
        assertFalse(repo.refresh().ok)
        response = document("2027-01-02", 32000)
        assertFalse(repo.refresh().updated)
        val restarted = ModelCatalogRepository(context) { null }
        assertFalse(restarted.refresh().ok)
        assertTrue(restarted.status().fromCache)
        assertEquals(128000L, restarted.current().entryOf("openai", "gpt-4o")?.context)
    }

    @Test
    fun oldAutoFilledModelsUpgradeAndSparseManualValuesSurviveNextRefresh() {
        var response = document("2027-01-03", 128000)
        val repo = ModelCatalogRepository(context) { response }
        val store = ModelCatalogStore(context, cloudCatalog = repo::current, catalogChanges = repo.changes)
        val old = AppJson.decodeFromString<Model>(
            """{"id":"gpt-4o","providerId":"preset_openai","contextWindow":32000,"maxOutputTokens":4096,"supportsVision":true,"abilities":["REASONING","TOOL"]}""",
        )
        assertTrue(repo.refresh().updated)
        val first = store.mergeIntoModels("openai", listOf(old), "preset_openai").single()
        assertEquals(128000, first.contextWindow)
        assertEquals(null, first.maxOutputTokens)
        assertFalse(first.supportsVisionInput())
        assertFalse(first.supportsToolCalling())
        val manual = first.copy(maxOutputTokens = 2048, userEdited = true, editedFields = setOf(ModelEditField.MAX_OUTPUT))
            .forPersistence()
        assertEquals(old.contextWindow, manual.contextWindow)
        response = document("2027-01-04", 256000)
        val refreshed = repo.refresh()
        assertTrue(refreshed.message, refreshed.updated)
        val updated = store.mergeIntoModels("openai", listOf(manual), "preset_openai").single()
        assertEquals(256000, updated.contextWindow)
        assertEquals(2048, updated.maxOutputTokens)
        assertFalse(updated.supportsToolCalling())
    }

    @Test
    fun correctedBodyWithSamePublicationTimeInvalidatesTheLiveProjection() {
        var response = document("2027-01-03", 128000)
        val repo = ModelCatalogRepository(context) { response }
        val store = ModelCatalogStore(context, cloudCatalog = repo::current, catalogChanges = repo.changes)
        val model = Model(id = "gpt-4o", providerId = "preset_openai")
        assertTrue(repo.refresh().updated)
        assertEquals(128000, store.mergeIntoModels("openai", listOf(model), "preset_openai").single().contextWindow)
        response = document("2027-01-03", 256000)
        val refreshed = repo.refresh()
        assertTrue(refreshed.message, refreshed.updated)
        assertEquals(2L, repo.changes.value)
        assertEquals(256000, store.mergeIntoModels("openai", listOf(model), "preset_openai").single().contextWindow)
        assertEquals(256000L, repo.cached()?.entryOf("openai", "gpt-4o")?.context)
    }

    private fun document(date: String, limit: Int, schema: Int = 1) =
        """{"schemaVersion":$schema,"publishedAt":"${date}T00:00:00Z","providers":{"openai":{"gpt-4o":{"context":$limit,"image":false}}}}"""
}
