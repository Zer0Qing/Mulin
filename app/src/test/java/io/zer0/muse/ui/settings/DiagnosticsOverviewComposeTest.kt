package io.zer0.muse.ui.settings

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.diagnostics.ConnectionProbe
import io.zer0.muse.diagnostics.DatabaseFootprintEntry
import io.zer0.muse.diagnostics.DiagnosticsSnapshot
import io.zer0.muse.schedule.WakeDiagnostics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-w320dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DiagnosticsOverviewComposeTest {
    @get:Rule val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun networkStatesAndStorageFailureAreReadableWithMetricsCollapsed() {
        val web = mutableStateOf(DiagnosticsSnapshot.WebHostSection(0, null, false))
        val connection = mutableStateOf<ConnectionProbe.Result?>(null)
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    DiagnosticsOverview(snapshot(web.value), storageReadWrite = false, connection = connection.value)
                }
            }
        }

        val checks = action(R.string.settings_diagnostics27_network)
        checks.assert(disclosure(R.string.settings_diagnostics27_collapsed))
            .assert(hasText(text(R.string.settings_diagnostics_no_requests)))
        action(R.string.settings_diagnostics_storage).assert(hasText(text(R.string.ui107_system_storage_failed)))
        compose.onNodeWithText(text(R.string.settings_diagnostics_p95)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.settings_diagnostics_thresholds)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.settings_diagnostics_db_versions)).assertDoesNotExist()
        compose.onNodeWithText("private-fixture").assertDoesNotExist()

        checks.performClick().assert(disclosure(R.string.settings_diagnostics27_expanded))
        compose.onNodeWithText(text(R.string.settings_diagnostics_p95)).assertIsDisplayed()
        compose.runOnIdle { web.value = DiagnosticsSnapshot.WebHostSection(3, 31L, false) }
        checks.assert(hasText(text(R.string.settings_diagnostics_few_samples)))
        compose.onNodeWithText("31 ms · " + text(R.string.settings_diagnostics_few_samples)).assertIsDisplayed()
        checks.performClick().assert(disclosure(R.string.settings_diagnostics27_collapsed))
        compose.onNodeWithText(text(R.string.settings_diagnostics_p95)).assertDoesNotExist()

        compose.runOnIdle {
            connection.value = ConnectionProbe.Result(ConnectionProbe.Route.DIRECT, ConnectionProbe.Status.TIMED_OUT)
        }
        checks.assert(hasText(text(R.string.settings_diagnostics27_probe_timeout)))
        action(R.string.settings_diagnostics_storage).performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.settings_diagnostics_total_bytes)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("facts_private-fixture.db").assertDoesNotExist()
    }

    @Test
    fun backgroundDetailsFollowTheDisclosureStateInBothPlacements() {
        val data = snapshot(DiagnosticsSnapshot.WebHostSection(0, null, false))
        val background = mutableStateOf(data.background)
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    DiagnosticsOverview(data.copy(background = background.value), storageReadWrite = true, connection = null)
                    if (!background.value.hasDiagnosticProblem()) DiagnosticsBackground(background.value)
                }
            }
        }

        val row = action(R.string.settings_diagnostics_background)
        val emptyDetails = compose.onNodeWithText(text(R.string.settings_diagnostics_bg_none))
        row.performScrollTo().assert(disclosure(R.string.settings_diagnostics27_collapsed))
        emptyDetails.assertDoesNotExist()
        row.performClick().assert(disclosure(R.string.settings_diagnostics27_expanded))
        emptyDetails.performScrollTo().assertIsDisplayed()
        row.performScrollTo().performClick().assert(disclosure(R.string.settings_diagnostics27_collapsed))
        emptyDetails.assertDoesNotExist()

        val localError = "private fixture failure"
        compose.runOnIdle { background.value = background.value.copy(error = localError) }
        val failedDetails = compose.onNodeWithText(text(R.string.settings_diagnostics27_background_unavailable))
        row.performScrollTo().assert(hasText(text(R.string.settings_diagnostics_bg_error)))
            .assert(disclosure(R.string.settings_diagnostics27_collapsed))
        failedDetails.assertDoesNotExist()
        row.performClick().assert(disclosure(R.string.settings_diagnostics27_expanded))
        failedDetails.performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(localError, substring = true).assertDoesNotExist()
        row.performScrollTo().performClick().assert(disclosure(R.string.settings_diagnostics27_collapsed))
        failedDetails.assertDoesNotExist()
    }

    @Test
    fun collectionFailureExposesRetryAndKeepsReportUnavailable() {
        val failed = mutableStateOf(false)
        var retries = 0
        compose.setContent {
            MaterialTheme {
                Column {
                    DiagnosticsCollectionStatus(failed = failed.value, onRetry = {
                        retries++
                        failed.value = false
                    })
                    DiagnosticsExportActions(onReport = null, onZip = {}, enabled = true, zipBusy = false)
                }
            }
        }
        compose.onNodeWithText(text(R.string.settings_diagnostics_loading)).assertIsDisplayed()
        action(R.string.common_retry).assertDoesNotExist()
        compose.runOnIdle { failed.value = true }
        compose.onNodeWithText(text(R.string.settings_diagnostics27_collection_failed)).assertIsDisplayed()
        action(R.string.settings_diagnostics27_view_report).assertDoesNotExist()
        action(R.string.settings_diagnostics27_export_zip).assertIsDisplayed()
        action(R.string.common_retry).performClick()
        compose.onNodeWithText(text(R.string.settings_diagnostics_loading)).assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, retries) }
    }

    @Test
    fun reportCopyRetriesTheVisiblePayloadAndCancellingDoesNotCopyOrShare() {
        val preview = DiagnosticSharePreview89()
        val payload = connectionDiagnosticJson("""{"collectedAt":"2026-12-14T00:00:00Z"}""", null, false)
        val copies = mutableListOf<String>()
        val shares = mutableListOf<String>()
        var canCopy = false
        compose.setContent {
            MaterialTheme {
                DiagnosticsExportActions(
                    onReport = {
                        preview.openReport(
                            payload,
                            copy = {
                                copies.add(it)
                                canCopy
                            },
                            share = { shares.add(it) },
                        )
                    },
                    onZip = {},
                    enabled = preview.pending == null && !preview.isSharing,
                    zipBusy = false,
                )
                DiagnosticSharePreviewDialog(preview)
            }
        }

        action(R.string.settings_diagnostics27_view_report).performClick()
        compose.onNodeWithText(text(R.string.settings_diagnostics27_report)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.ux89_diagnostic_json_redaction)).assertExists()
        compose.onNodeWithText(payload).assertExists()
        action(R.string.common_cancel).performClick()
        compose.runOnIdle {
            assertTrue(copies.isEmpty())
            assertTrue(shares.isEmpty())
        }

        action(R.string.settings_diagnostics27_view_report).performClick()
        action(R.string.common_copy).performClick()
        compose.onNodeWithText(text(R.string.chat_copy_failed)).assertIsDisplayed()
        compose.onNodeWithText(payload).assertExists()
        compose.runOnIdle { canCopy = true }
        action(R.string.common_copy).performClick()
        compose.onNodeWithText(text(R.string.settings_diagnostics27_report)).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(listOf(payload, payload), copies)
            assertTrue(shares.isEmpty())
        }

        action(R.string.settings_diagnostics27_view_report).performClick()
        action(R.string.settings_diagnostics_export_file).performClick()
        compose.runOnIdle { assertEquals(listOf(payload), shares) }
    }

    @Test
    fun zipKeepsItsOwnScopeAndCancellingDoesNotStartSharing() {
        val preview = DiagnosticSharePreview89()
        var shares = 0
        compose.setContent {
            MaterialTheme {
                DiagnosticsExportActions(
                    onReport = null,
                    onZip = { preview.open(DiagnosticShareFormat.ZIP) { shares++ } },
                    enabled = preview.pending == null && !preview.isSharing,
                    zipBusy = false,
                )
                DiagnosticSharePreviewDialog(preview)
            }
        }
        action(R.string.settings_diagnostics27_export_zip).performClick()
        compose.onNodeWithText(text(R.string.ux89_diagnostic_zip_contents)).assertExists()
        compose.onNodeWithText(text(R.string.ux89_diagnostic_zip_redaction)).assertExists()
        compose.onNodeWithText(text(R.string.ux89_diagnostic_json_redaction)).assertDoesNotExist()
        action(R.string.common_cancel).performClick()
        compose.runOnIdle {
            assertNull(preview.pending)
            assertEquals(0, shares)
        }
    }

    private fun action(id: Int) = compose.onNode(hasText(text(id)) and hasClickAction())

    private fun disclosure(id: Int): SemanticsMatcher =
        SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, text(id))

    private fun text(id: Int): String = context.getString(id)

    private fun snapshot(web: DiagnosticsSnapshot.WebHostSection) = DiagnosticsSnapshot(
        collectedAt = "2026-12-14T00:00:00Z",
        app = DiagnosticsSnapshot.AppSection("2.8.0", 312, 154, 20, 5),
        storage = DiagnosticsSnapshot.StorageSection(
            databases = listOf(DatabaseFootprintEntry("facts_private-fixture.db", 1, 0, 0, true)),
            logBytes = 0,
            totalBytes = 1,
        ),
        mainThread = DiagnosticsSnapshot.MainThreadSection(0, 0, 0, 7L, 40L),
        webHost = web,
        background = WakeDiagnostics(emptyList(), null, null, 0L, "", "", ""),
    )
}
