package io.zer0.muse.ui.common

import androidx.lifecycle.Lifecycle
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.media.DesktopShortcuts
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeBriefingDeliveryTest {
    @Test
    fun homeRechecksDueWorkOnResumeOnlyWhenSchedulingIsEnabled() = runTest {
        val settings = mockk<SettingsRepository>()
        val enabled = MutableStateFlow(false)
        every { settings.scheduleWorkEnabledFlow } returns enabled
        var requests = 0
        catchUpHomeBriefing(settings) { requests++ }
        assertEquals(0, requests)
        enabled.value = true
        repeat(2) { catchUpHomeBriefing(settings) { requests++ } }
        assertEquals(2, requests)
    }

    @Test
    fun failedDeliveryDoesNotConsumeTheDailyGreeting() = runTest {
        val settings = mockk<SettingsRepository>(relaxed = true)
        val date = "2026-12-11"
        coEvery { settings.getLastGreetingNotifyDate() } returnsMany listOf(null, null, date)
        postGreetingOnce(settings, date) { false }
        coVerify(exactly = 0) { settings.saveLastGreetingNotifyDate(any()) }
        postGreetingOnce(settings, date) { true }
        postGreetingOnce(settings, date) { error("Already delivered") }
        coVerify(exactly = 1) { settings.saveLastGreetingNotifyDate(date) }
    }

    @Test
    fun keyboardNavigationRequiresAResumedDestinationAfterOnboarding() {
        assertFalse(DesktopShortcuts.canNavigate(true, true, true, Lifecycle.State.RESUMED))
        assertFalse(DesktopShortcuts.canNavigate(true, false, false, Lifecycle.State.RESUMED))
        assertFalse(DesktopShortcuts.canNavigate(true, true, false, null))
        assertFalse(DesktopShortcuts.canNavigate(true, true, false, Lifecycle.State.STARTED))
        assertTrue(DesktopShortcuts.canNavigate(true, true, false, Lifecycle.State.RESUMED))
    }
}
