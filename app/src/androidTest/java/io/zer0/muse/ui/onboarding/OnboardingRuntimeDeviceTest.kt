package io.zer0.muse.ui.onboarding

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.asr.local.LocalModelDownloader
import io.zer0.muse.asr.local.RecordingSpeakerResource
import io.zer0.muse.localmodel.LocalTextModelStore
import io.zer0.muse.runtime.RuntimeInstallService
import io.zer0.muse.runtime.RuntimeInstallStatus
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OnboardingRuntimeDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun downloadsAreIdleUntilConfirmedAndCancelKeepsThemIdle() {
        val startingText = LocalTextModelStore.status.value
        val startingSpeech = LocalModelDownloader.state.value
        val startingSpeakers = RecordingSpeakerResource.status.value.operation
        compose.setContent {
            MuseTheme {
                OnboardingPaperPage(
                    page = 4,
                    enabled = true,
                    error = null,
                    onBack = {},
                    primaryLabel = R.string.onboarding_button_open_home,
                    onPrimary = {},
                ) { OnboardingLocalDownloads() }
            }
        }
        node(R.string.onboarding_local_title).assertExists()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(context.getString(R.string.resource_environment_tab)).fetchSemanticsNodes().isNotEmpty()
        }
        val firstDownload = compose.onAllNodesWithText(context.getString(R.string.onboarding_local_download))[0]
        firstDownload.performClick()
        node(R.string.common_cancel).performClick()
        assertFalse(RuntimeInstallStatus.serviceActive.value)
        assertEquals(startingSpeech, LocalModelDownloader.state.value)
        assertEquals(startingSpeakers, RecordingSpeakerResource.status.value.operation)
        assertTrue(
            startingText == LocalTextModelStore.status.value || LocalTextModelStore.status.value is io.zer0.muse.localmodel.LocalTextModelStatus.Missing,
        )
    }

    @Test
    fun rejectedServiceRequestCanBeRetriedAndDuplicateAcceptedRequestsAreIgnored() {
        assertFalse(RuntimeInstallStatus.serviceActive.value)
        val originalError = RuntimeInstallStatus.lastError.value
        var requests = 0
        val serviceContext = object : ContextWrapper(context) {
            override fun startForegroundService(service: Intent): ComponentName {
                requests++
                if (requests == 1) throw IllegalStateException("fixture service rejection")
                return ComponentName(context, RuntimeInstallService::class.java)
            }
        }
        try {
            RuntimeInstallService.start(serviceContext)
            assertFalse(RuntimeInstallStatus.serviceActive.value)
            assertEquals(context.getString(R.string.runtime_install_failed), RuntimeInstallStatus.lastError.value)
            RuntimeInstallService.start(serviceContext)
            RuntimeInstallService.start(serviceContext)
            assertTrue(RuntimeInstallStatus.serviceActive.value)
            assertNull(RuntimeInstallStatus.lastError.value)
            assertEquals(2, requests)
        } finally {
            RuntimeInstallStatus.endService()
            RuntimeInstallStatus.fail(originalError)
        }
    }

    private fun node(resource: Int) = compose.onNodeWithText(context.getString(resource))
}
