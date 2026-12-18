package io.zer0.muse.ui.onboarding

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.ai.core.Model
import io.zer0.muse.R
import io.zer0.muse.localmodel.LocalTextModelStatus
import io.zer0.muse.localmodel.LocalTextModelStore
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.settings.OfflineResourceDirectory

@Composable
internal fun OnboardingLocalDownloads(
    preferLocal: Boolean = false,
    onlineModel: Model? = null,
    enabled: Boolean = true,
    onTry: (Ui106OnboardTrialMode) -> Unit = {},
) {
    val localStatus by LocalTextModelStore.status.collectAsStateWithLifecycle()
    val localReady = localStatus is LocalTextModelStatus.Ready
    if (onlineModel != null || localReady) {
        PaperTitle(R.string.ui106_onboard_try_title)
        val modes = if (preferLocal) {
            listOf(Ui106OnboardTrialMode.LOCAL, Ui106OnboardTrialMode.ONLINE)
        } else {
            listOf(Ui106OnboardTrialMode.ONLINE, Ui106OnboardTrialMode.LOCAL)
        }
        modes.forEach { mode ->
            when (mode) {
                Ui106OnboardTrialMode.ONLINE -> if (onlineModel != null) {
                    PaperRow(
                        label = stringResource(R.string.ui106_onboard_online_try),
                        value = onlineModel.name,
                        icon = MuseIcons.globe,
                        enabled = enabled,
                        onClick = { onTry(mode) },
                    )
                }
                Ui106OnboardTrialMode.LOCAL -> if (localReady) {
                    PaperRow(
                        label = stringResource(R.string.ui106_onboard_local_try),
                        value = LocalTextModelStore.DISPLAY_NAME,
                        icon = MuseIcons.deviceMobile,
                        enabled = enabled,
                        onClick = { onTry(mode) },
                    )
                }
            }
        }
        PaperDivider()
        PaperSection(R.string.onboarding_local_title)
    } else {
        PaperTitle(R.string.onboarding_local_title)
    }
    PaperDescription(R.string.onboarding_local_description)
    OfflineResourceDirectory(initialTab = if (preferLocal) 1 else 0)
}
