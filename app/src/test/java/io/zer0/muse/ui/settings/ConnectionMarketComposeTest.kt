package io.zer0.muse.ui.settings

import android.app.Application
import android.content.Context
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.data.plugin.market.CatalogEntryIssue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "en", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ConnectionMarketComposeTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun pluginDiagnosticsExpandIntoReadOnlyDetailsAndKeepRefreshFailureSeparate() {
        val issue = CatalogEntryIssue("calendar", "2.0.0", "Fixture incompatibility")
        val failure = "Fixture refresh failure"
        var expanded by mutableStateOf(false)
        var refreshFailed by mutableStateOf(false)
        var retries = 0
        compose.setContent {
            MaterialTheme {
                LazyColumn {
                    if (refreshFailed) item { MarketErrorRow(reason = failure, onRetry = { retries++ }) }
                    marketCatalogIssues(listOf(issue), expanded) { expanded = !expanded }
                }
            }
        }

        val row = compose.onNodeWithText(context().getString(R.string.plugin_market_uninstallable_count, 1))
        val identity = compose.onNodeWithText(context().getString(R.string.plugin_market_issue_identity, issue.id, issue.version))
        val reason = compose.onNodeWithText(issue.reason)
        val retry = compose.onNodeWithText(text(R.string.common_retry))
        row.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, text(R.string.common_expand)))
        identity.assertDoesNotExist()
        retry.assertDoesNotExist()
        row.performClick()
        row.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, text(R.string.common_collapse)))
        identity.assertIsDisplayed().assertHasNoClickAction()
        reason.assertIsDisplayed().assertHasNoClickAction()

        compose.runOnIdle { refreshFailed = true }
        compose.onNodeWithText(failure).assertIsDisplayed()
        retry.performClick()
        row.performClick()
        identity.assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, retries) }
    }

    @Test
    fun mcpNoticePrioritizesFirstAndLaterFailuresAndPreservesFeaturedResults() {
        fun notice(failed: Boolean, completed: Boolean, loading: Boolean, rows: Boolean, filters: Boolean) =
            mcpMarketNotice(failed, completed, loading, rows, filters)

        assertEquals(McpMarketNotice.LOAD_FAILED, notice(true, false, false, false, true))
        assertEquals(McpMarketNotice.LOAD_FAILED, notice(true, true, false, true, true))
        assertNull(notice(false, true, true, false, true))
        assertNull(notice(false, true, false, true, true))
        assertEquals(McpMarketNotice.FILTER_EMPTY, notice(false, true, false, false, true))
        assertEquals(McpMarketNotice.EMPTY, notice(false, true, false, false, false))
    }

    @Test
    fun mcpNoticeOffersFilterResetOnlyForFilteredEmptyResults() {
        var notice by mutableStateOf(McpMarketNotice.FILTER_EMPTY)
        var filters = arrayListOf("", "", "ready", "")
        var retries = 0
        compose.setContent {
            MaterialTheme {
                McpMarketNoticeRow(
                    notice,
                    onRetry = { retries++ },
                    onResetFilters = {
                        filters = resetMcpMarketFilters()
                        notice = McpMarketNotice.EMPTY
                    },
                )
            }
        }

        val reset = compose.onNodeWithText(text(R.string.mcp_market_reset_active_filters))
        val retry = compose.onNodeWithText(text(R.string.common_retry))
        retry.assertDoesNotExist()
        reset.performClick()
        reset.assertDoesNotExist()
        retry.assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(listOf("", "", "", ""), filters)
            notice = McpMarketNotice.LOAD_FAILED
        }
        reset.assertDoesNotExist()
        retry.performClick()
        compose.runOnIdle { assertEquals(1, retries) }
    }

    private fun context(): Context = ApplicationProvider.getApplicationContext()

    private fun text(id: Int) = context().getString(id)
}
