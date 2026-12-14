package io.zer0.muse.ui.settings

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkInfo
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import io.zer0.muse.R
import io.zer0.muse.localmodel.LocalTextModelStatus
import io.zer0.muse.localmodel.LocalTextModelStore
import io.zer0.muse.runtime.RuntimeInstaller
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowNetworkInfo

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-w390dp-h840dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OfflineResourceCatalogComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun modelFiltersKeepBothSpeechResourcesAndShowEachResourceOnceAcrossTransitions() {
        val runtime = option(LocalDownload.RUNTIME, LocalTextModelStatus.Ready(SIZE))
        val text = option(LocalDownload.TEXT, LocalTextModelStatus.Missing(0))
        val speech = option(LocalDownload.SPEECH, LocalTextModelStatus.Missing(0))
        val speaker = option(LocalDownload.SPEAKER, LocalTextModelStatus.Ready(SIZE))
        val options = showCatalog(listOf(runtime, text, speech, speaker), initialSpeech = true)

        label(R.string.resource_model_filter_speech).assertIsSelected()
        assertRows(speech.kind to 1, speaker.kind to 1, text.kind to 0, runtime.kind to 0)
        label(R.string.resource_tasks_title).assertDoesNotExist()

        label(R.string.common_all).performClick()
        assertRows(speech.kind to 1, speaker.kind to 1, text.kind to 1, runtime.kind to 0)
        label(R.string.resource_environment_tab).performClick()
        assertRows(speech.kind to 0, speaker.kind to 0, text.kind to 0, runtime.kind to 1)
        label(R.string.resource_available_title).assertDoesNotExist()

        label(R.string.resource_models_tab).performClick()
        label(R.string.common_all).assertIsSelected()
        var pauses = 0
        val downloading = text.copy(
            active = true,
            status = LocalTextModelStatus.Downloading(SIZE / 2, verifying = false).status(),
            pause = {
                pauses++
                options.value = listOf(runtime, text.copy(status = LocalTextModelStatus.Missing(50).status()), speech, speaker)
            },
        )
        compose.runOnIdle { options.value = listOf(runtime, downloading, speech, speaker) }
        label(R.string.resource_tasks_title).assertIsDisplayed()
        assertRows(text.kind to 1)
        rowAction(R.string.onboarding_local_pause, text.kind).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, pauses) }
        assertRows(text.kind to 1)
        label(R.string.resource_tasks_title).assertIsDisplayed()
        rowAction(R.string.onboarding_local_resume, text.kind).assertExists()

        val installed = text.copy(
            status = LocalTextModelStatus.Ready(SIZE).status(),
            currentlyInstalled = true,
            management = { _ -> Text("Text storage") },
        )
        compose.runOnIdle { options.value = listOf(runtime, installed, speech, speaker) }
        label(R.string.resource_tasks_title).assertDoesNotExist()
        assertRows(text.kind to 1)
        rowAction(R.string.resource_action_manage, text.kind).performScrollTo().performClick()
        compose.onNodeWithText("Text storage").assertIsDisplayed()
    }

    @Test
    fun activeSpeechRowOpensProgressWithoutPausingAndTrailingActionPausesWithoutOpening() {
        var pauses = 0
        val speech = option(LocalDownload.SPEECH, LocalTextModelStatus.Missing(0)).copy(
            active = true,
            status = DownloadStatus(R.string.runtime_stage_downloading, fraction = 0.5f),
            pause = { pauses++ },
        )
        showCatalog(listOf(speech), initialSpeech = true)

        val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        val details = compose.onNode(hasText(name(speech.kind)) and button)
        val pause = rowAction(R.string.onboarding_local_pause, speech.kind)
        details.assertHasClickAction()
        pause.assert(button).assertHasClickAction()

        details.performTouchInput { click() }
        panelLabel(R.string.runtime_stage_downloading).assertIsDisplayed()
        panelLabel(R.string.resource_sensevoice_attribution).assertIsDisplayed()
        compose.onNode(
            hasAnyAncestor(isDialog()) and SemanticsMatcher.expectValue(
                SemanticsProperties.ProgressBarRangeInfo,
                ProgressBarRangeInfo(0.5f, 0f..1f),
            ),
        ).assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, pauses) }

        compose.onNode(hasAnyAncestor(isDialog()) and hasContentDescription(compose.activity.getString(R.string.common_close)))
            .performClick()
        compose.onNode(isDialog()).assertDoesNotExist()
        pause.performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, pauses) }
        compose.onNode(isDialog()).assertDoesNotExist()
    }

    @Test
    fun meteredConfirmationShowsSizeAndCancelDoesNotStartDownload() {
        setMeteredNetwork()
        var starts = 0
        showCatalog(listOf(option(LocalDownload.TEXT, LocalTextModelStatus.Missing(0)).copy(start = { starts++ })))

        rowAction(R.string.onboarding_local_download, LocalDownload.TEXT).performClick()
        val formattedSize = Formatter.formatShortFileSize(compose.activity, SIZE)
        compose.onNodeWithText(compose.activity.getString(R.string.onboarding_local_confirm_size, formattedSize)).assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, starts) }
        panelLabel(R.string.common_cancel).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(0, starts) }
        panelLabel(R.string.common_cancel).assertDoesNotExist()

        rowAction(R.string.onboarding_local_download, LocalDownload.TEXT).performClick()
        panelLabel(R.string.onboarding_local_download).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, starts) }
    }

    @Test
    fun failedPartialDownloadKeepsRetryAndStorageManagementWhenNetworkIsUnavailable() {
        shadowOf(connectivity()).setDefaultNetworkActive(false)
        var starts = 0
        val failed = option(LocalDownload.TEXT, LocalTextModelStatus.Failed(50)).copy(
            start = { starts++ },
            hasPartial = true,
            management = { _ -> Text("Partial files") },
        )
        showCatalog(listOf(failed))

        assertRows(failed.kind to 1)
        label(R.string.resource_available_title).assertIsDisplayed()
        rowAction(R.string.common_retry, failed.kind).performClick()
        panelLabel(R.string.common_retry).performScrollTo().performClick()
        panelLabel(R.string.local_text_network_unavailable).assertExists()
        compose.runOnIdle { assertEquals(0, starts) }
        panelLabel(R.string.resource_action_manage).performScrollTo().performClick()
        compose.onNodeWithText("Partial files").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, starts) }
    }

    @Test
    fun activeRuntimeCanStillCancelFromItsProgressPanel() {
        var cancels = 0
        val runtime = option(LocalDownload.RUNTIME, LocalTextModelStatus.PreparingDownload).copy(
            active = true,
            pause = { cancels++ },
        )
        showCatalog(listOf(runtime), initialTab = 0, runtime = RuntimeDirectoryDetails(progress = RuntimeInstaller.Progress.SelfCheck))
        assertRows(runtime.kind to 1)
        label(R.string.resource_tasks_title).assertIsDisplayed()

        rowAction(R.string.resource_action_manage, runtime.kind).performClick()
        panelLabel(R.string.runtime_stage_self_check).assertIsDisplayed()
        panelLabel(R.string.runtime_action_cancel).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, cancels) }
    }

    private fun setMeteredNetwork() {
        val manager = connectivity()
        val shadow = shadowOf(manager)
        shadow.setDefaultNetworkActive(true)
        shadow.setActiveNetworkInfo(
            ShadowNetworkInfo.newInstance(
                NetworkInfo.DetailedState.CONNECTED,
                ConnectivityManager.TYPE_MOBILE,
                0,
                true,
                true,
            ),
        )
        val capabilities = ShadowNetworkCapabilities.newInstance()
        shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadow.setNetworkCapabilities(requireNotNull(manager.activeNetwork), capabilities)
    }

    private fun connectivity() = requireNotNull(compose.activity.getSystemService(ConnectivityManager::class.java))

    private fun showCatalog(
        initial: List<DownloadOption>,
        initialTab: Int = 1,
        initialSpeech: Boolean = false,
        runtime: RuntimeDirectoryDetails = RuntimeDirectoryDetails(),
    ) = mutableStateOf(initial).also { options ->
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    OfflineResourceCatalog(
                        options = options.value,
                        initialTab = initialTab,
                        initialSpeechFilter = initialSpeech,
                        runtime = runtime,
                    )
                }
            }
        }
    }

    private fun option(kind: LocalDownload, status: LocalTextModelStatus) = DownloadOption(
        kind = kind,
        bytes = SIZE,
        status = status.status(),
        start = {},
        currentlyInstalled = status is LocalTextModelStatus.Ready,
    )

    private fun assertRows(vararg rows: Pair<LocalDownload, Int>) {
        rows.forEach { (kind, count) -> compose.onAllNodesWithText(name(kind), useUnmergedTree = true).assertCountEquals(count) }
    }

    private fun rowAction(res: Int, kind: LocalDownload) = compose.onNodeWithContentDescription(
        compose.activity.getString(R.string.resource_row_action, compose.activity.getString(res), name(kind)),
    )

    private fun panelLabel(res: Int) = compose.onNode(
        hasText(compose.activity.getString(res)) and hasAnyAncestor(isDialog()),
    )

    private fun label(res: Int) = compose.onNodeWithText(compose.activity.getString(res))

    private fun name(kind: LocalDownload): String = if (kind == LocalDownload.TEXT) {
        compose.activity.getString(kind.title, LocalTextModelStore.DISPLAY_NAME)
    } else {
        compose.activity.getString(kind.title)
    }

    private companion object {
        const val SIZE = 1024L * 1024
    }
}
