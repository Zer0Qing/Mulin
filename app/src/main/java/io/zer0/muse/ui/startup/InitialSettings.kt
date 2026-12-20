package io.zer0.muse.ui.startup

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import io.zer0.common.Logger
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.onboarding.OnboardingScreen
import io.zer0.muse.ui.onboarding.OnboardingTransition
import io.zer0.muse.ui.settings.CloudBackupPage
import io.zer0.muse.ui.settings.SettingsDataPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first

internal sealed interface InitialSettings {
    data object Loading : InitialSettings
    data object Failed : InitialSettings
    data class Ready(val onboardingShown: Boolean) : InitialSettings
}

internal suspend fun readInitialSettings(settings: SettingsRepository): InitialSettings = try {
    coroutineScope {
        val providers = async { settings.providersFlow.first() }
        val onboarding = async { settings.onboardingShownFlow.first() }
        providers.await()
        InitialSettings.Ready(onboarding.await())
    }
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (failure: Exception) {
    Logger.w("Startup", "Could not read initial settings: ${failure.javaClass.simpleName}")
    InitialSettings.Failed
}

internal enum class SetupPage(val depth: Int) {
    WELCOME(0), RESTORE(1), CLOUD(2), CLOUD_WITH_SECRETS(2);

    fun previous(): SetupPage = when (this) {
        WELCOME, RESTORE -> WELCOME
        CLOUD, CLOUD_WITH_SECRETS -> RESTORE
    }
}

@Composable
internal fun SetupNavigation(onComplete: () -> Unit) {
    var current by rememberSaveable { mutableStateOf(SetupPage.WELCOME) }
    val holder = rememberSaveableStateHolder()
    OnboardingTransition(current, label = "setup-restore", order = { it.depth }) { page, active ->
        holder.SaveableStateProvider(page.name) {
            fun back() {
                if (page == current) current = page.previous()
            }
            BackHandler(enabled = active && page != SetupPage.WELCOME, onBack = ::back)
            when (page) {
                SetupPage.WELCOME -> OnboardingScreen(
                    onComplete = { if (page == current) onComplete() },
                    onRestoreBackup = { if (page == current) current = SetupPage.RESTORE },
                )
                SetupPage.RESTORE -> SettingsDataPage(
                    onBack = ::back,
                    onOpenCloudBackup = { secrets ->
                        if (page == current) current = if (secrets) SetupPage.CLOUD_WITH_SECRETS else SetupPage.CLOUD
                    },
                )
                SetupPage.CLOUD, SetupPage.CLOUD_WITH_SECRETS -> CloudBackupPage(
                    includeSecrets = page == SetupPage.CLOUD_WITH_SECRETS,
                    onBack = ::back,
                )
            }
        }
    }
}
