package io.zer0.muse.ui.screen

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.mcp.McpRegistry
import io.zer0.muse.mcp.McpServerConfig
import io.zer0.muse.tools.ToolApprovalPolicy
import io.zer0.muse.tools.ToolConfigStore
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.tools.ToolRiskLevel
import io.zer0.muse.ui.settings.ToolsSettingsPage
import io.zer0.muse.ui.theme.MuseTheme
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class ToolCatalogDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val registry by lazy { ToolRegistry(context) }

    @Before
    fun setInsets() {
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
    }

    @Test
    fun catalogSearchDistinguishesMcpSourceAndOpenDetailsFollowRegistration() {
        val serverId = "catalog__${UUID.randomUUID().toString().take(8)}"
        val serverName = "West Catalog"
        val mcp = GlobalContext.get().get<McpRegistry>()
        val openedServer = AtomicReference<String>()
        val name = "mcp_${serverId}__invoice_lookup"
        val definition = ToolRegistry.ToolDef(
            name = name,
            description = "Protocol prompt",
            parameters = emptyMap(),
            category = "mcp",
            riskLevel = ToolRiskLevel.NORMAL,
            mcpOrigin = ToolRegistry.McpToolOrigin(serverId, "Invoice lookup", "Find a ledger entry"),
        )
        assertTrue(runBlocking { mcp.addServer(McpServerConfig(serverId, serverName, url = "https://example.invalid/mcp", enabled = false)) })
        try {
            registry.register(definition) { "fixture" }
            registry.register(
                definition.copy(
                    name = "old_invoice_alias",
                    hiddenFromSchema = true,
                    mcpOrigin = definition.mcpOrigin?.copy(toolName = "Hidden invoice alias"),
                ),
            ) { "fixture" }
            compose.setContent {
                MuseTheme {
                    ToolsScreen(onBack = {}, onOpenMcp = openedServer::set, toolRegistry = registry)
                }
            }
            val search = compose.onNode(hasSetTextAction())
            search.performTextReplacement("West ledger")
            val tool = compose.onNodeWithText("Invoice lookup")
            awaitText("Invoice lookup")
            compose.onNodeWithText("Hidden invoice alias").assertDoesNotExist()
            tool.performClick()
            dialogText("Find a ledger entry").assertIsDisplayed()
            dialogText(serverName).assertIsDisplayed()
            dialogText(name).assertIsDisplayed()
            dialogText(label(R.string.mcp_settings_action)).performClick()
            assertEquals(serverId, openedServer.get())

            tool.performClick()
            registry.register(
                definition.copy(
                    mcpOrigin = definition.mcpOrigin?.copy(description = "Updated ledger entry"),
                    parameters = mapOf("year" to "Fiscal year"),
                ),
            ) { "fixture" }
            awaitText("Updated ledger entry", dialog = true)
            dialogText("Fiscal year").assertIsDisplayed()
            dialogText("Find a ledger entry").assertDoesNotExist()

            registry.unregister(name)
            awaitText(label(R.string.tools_catalog_unavailable), dialog = true)
            dialogText("Updated ledger entry").assertDoesNotExist()
            dialogText(label(R.string.mcp_settings_action)).assertDoesNotExist()
            dialogText(label(R.string.common_close)).performClick()
            awaitText(label(R.string.tools_settings_empty))
            registry.register(definition) { "fixture" }
            awaitText("Invoice lookup")
            dialogText("Invoice lookup").assertDoesNotExist()
        } finally {
            runBlocking { mcp.removeServer(serverId) }
        }
    }

    @Test
    fun toolApprovalCanRestoreInheritedPolicyAfterAnExplicitChoice() {
        val name = "catalog_policy_${UUID.randomUUID().toString().take(8)}"
        val store = GlobalContext.get().get<ToolConfigStore>()
        registry.register(ToolRegistry.ToolDef(name, "Policy fixture", emptyMap(), riskLevel = ToolRiskLevel.HIGH)) { "fixture" }
        try {
            compose.setContent {
                MuseTheme {
                    var approvals by remember { mutableStateOf(false) }
                    if (approvals) {
                        ToolsSettingsPage(onBack = { approvals = false }, toolRegistry = registry)
                    } else {
                        ToolsScreen(onBack = {}, onOpenApprovals = { approvals = true }, toolRegistry = registry)
                    }
                }
            }
            compose.onNodeWithText(label(R.string.tools_settings_title)).performClick()
            compose.onNode(hasSetTextAction()).performTextReplacement(name)
            val useDefault = label(R.string.tools_policy_inherit)
            val allow = label(R.string.tools_settings_policy_always_allow)
            awaitText(useDefault)
            assertNull(runBlocking { store.getConfiguredPolicy(name) })
            compose.onNodeWithText(useDefault).performClick()
            compose.onNode(hasText(allow) and hasClickAction()).performClick()
            compose.waitUntil(10_000) { runBlocking { store.getConfiguredPolicy(name) } == ToolApprovalPolicy.ALWAYS_ALLOW }
            compose.onNodeWithText(allow).assertIsDisplayed()
            assertEquals(ToolApprovalPolicy.ALWAYS_ALLOW, runBlocking { store.getConfiguredPolicy(name) })

            compose.onNodeWithText(allow).performClick()
            compose.onNode(hasText(useDefault) and hasClickAction()).performClick()
            compose.waitUntil(10_000) { runBlocking { store.getConfiguredPolicy(name) } == null }
            awaitText(useDefault)
            assertNull(runBlocking { store.getConfiguredPolicy(name) })
        } finally {
            runBlocking { store.setPolicy(name, null) }
        }
    }

    private fun awaitText(text: String, dialog: Boolean = false) {
        val matcher = if (dialog) dialogMatcher(text) else hasText(text)
        compose.waitUntil(10_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun dialogText(text: String) = compose.onNode(dialogMatcher(text))

    private fun dialogMatcher(text: String): SemanticsMatcher = hasText(text) and hasAnyAncestor(isDialog())

    private fun label(id: Int): String = context.getString(id)
}
