package io.zer0.muse.ui.startup

import android.app.Application
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.data.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class InitialSettingsTest {
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun failureCanResubscribeAndAnEmptyProviderListStillCountsAsReady() = runTest {
        val settings = mockk<SettingsRepository>()
        val shown = MutableSharedFlow<Boolean>()
        every { settings.providersFlow } returns flowOf(emptyList())
        every { settings.onboardingShownFlow } returns flow { throw IOException("fixture") }
        assertEquals(InitialSettings.Failed, readInitialSettings(settings))
        every { settings.onboardingShownFlow } returns shown
        val setup = async { readInitialSettings(settings) }
        runCurrent()
        assertFalse(setup.isCompleted)
        shown.emit(false)
        assertEquals(InitialSettings.Ready(false), setup.await())
        every { settings.onboardingShownFlow } returns flowOf(true)
        assertEquals(InitialSettings.Ready(true), readInitialSettings(settings))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun onboardingFlagAloneDoesNotExposeTheHomeDestination() = runTest {
        val settings = mockk<SettingsRepository>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        every { settings.onboardingShownFlow } returns flowOf(true)
        every { settings.providersFlow } returns flow {
            release.await()
            emit(emptyList())
        }
        val initial = async { readInitialSettings(settings) }
        runCurrent()
        assertFalse(initial.isCompleted)
        release.complete(Unit)
        assertEquals(InitialSettings.Ready(true), initial.await())
    }

    @Test fun cancellationNeverReportsFailure() = runTest {
        val settings = mockk<SettingsRepository>()
        every { settings.providersFlow } returns flow { throw CancellationException("fixture") }
        every { settings.onboardingShownFlow } returns flowOf(true)
        assertTrue(runCatching { readInitialSettings(settings) }.exceptionOrNull() is CancellationException)
    }

    @Test fun bothCloudVariantsReturnToRestoreBeforeWelcome() {
        for (page in listOf(SetupPage.CLOUD, SetupPage.CLOUD_WITH_SECRETS)) {
            assertEquals(SetupPage.RESTORE, page.previous())
            assertEquals(SetupPage.WELCOME, page.previous().previous())
        }
    }
}
