package io.zer0.muse.ui.assistant

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.tools.ToolRiskLevel
import io.zer0.muse.ui.theme.MuseTheme
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class AssistantToolsPageDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val repo get() = GlobalContext.get().get<AssistantRepository>()
    private val registry by lazy { ToolRegistry(context) }
    private val blue = "fixture_blue_marker"
    private val amber = "fixture_amber_marker"

    @Before
    fun setup() {
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
        for (name in listOf(blue, amber)) {
            registry.register(ToolRegistry.ToolDef(name, "Color sample", emptyMap(), riskLevel = ToolRiskLevel.SAFE)) { "fixture" }
        }
    }

    @Test
    fun onlySavesTheDraftOnConfirmationAndCanRestoreTheDefaultRange() = withAssistant(emptyList()) { assistant ->
        compose.setContent {
            MuseTheme {
                var editing by remember { mutableStateOf(false) }
                if (editing) {
                    AssistantToolsPage(assistant.id, onBack = { editing = false }, repo, registry)
                } else {
                    AssistantExtensionsPage(assistant.id, onBack = {}, onOpenTools = { editing = true })
                }
            }
        }
        val defaults = label(R.string.assistant_tool_defaults)
        val save = compose.onNodeWithText(label(R.string.common_save))
        awaitText(defaults)
        openTools()
        compose.onNodeWithText(defaults).assertIsSelected()
        compose.onNodeWithText(label(R.string.assistant_tool_custom)).performClick()
        compose.onNodeWithText(label(R.string.assistant_tool_choose)).assertIsDisplayed()
        save.assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performTextReplacement("Color sample")
        compose.onNodeWithText("Fixture Amber Marker").performClick()
        compose.onNodeWithText("Fixture Blue Marker").performClick()
        assertEquals(emptyList<String>(), toolIds(assistant.id))
        save.performClick()
        awaitText(context.getString(R.string.assistant_detail_selected_count, 2))
        assertEquals(setOf(amber, blue), toolIds(assistant.id).toSet())

        openTools()
        compose.onNodeWithText(defaults).performClick()
        compose.onNodeWithContentDescription(label(R.string.action_back)).performClick()
        assertEquals(setOf(amber, blue), toolIds(assistant.id).toSet())
        openTools()
        compose.onNodeWithText(defaults).performClick()
        save.performClick()
        awaitText(label(R.string.assistant_detail_extensions))
        awaitText(defaults)
        assertEquals(emptyList<String>(), toolIds(assistant.id))
    }

    @Test
    fun reloadsExternalChangesAndKeepsAnUnavailableSelectionUntilItIsRemoved() = withAssistant(listOf(amber)) { assistant ->
        compose.setContent { MuseTheme { AssistantToolsPage(assistant.id, onBack = {}, repo, registry) } }
        awaitText(label(R.string.common_save))
        compose.onNode(hasSetTextAction()).performTextReplacement("Color sample")
        compose.onNodeWithText("Fixture Blue Marker").performClick()

        runBlocking { repo.update(assistant.id) { it.copy(toolIdsJson = repo.serializeStringList(listOf(blue))) } }
        awaitText(label(R.string.assistant_tool_changed))
        val save = compose.onNodeWithText(label(R.string.common_save))
        save.assertIsNotEnabled()
        assertEquals(listOf(blue), toolIds(assistant.id))
        compose.onNodeWithText(label(R.string.assistant_tool_reload)).performClick()
        compose.onNodeWithText("Fixture Blue Marker").assertIsSelected()
        registry.unregister(blue)
        compose.onNodeWithContentDescription(label(R.string.audit_log_clear_search)).performClick()
        awaitText(label(R.string.tools_catalog_unavailable))
        compose.onNodeWithText(blue).assertIsSelected()
        compose.onNodeWithText(blue).performClick()
        save.assertIsNotEnabled()
        compose.onNodeWithText(label(R.string.assistant_tool_choose)).assertIsDisplayed()
        assertEquals(listOf(blue), toolIds(assistant.id))
    }

    private inline fun withAssistant(ids: List<String>, exercise: (AssistantEntity) -> Unit) {
        val assistant = AssistantEntity(
            id = UUID.randomUUID().toString(),
            name = "Tool selection fixture",
            toolIdsJson = repo.serializeStringList(ids),
        )
        runBlocking { repo.upsert(assistant) }
        try {
            exercise(assistant)
        } finally {
            runBlocking { repo.delete(assistant.id) }
        }
    }

    private fun toolIds(id: String) = runBlocking { repo.parseToolIds(requireNotNull(repo.getById(id))) }

    private fun openTools() {
        compose.onNodeWithText(label(R.string.assistant_detail_ext_tool)).performClick()
        awaitText(label(R.string.assistant_tool_custom))
    }

    private fun awaitText(text: String) =
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }

    private fun label(id: Int) = context.getString(id)
}
