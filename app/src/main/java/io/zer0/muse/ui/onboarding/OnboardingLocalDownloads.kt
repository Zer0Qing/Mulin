package io.zer0.muse.ui.onboarding

import androidx.compose.runtime.Composable
import io.zer0.muse.R
import io.zer0.muse.ui.settings.OfflineResourceDirectory

@Composable
internal fun OnboardingLocalDownloads() {
    PaperTitle(R.string.onboarding_local_title)
    PaperDescription(R.string.onboarding_local_description)
    OfflineResourceDirectory()
}
