package io.zer0.muse.ui.runtime

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.runtime.ConfigDiff
import io.zer0.muse.runtime.LastKnownGoodManifest
import io.zer0.muse.runtime.McpFingerprint
import io.zer0.muse.runtime.PluginFingerprint
import io.zer0.muse.runtime.RuntimeRecoveryState
import io.zer0.muse.runtime.SafeModeRecord
import io.zer0.muse.runtime.StartupDiagnostics
import io.zer0.muse.runtime.StartupFailureKind
import io.zer0.muse.runtime.StartupFailureRecord
import io.zer0.muse.runtime.StartupStage
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-w390dp-h840dp-mdpi")
class RuntimeRecoverySectionTest {

    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun inactiveSectionShowsFailureBackoffAndTriggersEnter() {
        var entered = false
        compose.setContent {
            MuseTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    RuntimeRecoverySection(
                        state = RuntimeRecoveryState(
                            lastGood = LastKnownGoodManifest(
                                recordedAtMs = 1L,
                                plugins = listOf(PluginFingerprint("p1", "1.0.0")),
                                mcpServers = listOf(McpFingerprint("m1", "One", "SSE")),
                            ),
                            lastFailure = StartupFailureRecord(
                                stage = StartupStage.MCP,
                                kind = StartupFailureKind.CONNECTION_LOST,
                                detail = "m1 / DnsFailed",
                                atMs = 1L,
                            ),
                            consecutiveFailures = 2,
                            nextAutoRetryAtMs = System.currentTimeMillis() + 60_000L,
                        ),
                        diff = ConfigDiff(
                            hasBaseline = true,
                            wouldIsolatePlugins = listOf("p1"),
                            wouldIsolateMcp = listOf("m1"),
                        ),
                        busy = false,
                        onEnterSafeMode = { entered = true },
                        onExitSafeMode = {},
                        onRestoreLastGood = {},
                    )
                }
            }
        }
        compose.onNodeWithText(context.getString(R.string.runtime_recovery_title)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.runtime_recovery_safe_mode_off)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.runtime_recovery_enter))
            .performScrollTo()
            .performClick()
        compose.runOnIdle { assertTrue(entered) }
    }

    @Test
    fun activeSectionExposesExitAndRollbackActions() {
        var exited = false
        var rolledBack = false
        compose.setContent {
            MuseTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    RuntimeRecoverySection(
                        state = RuntimeRecoveryState(
                            safeMode = SafeModeRecord(
                                active = true,
                                enteredAtMs = 5L,
                                reason = "TIMEOUT: m1",
                                trigger = "auto",
                                isolatedPluginIds = listOf("p1"),
                                isolatedMcpIds = listOf("m1"),
                            ),
                            consecutiveFailures = 3,
                            lastGood = LastKnownGoodManifest(recordedAtMs = 1L),
                        ),
                        diff = ConfigDiff(
                            hasBaseline = true,
                            wouldIsolatePlugins = listOf("p1"),
                            wouldIsolateMcp = listOf("m1"),
                        ),
                        busy = false,
                        onEnterSafeMode = {},
                        onExitSafeMode = { exited = true },
                        onRestoreLastGood = {},
                        onRollback = { rolledBack = true },
                    )
                }
            }
        }
        compose.onNodeWithText(context.getString(R.string.runtime_recovery_safe_mode_on)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.runtime_recovery_exit))
            .performScrollTo()
            .performClick()
        compose.onNodeWithText(context.getString(R.string.runtime_recovery_rollback))
            .performScrollTo()
            .performClick()
        compose.runOnIdle {
            assertTrue(exited)
            assertTrue(rolledBack)
        }
    }

    @Test
    fun diagnosticsTextIsSanitizedAndBounded() {
        val state = RuntimeRecoveryState(
            safeMode = SafeModeRecord(
                active = true,
                reason = "TIMEOUT: m1",
                trigger = "auto",
                isolatedPluginIds = listOf("p1"),
                isolatedMcpIds = listOf("m1"),
            ),
            consecutiveFailures = 3,
            lastFailure = StartupFailureRecord(
                stage = StartupStage.MCP,
                kind = StartupFailureKind.TIMEOUT,
                detail = "m1 / TIMED_OUT",
                atMs = 9L,
            ),
            lastGood = LastKnownGoodManifest(
                recordedAtMs = 7L,
                runtimeRevision = "r2",
                plugins = listOf(PluginFingerprint("p1", "1.0")),
                mcpServers = listOf(McpFingerprint("m1", "One", "SSE")),
            ),
            diagnostics = StartupDiagnostics(
                startupEntryElapsedMs = 120L,
                runtimeReadyElapsedMs = 900L,
                firstToolElapsedMs = 1500L,
                firstToolName = "runtime_selfcheck",
                peakRssKb = 123456L,
            ),
            pendingManualReview = listOf("plugin:p1"),
        )
        val diff = ConfigDiff(
            hasBaseline = true,
            wouldIsolatePlugins = listOf("p1"),
            wouldIsolateMcp = listOf("m1"),
        )
        val text = recoveryDiagnosticsText(state, diff, nowMs = 1_000L)
        assertTrue(text.contains("temporary_safe_mode=on"))
        assertTrue(text.contains("last_failure_kind=TIMEOUT"))
        assertTrue(text.contains("startup_entry_ms=120"))
        assertTrue(text.contains("first_tool_ms=1500"))
        assertTrue(text.contains("peak_rss_kb=123456"))
        assertTrue(text.contains("pending_manual_review=plugin:p1"))
        assertTrue(text.contains("last_good_runtime=r2"))
        assertTrue(recoveryDiagnosticsText(state.copy(diagnostics = state.diagnostics.copy(peakRssKb = null)), diff, 1_000L).contains("peak_rss_kb=unknown"))
        assertFalse(text.contains("http"))
        assertEquals("30s", formatRecoveryDuration(30_000L))
        assertEquals("1m 5s", formatRecoveryDuration(65_000L))
        assertEquals("2ms", formatRecoveryMillis(2L))
        assertEquals("—", formatRecoveryMillis(0L))
    }
}
