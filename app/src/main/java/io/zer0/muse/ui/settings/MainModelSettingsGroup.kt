package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.provider.ProviderProbeFailure
import io.zer0.muse.data.routing.ModelCallHealthStore
import io.zer0.muse.data.routing.ModelCallRole
import io.zer0.muse.data.routing.ModelCallState
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.CardGroupScope
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.theme.MusePaddings

@Composable
internal fun MainModelSettingsGroup(
    providerId: String?,
    modelId: String?,
    modelRow: @Composable CardGroupScope.(hasFailure: Boolean) -> Unit,
) {
    val healthEntries by ModelCallHealthStore.entries.collectAsStateWithLifecycle()
    val statuses = remember(healthEntries, providerId, modelId) {
        mainModelHealthStatuses(providerId, modelId)
    }
    val (failures, successes) = statuses.partition { it.failureRes != null }
    var expanded by rememberSaveable(successes.isNotEmpty()) { mutableStateOf(false) }

    CardGroup(title = { Text(stringResource(R.string.settings_task_routing_main_models_label)) }) {
        this.modelRow(failures.isNotEmpty())
        if (failures.isNotEmpty()) {
            content(key = "main_model_health") {
                Column(
                    modifier = Modifier.padding(MusePaddings.cardInner)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                ) {
                    failures.forEach { status ->
                        Text(status.label(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
        if (successes.isNotEmpty()) {
            navigationItem(
                key = "main_model_health_details",
                title = stringResource(R.string.settings_main_model_health_details),
                expanded = expanded,
                onClick = { expanded = !expanded },
            )
            if (expanded) {
                content(key = "main_model_health_history") {
                    Column(Modifier.padding(MusePaddings.cardInner)) {
                        successes.forEach { status -> Text(status.label(), style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
        }
    }
}

private data class MainModelHealthStatus(val labelRes: Int, val failureRes: Int? = null) {
    @Composable
    fun label(): String {
        val result = if (failureRes == null) {
            stringResource(R.string.settings_main_model_check_success)
        } else {
            stringResource(R.string.settings_main_model_check_failed, stringResource(failureRes))
        }
        return stringResource(labelRes, result)
    }
}

private fun mainModelHealthStatuses(providerId: String?, modelId: String?): List<MainModelHealthStatus> {
    if (providerId == null || modelId == null) return emptyList()
    val actualCall = ModelCallHealthStore.stateFor(providerId, modelId, ModelCallRole.CHAT)
    val callStatus = when (actualCall) {
        ModelCallState.NotChecked -> null
        is ModelCallState.Success -> MainModelHealthStatus(R.string.settings_main_model_call_result)
        is ModelCallState.Failed -> MainModelHealthStatus(
            R.string.settings_main_model_call_result,
            modelCallFailureResource(actualCall.kind),
        )
    }
    val providerStatus = ModelCallHealthStore.providerTestSummary(providerId)?.let { check ->
        val label = when (check.lastCheckKind) {
            ProviderCheckKind.LIST.name -> R.string.settings_main_model_list_check_result
            ProviderCheckKind.CHAT.name -> R.string.settings_main_model_reply_check_result
            else -> R.string.settings_main_model_provider_check_result
        }
        MainModelHealthStatus(label, check.lastFailureAt?.let { modelCallFailureResource(check.lastErrorKind) })
    }
    return listOfNotNull(callStatus, providerStatus)
}

internal fun modelCallFailureResource(kind: String?): Int =
    ProviderProbeFailure.entries.firstOrNull { it.name == kind }?.messageRes() ?: when (kind) {
        "UnknownHostException", "ConnectException" -> R.string.err_chat_network_unresolvable
        "SocketTimeoutException", "TimeoutCancellationException" -> R.string.err_chat_network_timeout
        else -> R.string.err_chat_unknown
    }
