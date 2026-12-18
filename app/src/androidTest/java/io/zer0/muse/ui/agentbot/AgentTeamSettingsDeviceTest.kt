package io.zer0.muse.ui.agentbot

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelReference
import io.zer0.ai.core.ProviderConfig
import io.zer0.muse.R
import io.zer0.muse.data.AgentTeam
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.museSettingsDataStore
import io.zer0.muse.ui.settings.MultiAgentSettingsPage
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class AgentTeamSettingsDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun aDirectTeamEntryOpensTheSelectedEditorEvenWhenNamesMatch() {
        val settings = GlobalContext.get().get<SettingsRepository>()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val first = AgentTeam(id = UUID.randomUUID().toString(), name = "Test collaboration team", description = "First team notes")
        val second = first.copy(id = UUID.randomUUID().toString(), description = "Selected team notes")
        runBlocking { settings.updateMultiAgentConfig { it.copy(teams = it.teams + listOf(first, second)) } }
        try {
            compose.setContent { MuseTheme { MultiAgentSettingsPage(onBack = {}, initialTeamId = second.id) } }
            val title = context.getString(R.string.settings_multi_agent_edit_team)
            compose.waitUntil(5_000) { compose.onAllNodes(hasText(title)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(title).assertIsDisplayed()
            compose.onNode(hasText(second.description) and hasAnyAncestor(isDialog())).assertIsDisplayed()
            compose.onNode(hasText(first.description) and hasAnyAncestor(isDialog())).assertDoesNotExist()
        } finally {
            runBlocking {
                settings.updateMultiAgentConfig {
                    it.copy(
                        teams = it.teams.filterNot { team -> team.id == first.id || team.id == second.id },
                    )
                }
            }
        }
    }

    @Test
    fun choosesAnotherProvidersFirstModelThenReturnsToMain() {
        val settings = GlobalContext.get().get<SettingsRepository>()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = context.museSettingsDataStore
        val keys = listOf("active_provider_id", "selected_model_id", "multi_agent_review_provider", "multi_agent_review_model")
            .map(::stringPreferencesKey)
        val original = runBlocking { store.data.first() }
        val primary = provider("Primary review fixture", "Primary text model")
        val secondary = provider("Secondary review fixture", "Secondary text model")
        try {
            runBlocking {
                settings.addProvider(primary)
                settings.addProvider(secondary)
                settings.setActiveProvider(primary.id)
                settings.saveSelectedModel(primary.models.single().id)
                settings.saveTeamReviewModel(null)
            }
            compose.setContent { MuseTheme { MultiAgentSettingsPage(onBack = {}) } }
            val modelRow = context.getString(R.string.multi_agent_llm_review_model)
            val pickerTitle = context.getString(R.string.model_switch_title)
            val target = ModelReference(secondary.id, secondary.models.single().id)
            awaitText(modelRow)
            compose.onNodeWithText(modelRow).performClick()
            awaitText(pickerTitle)
            compose.onNodeWithText(secondary.displayName).performScrollTo().performClick()
            val modelName = secondary.models.single().name
            awaitText(modelName)
            compose.onNodeWithText(modelName).performScrollTo().performClick()
            compose.waitUntil(10_000) { runBlocking { settings.teamReviewSettingsFlow.first().target?.reference } == target }
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(pickerTitle)).fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithText(pickerTitle).assertDoesNotExist()
            assertEquals(primary.id, runBlocking { settings.activeProviderIdFlow.first() })

            compose.onNodeWithText(modelRow).performClick()
            val follow = context.getString(R.string.multi_agent_llm_review_follow_main)
            awaitText(follow)
            compose.onNodeWithText(follow).performScrollTo().performClick()
            compose.waitUntil(10_000) {
                runBlocking {
                    val review = settings.teamReviewSettingsFlow.first()
                    review.followsMainModel && review.target?.provider?.id == primary.id
                }
            }
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(pickerTitle)).fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithText(pickerTitle).assertDoesNotExist()
        } finally {
            runBlocking {
                settings.deleteProvider(secondary.id)
                settings.deleteProvider(primary.id)
                store.edit { prefs ->
                    keys.forEach { key ->
                        val previous = original[key]
                        if (previous == null) prefs.remove(key) else prefs[key] = previous
                    }
                }
            }
        }
    }

    private fun awaitText(text: String) = compose.waitUntil(10_000) {
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun provider(name: String, modelName: String): ProviderConfig {
        val id = UUID.randomUUID().toString()
        return ProviderConfig(id = id, displayName = name, models = listOf(Model(id = "shared-text", name = modelName, providerId = id)))
    }
}
