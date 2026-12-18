package io.zer0.muse.ui.chat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.zer0.muse.R
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-w320dp-h640dp-mdpi")
class ChatFailureBannerComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun credentialsShowProviderSettingsAndRevealExactDiagnosticsOnlyOnRequest() {
        val diagnostics = "Provider rejected credentials\nRequest ID: fixture-001"
        var openedProvider = 0
        var copied: String? = null
        var visible by mutableStateOf(true)
        compose.setContent {
            MuseTheme {
                if (visible) {
                    ChatFailureBanner(
                        error = ChatError(id = "auth", type = ChatErrorType.API_KEY, message = diagnostics),
                        onRetry = null,
                        onOpenMcpSettings = { error("Unexpected MCP settings") },
                        onOpenProviderSettings = { openedProvider++ },
                        onCopyDiagnostics = { copied = it },
                        onClose = { visible = false },
                    )
                }
            }
        }

        val liveRegion = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        compose.onAllNodes(hasText(label(R.string.chat_failure_provider)) and liveRegion).assertCountEquals(1)
        node(R.string.common_retry).assertDoesNotExist()
        node(R.string.mcp_settings_action).assertDoesNotExist()
        compose.onNodeWithText(diagnostics).assertDoesNotExist()
        node(R.string.migration_copy_diagnostics).assertDoesNotExist()

        button(R.string.agent_screen_provider_settings).performClick()
        button(R.string.ux91_traceui_details).performClick()
        compose.onAllNodesWithText(diagnostics).assertCountEquals(1)
        button(R.string.migration_copy_diagnostics).performClick()
        compose.runOnIdle {
            assertEquals(1, openedProvider)
            assertEquals(diagnostics, copied)
        }
        button(R.string.chat_failure_hide_details).performClick()
        compose.onNodeWithText(diagnostics).assertDoesNotExist()
        button(R.string.common_close).performClick()
        node(R.string.chat_failure_provider).assertDoesNotExist()
    }

    @Test
    fun mcpOpensTheAffectedServerAndRetryOnlyAppearsWhenSupplied() {
        val unavailable = ChatError(type = ChatErrorType.MCP_UNAVAILABLE, message = "fixture", mcpServerId = "server-a")
        var failure by mutableStateOf(unavailable)
        var openedServer: String? = null
        var retries = 0
        val retry: () -> Unit = { retries++ }
        compose.setContent {
            MuseTheme {
                ChatFailureBanner(
                    error = failure,
                    onRetry = retry.takeIf { failure.type == ChatErrorType.NETWORK },
                    onOpenMcpSettings = { openedServer = it },
                    onOpenProviderSettings = { error("Unexpected provider settings") },
                    onCopyDiagnostics = {},
                    onClose = {},
                )
            }
        }

        node(R.string.common_retry).assertDoesNotExist()
        node(R.string.agent_screen_provider_settings).assertDoesNotExist()
        button(R.string.mcp_settings_action).performClick()
        compose.runOnIdle {
            assertEquals("server-a", openedServer)
            assertEquals(0, retries)
            failure = failure.copy(mcpServerId = null)
        }
        node(R.string.mcp_settings_action).assertDoesNotExist()
        compose.runOnIdle { failure = ChatError(type = ChatErrorType.NETWORK, message = "fixture") }
        button(R.string.common_retry).performClick()
        compose.runOnIdle { assertEquals(1, retries) }
    }

    private fun label(@StringRes id: Int) = compose.activity.getString(id)

    private fun node(@StringRes id: Int) = compose.onNodeWithText(label(id))

    private fun button(@StringRes id: Int) =
        compose.onNode(hasText(label(id)) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertIsDisplayed()
}
