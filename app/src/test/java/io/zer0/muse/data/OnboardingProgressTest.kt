package io.zer0.muse.data

import org.junit.Assert.assertEquals
import org.junit.Test

class OnboardingProgressTest {
    @Test
    fun `legacy steps resume at the corresponding part of setup`() {
        val expected = listOf(0, 2, 2, 5, 5, 5, 5, 9, 9, 9)
        assertEquals(
            expected,
            expected.indices.map { oldPage ->
                OnboardingProgress.resumablePage(oldPage, providerSkipped = false)
            },
        )
        assertEquals(listOf(0, 2, 5, 9), OnboardingProgress.pages)
    }

    @Test
    fun `legacy skipped providers advance to optional downloads`() {
        assertEquals(OnboardingProgress.LOCAL_DOWNLOADS, OnboardingProgress.resumablePage(6, providerSkipped = true))
        assertEquals(OnboardingProgress.PROVIDER, OnboardingProgress.resumablePage(6, providerSkipped = false))
        assertEquals(OnboardingProgress.WELCOME, OnboardingProgress.resumablePage(42, providerSkipped = false))
    }
}
