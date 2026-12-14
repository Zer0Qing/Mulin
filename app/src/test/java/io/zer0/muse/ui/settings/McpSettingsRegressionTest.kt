package io.zer0.muse.ui.settings

import android.app.Application
import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.mcp.McpFeishuAuthConfig
import io.zer0.muse.mcp.McpOAuthConfig
import io.zer0.muse.mcp.McpServerConfig
import io.zer0.muse.mcp.McpServerTemplates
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
@Config(sdk = [33], qualifiers = "en", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class McpSettingsRegressionTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun editingAddressDropsHiddenHeadersTokenAndOAuth() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val server = McpServerConfig(
            "fixture",
            "Fixture",
            url = "https://old.example.test/mcp",
            enabled = false,
            headers = mapOf("X-Private" to "private"),
            authToken = "legacy",
            oauthConfig = McpOAuthConfig(enabled = true),
            lastConnectedAt = 42,
        )
        var saved: McpServerConfig? = null
        compose.setContent {
            MaterialTheme {
                McpServerAddDialog(server, onOpenRuntime = {}, onDismiss = {}) {
                    saved = it
                    true
                }
            }
        }
        val url = "https://new.example.test/mcp"
        compose.onNodeWithText(server.url).performScrollTo().performTextReplacement(url)
        compose.onNodeWithText(context.getString(R.string.common_save)).performClick()
        compose.runOnIdle {
            val updated = checkNotNull(saved)
            assertEquals(url, updated.url)
            assertTrue(updated.authToken.isEmpty())
            assertTrue(updated.headers.isEmpty())
            assertFalse(updated.oauthConfig.enabled)
            assertFalse(updated.enabled)
            assertEquals(0L, updated.lastConnectedAt)
        }
    }

    @Test
    fun newServerOpensAtTheFormAndRetainsTheAddressAfterSaveFailure() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val address = "https://fixture.example.test/mcp"
        val saveAttempts = mutableListOf<McpServerConfig>()
        compose.setContent {
            MaterialTheme {
                McpServerAddDialog(existing = null, onOpenRuntime = {}, onDismiss = {}) {
                    saveAttempts += it
                    saveAttempts.size == 2
                }
            }
        }
        val addressField = compose.onNode(hasSetTextAction() and hasText(McpServerTemplates.custom.urlPlaceholder))
        val save = compose.onNodeWithText(context.getString(R.string.mcp_save_connect))
        compose.onNodeWithText(context.getString(R.string.mcp_address)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.mcp_add_lede)).assertDoesNotExist()
        addressField.performScrollTo().performTextReplacement(address)
        save.performClick()
        compose.onNodeWithText(context.getString(R.string.mcp_save_failed)).assertIsDisplayed()
        compose.onNode(hasSetTextAction() and hasText(address)).assertIsDisplayed()
        save.performClick()

        compose.runOnIdle {
            assertEquals(listOf(address, address), saveAttempts.map { it.url })
            assertTrue(saveAttempts.all { it.enabled })
        }
    }

    @Test
    fun changingTemplatesResetsLocalEnvironmentAndRetainsOnlyTemplateDefaults() {
        val before = McpDraftCredentials.from(
            McpServerConfig(
                "fixture",
                "Fixture",
                environment = mapOf("PRIVATE" to "old"),
                feishuAuth = McpFeishuAuthConfig(true, "app", "secret"),
            ),
        )
        assertTrue(before.environmentText.isNotBlank())
        val local = McpDraftCredentials.reset(McpServerTemplates.find("local_memory"))
        assertEquals(McpDraftCredentials(targetChanged = true), local)
        val remote = McpDraftCredentials.reset(McpServerTemplates.find("feishu_remote"))
        assertTrue(remote.feishuAppSecret.isBlank() && remote.environmentText.isBlank())
        assertTrue(remote.headersText.contains("X-Lark-MCP-Allowed-Tools"))
    }

    @Test
    fun dismissedFilterDraftDoesNotReturnWhenSheetReopens() {
        val applied = listOf("", "", "ready", "")
        var visible by mutableStateOf(true)
        lateinit var draft: MutableState<ArrayList<String>>
        compose.setContent {
            if (visible) draft = rememberMarketFilterDraft(applied)
        }
        compose.runOnIdle {
            draft.value = arrayListOf("TOKEN", "", "ready", "")
            visible = false
        }
        compose.runOnIdle { visible = true }
        compose.runOnIdle { assertEquals(applied, draft.value) }
    }

    @Test
    fun submittingBindingsDisablesFurtherSelection() {
        val assistant = AssistantEntity(id = "a", name = "Fixture")
        var saving by mutableStateOf(false)
        var toggles = 0
        compose.setContent {
            MaterialTheme {
                McpAssistantBindingList(listOf(assistant), emptySet(), enabled = !saving) { toggles++ }
            }
        }
        val row = compose.onNodeWithText(assistant.name)
        row.assertHasClickAction().performClick()
        compose.runOnIdle { saving = true }
        row.assertHasNoClickAction()
        compose.runOnIdle { assertEquals(1, toggles) }
    }
}
