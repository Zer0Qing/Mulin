package io.zer0.muse.ui.settings

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import io.mockk.mockk
import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelAbility
import io.zer0.ai.core.ModelCapabilityOverride
import io.zer0.ai.core.ModelCatalog
import io.zer0.ai.core.ModelCatalogEntry
import io.zer0.ai.core.ModelEditField
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ToolUseSpec
import io.zer0.ai.registry.CapabilitySupport
import io.zer0.ai.registry.ModelRegistry
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.SecureKeyCipher
import io.zer0.muse.data.SecureKeyStore
import io.zer0.muse.data.catalog.ModelCatalogRepository
import io.zer0.muse.data.preset.ModelCatalogStore
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-w390dp-h840dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProviderModelCapabilityRoundTripTest {

    @get:Rule
    val compose = createComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @After
    fun clearCatalog() = ModelRegistry.installCatalog(ModelCatalog())

    @Test
    fun settingsRepositoryRoundTripPreservesManualOverridesAcrossReloadAndCloudRefresh() = runBlocking {
        var catalogJson = """
            {"schemaVersion":1,"publishedAt":"2027-02-01T00:00:00Z","providers":{"openai":{"gpt-4o":{"name":"GPT-4o","context":128000,"reasoning":false,"toolUse":{"supportsTools":true}}}}}
        """.trimIndent()
        val catalogRepo = ModelCatalogRepository(context) { catalogJson }
        assertTrue(catalogRepo.refresh().updated)
        val catalogStore = ModelCatalogStore(context, cloudCatalog = catalogRepo::current, catalogChanges = catalogRepo.changes)
        val previousCipher = SecureKeyStore.delegate
        SecureKeyStore.delegate = object : SecureKeyCipher {
            override suspend fun encrypt(plain: String): String = plain
            override suspend fun decrypt(stored: String): String = stored
            override suspend fun decryptOrNull(stored: String): String = stored
        }
        val settings = SettingsRepository(context, mockk(relaxed = true), modelCatalogStore = catalogStore)
        try {
            val provider = ProviderConfig(
                id = "preset_openai",
                displayName = "OpenAI",
                specId = "openai",
                baseUrl = "https://api.openai.com/v1",
                apiKey = "test-key",
                models = listOf(Model(id = "gpt-4o", providerId = "preset_openai")),
            )
            settings.saveProviderAndDefault(provider, modelId = null)
            val loaded = settings.providersFlow.first().single { it.id == "preset_openai" }
            val loadedModel = loaded.models.single { it.id == "gpt-4o" }
            assertEquals(CapabilitySupport.SUPPORTED, loadedModel.effectiveCapability(ModelEditField.TOOLS))
            assertEquals(CapabilitySupport.UNSUPPORTED, loadedModel.effectiveCapability(ModelEditField.REASONING))

            val editedModel = loadedModel.withCapabilityEdits(
                tools = ModelCapabilityOverride.DISABLED,
                reasoning = ModelCapabilityOverride.ENABLED,
            )
            settings.saveProviderAndDefault(loaded.copy(models = listOf(editedModel)), modelId = null, expected = loaded)

            // Re-read via a fresh SettingsRepository instance to simulate page re-entry / restart.
            val reloadedRepo = SettingsRepository(context, mockk(relaxed = true), modelCatalogStore = catalogStore)
            try {
                val afterReload = reloadedRepo.providersFlow.first().single { it.id == "preset_openai" }
                val afterReloadModel = afterReload.models.single { it.id == "gpt-4o" }
                assertEquals(CapabilitySupport.UNSUPPORTED, afterReloadModel.effectiveCapability(ModelEditField.TOOLS))
                assertEquals(CapabilitySupport.SUPPORTED, afterReloadModel.effectiveCapability(ModelEditField.REASONING))
                assertFalse(afterReloadModel.allowsToolCalling(protocolDefault = true))
                assertTrue(afterReloadModel.allowsReasoning())

                // Cloud refresh changes catalog values, but user overrides must win.
                catalogJson = """
                    {"schemaVersion":1,"publishedAt":"2027-02-02T00:00:00Z","providers":{"openai":{"gpt-4o":{"name":"GPT-4o","context":256000,"reasoning":false,"toolUse":{"supportsTools":true}}}}}
                """.trimIndent()
                assertTrue(catalogRepo.refresh().updated)
                val afterCloudRefresh = reloadedRepo.providersFlow.first().single { it.id == "preset_openai" }
                val refreshedModel = afterCloudRefresh.models.single { it.id == "gpt-4o" }
                assertEquals(256_000, refreshedModel.contextWindow)
                assertEquals(CapabilitySupport.UNSUPPORTED, refreshedModel.effectiveCapability(ModelEditField.TOOLS))
                assertEquals(CapabilitySupport.SUPPORTED, refreshedModel.effectiveCapability(ModelEditField.REASONING))

                // Clear overrides -> cloud catalog values take effect.
                val resetModel = refreshedModel.withCapabilityEdits(
                    tools = ModelCapabilityOverride.FOLLOW_CATALOG,
                    reasoning = ModelCapabilityOverride.FOLLOW_CATALOG,
                )
                reloadedRepo.saveProviderAndDefault(
                    afterCloudRefresh.copy(models = listOf(resetModel)),
                    modelId = null,
                    expected = afterCloudRefresh,
                )
                val afterReset = reloadedRepo.providersFlow.first().single { it.id == "preset_openai" }
                val resetLoaded = afterReset.models.single { it.id == "gpt-4o" }
                assertEquals(CapabilitySupport.SUPPORTED, resetLoaded.effectiveCapability(ModelEditField.TOOLS))
                assertEquals(CapabilitySupport.UNSUPPORTED, resetLoaded.effectiveCapability(ModelEditField.REASONING))
            } finally {
                reloadedRepo.shutdown()
            }
        } finally {
            settings.shutdown()
            SecureKeyStore.delegate = previousCipher
        }
    }

    @Test
    fun editorDialogIsolatesDraftStateWhenSwitchingModelsAndSupportsTriStateSave() {
        val modelA = Model(
            id = "model-a",
            providerId = "p1",
            abilities = setOf(ModelAbility.TOOL),
            userEdited = true,
            editedFields = setOf(ModelEditField.TOOLS),
            catalogEntry = ModelCatalogEntry(reasoning = false, toolUse = ToolUseSpec(supportsTools = false)),
        )
        val modelB = Model(
            id = "model-b",
            providerId = "p1",
            abilities = emptySet(),
            userEdited = false,
            editedFields = emptySet(),
            catalogEntry = ModelCatalogEntry(reasoning = null, toolUse = null),
        )
        var activeModel by mutableStateOf(modelA)
        var saved: Model? = null

        compose.setContent {
            MuseTheme {
                ModelAbilityEditorDialog(
                    model = activeModel,
                    onDismiss = {},
                    onSave = { saved = it },
                    onDelete = {},
                )
            }
        }

        val onLabel = context.getString(R.string.settings_provider_ability_override_on)
        val offLabel = context.getString(R.string.settings_provider_ability_override_off)
        val followLabel = context.getString(R.string.settings_provider_ability_follow_catalog)
        val saveLabel = context.getString(R.string.common_save)

        // Model A starts with Tools = On selected.
        compose.onAllNodesWithText(onLabel)[0].assertIsSelected()

        // Switch to Model B -> Tools must reset to Follow Catalog, not inherit Model A's On state.
        compose.runOnIdle { activeModel = modelB }
        compose.waitForIdle()
        compose.onAllNodesWithText(followLabel)[0].assertIsSelected()

        // Toggle Tools -> Off (index 0) and Reasoning -> On (index 1), then save.
        compose.onAllNodesWithText(offLabel)[0].performScrollTo().performClick()
        compose.onAllNodesWithText(onLabel)[1].performScrollTo().performClick()
        compose.onNodeWithText(saveLabel).performClick()

        compose.runOnIdle {
            val result = requireNotNull(saved)
            assertEquals("model-b", result.id)
            assertEquals(setOf(ModelEditField.TOOLS, ModelEditField.REASONING), result.editedFields)
            assertEquals(CapabilitySupport.UNSUPPORTED, result.effectiveCapability(ModelEditField.TOOLS))
            assertEquals(CapabilitySupport.SUPPORTED, result.effectiveCapability(ModelEditField.REASONING))
        }
    }
}
