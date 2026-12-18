package io.zer0.muse.ui.settings

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.ui.navigation.SettingsAgentRoute
import io.zer0.muse.ui.navigation.SettingsChatRoute
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w320dp-h680dp-xhdpi")
class Ux89ModelNamePreviewTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun eachPreviewUsesOnlyItsOwnModelPreference() {
        val prefs = mutableStateOf(ChatPreferences(showModelName = false, agentShowModelName = false, showTimestamp = false))
        compose.setContent {
            MuseTheme(darkTheme = true, fontSizeScale = "1.6") {
                Column {
                    SettingsModelNamePreview(prefs.value, assistantChat = false)
                    SettingsModelNamePreview(prefs.value, assistantChat = true)
                }
            }
        }
        compose.onAllNodesWithText("Qwen3-8B", substring = true).assertCountEquals(0)
        compose.runOnIdle { prefs.value = prefs.value.copy(showModelName = true, showTimestamp = true, use24Hour = true) }
        compose.onNodeWithText("Qwen3-8B").assertIsDisplayed()
        compose.onAllNodesWithText("14:30").assertCountEquals(2)
        compose.runOnIdle { prefs.value = prefs.value.copy(showModelName = false, agentShowModelName = true) }
        compose.onNodeWithText("Qwen3-8B · 14:30").assertIsDisplayed()
        compose.onAllNodesWithText("Qwen3-8B").assertCountEquals(0)
    }

    @Test
    fun searchDistinguishesBothScopesAndPreservesAssistantAliases() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val records = SettingsSearchCatalog.records
        val directory = SettingsDirectory.title(SettingsGroupKind.ASSISTANTS)
        val page = SettingsDirectory.title(SettingsEntryId.AGENT)
        assertFalse(directory == page)

        fun search(query: String) = filterSettingsSearch(records, query, context::getString) {
            context.getString(SettingsDirectory.title(it))
        }

        val models = search("model name").filter {
            it.titleRes in setOf(R.string.settings_chat_show_model, R.string.agent_show_model_name)
        }
        assertEquals(2, models.size)
        val ordinary = models.single { it.titleRes == R.string.settings_chat_show_model }
        val assistant = models.single { it.titleRes == R.string.agent_show_model_name }
        assertEquals(SettingsEntryAction.Navigate(SettingsChatRoute), ordinary.action)
        assertEquals(SettingsEntryAction.Navigate(SettingsAgentRoute), assistant.action)
        assertEquals(R.string.settings_paper_chat, ordinary.breadcrumbRes)
        assertEquals(page, assistant.breadcrumbRes)
        for (alias in listOf("Agent", "BOT")) {
            assertEquals(page, search(alias).single { it.entryId == SettingsEntryId.AGENT }.displayTitleRes)
        }
        assertFalse(search("show model name").any { it.entryId == SettingsEntryId.PII_GUARD })
    }
}
