package io.zer0.muse.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.agentbot.AgentModelRouter
import io.zer0.muse.data.assistant.AssistantRepository
import kotlinx.coroutines.flow.first
import org.koin.compose.koinInject

@Composable
internal fun providerDeletionConsequence(providerId: String): String {
    val settings: SettingsRepository = koinInject()
    val assistants: AssistantRepository = koinInject()
    val agentRoutes: AgentModelRouter = koinInject()
    var references by remember(providerId) { mutableIntStateOf(0) }
    LaunchedEffect(providerId) {
        resultOf {
            val router = agentRoutes.snapshot.value
            val task = settings.taskRoutingConfigFlow.first()
            val fixedIds = listOf(
                settings.activeProviderIdFlow.first(),
                settings.utilityModelBindingFlow.first()?.providerId,
                settings.utilityLargeModelBindingFlow.first()?.providerId,
                settings.visionProviderIdFlow.first(),
                settings.reviewProviderIdFlow.first(),
                settings.getRagConfig().cloudProviderId,
                settings.imageGenConfigFlow.first().providerId,
                settings.videoGenConfigFlow.first().providerId,
                settings.asrConfigFlow.first().providerId,
                settings.mediaConfigFlow.first().ttsProviderId,
                router.foreground.providerId, router.background.providerId, router.vision.providerId,
                task.chatProviderId, task.reasoningProviderId, task.codeProviderId,
                task.creativeProviderId, task.analysisProviderId,
            )
            fixedIds.count { it == providerId } +
                settings.sessionProviderOverridesFlow.first().values.count { it == providerId } +
                assistants.observeAll.first().count { it.providerId == providerId }
        }.onSuccess { references = it }.onError { _, error ->
            Logger.w("ProviderSettings", "Unable to count provider references", error)
        }
    }
    val consequence = stringResource(R.string.settings_provider_delete_consequence)
    return if (references == 0) {
        consequence
    } else {
        stringResource(R.string.provider_edit_references_count, references) + " " + consequence
    }
}
