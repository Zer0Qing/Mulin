package io.zer0.muse.ui.settings

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.runtime.RuntimeGeneration
import io.zer0.muse.runtime.RuntimeHealthCheck
import io.zer0.muse.runtime.RuntimeLocalCheck
import io.zer0.muse.runtime.RuntimeManifest
import io.zer0.muse.runtime.RuntimeState
import io.zer0.muse.runtime.RuntimeVersion
import io.zer0.muse.ui.runtime.RuntimeVersionPicker
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-w390dp-h840dp-mdpi")
class RuntimeStatusCopyTest {
    @get:Rule val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun statusShowsCapabilitiesOnlyForAnInstalledGeneration() {
        var state by mutableStateOf<RuntimeState>(RuntimeState.NotInstalled)
        var lastCheck by mutableStateOf<RuntimeLocalCheck?>(null)
        compose.setContent {
            MuseTheme {
                RuntimeManagementCard(
                    state = state,
                    progress = null,
                    serviceActive = false,
                    maintenanceLabel = null,
                    errorLabel = null,
                    canResume = false,
                    hasRollback = false,
                    hasFiles = false,
                    lastCheck = lastCheck,
                    onAction = {},
                )
            }
        }

        node(R.string.runtime_card_title).assertIsDisplayed()
        node(R.string.runtime_default_support).assertDoesNotExist()
        node(R.string.runtime_local_node).assertDoesNotExist()
        node(R.string.runtime_local_python).assertDoesNotExist()

        compose.runOnIdle { state = RuntimeState.Broken("fixture") }
        node(R.string.onboarding_runtime_needs_repair).assertIsDisplayed()
        node(R.string.runtime_default_support).assertDoesNotExist()
        node(R.string.runtime_local_python).assertDoesNotExist()

        compose.runOnIdle { state = RuntimeState.Ready("r2", 1024) }
        node(R.string.runtime_notif_done).assertIsDisplayed()
        node(R.string.runtime_local_node).assertIsDisplayed()
        node(R.string.runtime_local_python).assertDoesNotExist()

        compose.runOnIdle { state = RuntimeState.Ready("r3", 1024, hasPython = true) }
        node(R.string.runtime_local_python).assertIsDisplayed()
        node(R.string.runtime_local_node).assertDoesNotExist()

        compose.runOnIdle {
            lastCheck = RuntimeLocalCheck(
                generation = RuntimeGeneration("r3", "r3"),
                checkedAt = 0L,
                hasPython = true,
                result = RuntimeHealthCheck("r3", healthy = false),
            )
        }
        node(R.string.onboarding_runtime_needs_repair).assertIsDisplayed()
        node(R.string.runtime_local_python).assertDoesNotExist()
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assertIsDisplayed()
        node(R.string.runtime_action_repair).assertIsDisplayed()
    }

    @Test
    fun pickerShowsArchiveCapabilitiesAndPassesTheSelectedArchiveThrough() {
        val archive = RuntimeManifest.Archive("fixture.tar.gz", 1024, "a".repeat(64), emptyList())
        val nodeVersion = RuntimeVersion("r2", label = "Node fixture", archive = archive, installedBytes = 2048)
        val pythonVersion = nodeVersion.copy(revision = "r3", label = "Python fixture", upstream = mapOf("python" to "3.12"))
        var selected: RuntimeVersion? = null
        compose.setContent {
            MuseTheme {
                RuntimeVersionPicker(
                    versions = listOf(nodeVersion, pythonVersion),
                    currentRevision = null,
                    loading = false,
                    onRetry = {},
                    onDismiss = {},
                    onInstallRemote = {},
                    onInstallLocal = { selected = it },
                    onInstallCustom = {},
                    permittedUpdates = emptySet(),
                )
            }
        }
        node(R.string.runtime_package_node, substring = true).assertIsDisplayed()
        node(R.string.runtime_package_python, substring = true).assertIsDisplayed()
        node(R.string.runtime_local_python).assertDoesNotExist()
        compose.onNodeWithText(pythonVersion.label).performClick()
        node(R.string.runtime_action_local_install).performClick()
        compose.runOnIdle { assertEquals(pythonVersion, selected) }
    }

    private fun node(label: Int, substring: Boolean = false) = compose.onNodeWithText(context.getString(label), substring)
}
