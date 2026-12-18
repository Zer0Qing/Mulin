package io.zer0.muse.ui.screen

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.mcp.McpRegistry
import io.zer0.muse.mcp.McpServerConfig
import io.zer0.muse.tools.CodeExecutionTool
import io.zer0.muse.tools.ToolApprovalPolicy
import io.zer0.muse.tools.ToolConfigStore
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.tools.ToolRiskLevel
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.settings.SETTINGS_SCROLL_CONTAINER_TAG
import io.zer0.muse.ui.settings.ToolsSettingsPage
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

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
        val eastServerId = "east_$serverId"
        val eastServerName = "East Catalog"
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
        assertTrue(
            runBlocking { mcp.addServer(McpServerConfig(serverId, serverName, url = "https://example.invalid/mcp", enabled = false)) },
        )
        try {
            assertTrue(
                runBlocking {
                    mcp.addServer(McpServerConfig(eastServerId, eastServerName, url = "https://example.invalid/mcp", enabled = false))
                },
            )
            registry.register(definition) { "fixture" }
            registry.register(
                definition.copy(
                    name = "mcp_${eastServerId}__invoice_lookup",
                    mcpOrigin = ToolRegistry.McpToolOrigin(eastServerId, "Invoice lookup", "Find a ledger entry"),
                ),
            ) { "fixture" }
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
            search.performTextReplacement("East ledger")
            compose.onNode(hasText("Invoice lookup") and hasText(eastServerName)).performClick()
            dialogText(eastServerName).assertIsDisplayed()
            dialogText(serverName).assertDoesNotExist()
            dialogText(label(R.string.common_close)).performClick()

            search.performTextReplacement("West ledger")
            val tool = compose.onNode(hasText("Invoice lookup") and hasText(serverName))
            awaitText("Invoice lookup")
            compose.onNodeWithText("Hidden invoice alias").assertDoesNotExist()
            tool.performClick()
            dialogText("Find a ledger entry").assertIsDisplayed()
            dialogText(serverName).assertIsDisplayed()
            dialogText(name).assertDoesNotExist()
            compose.onNode(dialogCopyId()).assertDoesNotExist()
            dialogText(label(R.string.tools_detail_technical_details)).performClick()
            dialogText(name).performScrollTo().assertIsDisplayed()
            compose.onNode(dialogCopyId()).assertIsDisplayed()
            dialogText(label(R.string.mcp_settings_action)).performScrollTo().performClick()
            assertEquals(serverId, openedServer.get())

            tool.performClick()
            registry.register(
                definition.copy(
                    mcpOrigin = definition.mcpOrigin?.copy(description = "Updated ledger entry"),
                    parameters = mapOf("year" to "Fiscal year"),
                ),
            ) { "fixture" }
            awaitText("Updated ledger entry", dialog = true)
            dialogText("Fiscal year").assertDoesNotExist()
            dialogText(label(R.string.tools_detail_technical_details))
                .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Expand))
                .performClick()
                .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Collapse))
            dialogText(label(R.string.tools_detail_params)).performScrollTo().assertIsDisplayed()
            dialogText("Fiscal year").performScrollTo().assertIsDisplayed()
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
            runBlocking {
                mcp.removeServer(eastServerId)
                mcp.removeServer(serverId)
            }
        }
    }

    @Test
    fun builtinJavaScriptShowsItsEffectBeforeImplementationAndRetainsClose() {
        val tool = CodeExecutionTool.toolDef()
        val timeoutDescription = tool.parameters.getValue("timeout_ms")
        val summary = label(R.string.tools_detail_javascript_summary)
        val implementation = label(R.string.tools_detail_javascript_implementation)
        compose.setContent { MuseTheme { ToolsScreen(onBack = {}, toolRegistry = registry) } }

        compose.onNode(hasSetTextAction()).performTextReplacement(tool.name)
        compose.onNode(hasText(label(R.string.tool_label_execute_javascript)) and hasClickAction()).performClick()
        dialogText(summary).assertIsDisplayed()
        dialogText(label(R.string.tools_risk_high)).assertIsDisplayed()
        dialogText(tool.name).assertDoesNotExist()
        dialogText(implementation).assertDoesNotExist()
        dialogText(label(R.string.tools_detail_sandbox_content)).assertDoesNotExist()
        compose.onNode(dialogCopyId()).assertDoesNotExist()

        val details = dialogText(label(R.string.tools_detail_technical_details))
        details.performScrollTo().performClick()
        dialogText(implementation).performScrollTo().assertIsDisplayed()
        dialogText(timeoutDescription).performScrollTo().assertIsDisplayed()
        dialogText(tool.name).performScrollTo().assertIsDisplayed()
        compose.onNode(dialogCopyId()).assertIsDisplayed()
        details.performScrollTo().performClick()
        dialogText(implementation).assertDoesNotExist()
        compose.onNode(dialogCopyId()).assertDoesNotExist()
        dialogText(label(R.string.common_close)).performClick()
        dialogText(summary).assertDoesNotExist()
    }

    @Test
    fun collapsedCatalogCanBeBrowsedAndSearched() {
        val name = "find_reading_list_fixture"
        val title = "Reading list fixture"
        registry.register(
            ToolRegistry.ToolDef(
                name = name,
                description = "Catalog fixture",
                parameters = emptyMap(),
                category = "mcp",
                riskLevel = ToolRiskLevel.SAFE,
                mcpOrigin = ToolRegistry.McpToolOrigin("catalog_test", title, "Notebook citations"),
            ),
        ) { "fixture" }
        try {
            compose.setContent {
                MuseTheme { ToolsScreen(onBack = {}, toolRegistry = registry) }
            }
            compose.onNodeWithText(title).assertDoesNotExist()
            val browse = label(R.string.tools_screen_title)
            val list = compose.onNode(hasTestTag(SETTINGS_SCROLL_CONTAINER_TAG))
            list.performScrollToNode(hasText(browse))
            compose.onNodeWithText(browse).performClick()
            list.performScrollToNode(hasText(title))
            compose.onNodeWithText(title).assertIsDisplayed()
            list.performScrollToNode(hasText(browse))
            compose.onNodeWithText(browse).performClick()
            compose.onNodeWithText(title).assertDoesNotExist()

            list.performScrollToNode(hasSetTextAction())
            compose.onNode(hasSetTextAction()).performTextReplacement("Notebook citations")
            compose.onNodeWithText(title).assertIsDisplayed()
            compose.onNodeWithText(browse).assertDoesNotExist()
        } finally {
            registry.unregister(name)
        }
    }

    @Test
    fun homeResourcesSearchKeepsDirectNavigation() {
        val opened = AtomicReference<String>()
        val knowledge = label(R.string.knowledge_title)
        val translation = label(R.string.common_translate)
        compose.setContent {
            MuseTheme {
                PaperHomeResources(
                    tools = listOf(
                        DrawerTool(
                            group = R.string.paper_home_tools_work,
                            title = R.string.knowledge_title,
                            icon = MuseIcons.book,
                            onClick = { opened.set("knowledge") },
                        ),
                        DrawerTool(
                            group = R.string.paper_home_tools_create,
                            title = R.string.common_translate,
                            icon = MuseIcons.languages,
                            onClick = { opened.set("translation") },
                        ),
                    ),
                    onBack = {},
                )
            }
        }
        compose.onNode(hasSetTextAction()).performTextReplacement(translation)
        compose.onNodeWithText(knowledge).assertDoesNotExist()
        compose.onNode(hasText(translation) and hasClickAction()).performClick()
        assertEquals("translation", opened.get())
    }

    @Test
    fun toolApprovalCanRestoreInheritedPolicyAfterAnExplicitChoice() {
        val name = "catalog_policy_${UUID.randomUUID().toString().take(8)}"
        val store = GlobalContext.get().get<ToolConfigStore>()
        val source = "policy_fixture_server"
        registry.register(
            ToolRegistry.ToolDef(
                name = name,
                description = "Policy fixture",
                parameters = emptyMap(),
                category = "mcp",
                riskLevel = ToolRiskLevel.HIGH,
                mcpOrigin = ToolRegistry.McpToolOrigin(source, "Policy fixture", "Policy fixture description"),
            ),
        ) { "fixture" }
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
            val approvalTitle = label(R.string.tools_settings_title)
            compose.onNode(hasTestTag(SETTINGS_SCROLL_CONTAINER_TAG)).performScrollToNode(hasText(approvalTitle))
            compose.onNodeWithText(approvalTitle).performClick()
            compose.onNode(hasSetTextAction()).performTextReplacement(name)
            val useDefault = label(R.string.tools_policy_inherit)
            val allow = label(R.string.tools_settings_policy_always_allow)
            awaitText(useDefault)
            compose.onNode(hasText(source) and hasText(useDefault) and hasClickAction()).assertIsDisplayed()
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

    private fun dialogCopyId() = hasContentDescription(label(R.string.tools_detail_copy_id)) and hasAnyAncestor(isDialog())

    private fun dialogText(text: String) = compose.onNode(dialogMatcher(text))

    private fun dialogMatcher(text: String): SemanticsMatcher = hasText(text) and hasAnyAncestor(isDialog())

    private fun label(id: Int): String = context.getString(id)
}
