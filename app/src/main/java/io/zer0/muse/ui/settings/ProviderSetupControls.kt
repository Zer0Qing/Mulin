package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.data.provider.ProviderProbeFailure
import io.zer0.muse.data.provider.ProviderProbeResult
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.statusColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProviderSetupControls(
    setup: ProviderSetupState,
    needsSave: Boolean,
    savedNew: Boolean,
    enabled: Boolean,
    missingCredentials: Boolean,
    needsAuthorization: Boolean,
    canStart: Boolean,
    hasTestTarget: Boolean,
    canList: Boolean,
    canChooseDefault: Boolean,
    onChooseDefault: () -> Unit,
    onFindTestModel: () -> Unit,
    onAddModel: () -> Unit,
    onRetry: () -> Unit,
) {
    val busy = setup.action != null
    val failure = setup.catalogFailure
    val result = setup.result
    val feedback = rememberSettingsFeedback(Triple(setup.action, result, failure))
    val status = when {
        setup.action == ProviderSetupAction.TEST -> R.string.ui106_provider_testing_reply
        setup.action == ProviderSetupAction.DISCOVER -> R.string.provider_edit_discovering_models
        setup.action == ProviderSetupAction.REFRESH -> R.string.provider_edit_refreshing_models
        !enabled -> R.string.provider_edit_enable_before_test
        missingCredentials && needsAuthorization -> R.string.provider_edit_test_needs_auth
        missingCredentials -> R.string.provider_edit_test_needs_key
        needsSave -> R.string.provider_edit_save_before_test
        savedNew && result == null -> R.string.provider_edit_saved
        result == null && failure == null -> R.string.ui106_provider_test_pending
        else -> null
    }
    val reply = when (result) {
        is ProviderProbeResult.Replied -> stringResource(R.string.provider_edit_generation_succeeded, result.modelId)
        is ProviderProbeResult.Failed -> stringResource(
            R.string.provider_edit_generation_failed,
            stringResource(result.reason.messageRes()),
        )
        null -> null
    }
    val catalogMessage = when {
        failure == null -> null
        !canList -> stringResource(R.string.provider_edit_list_unavailable)
        failure == ProviderProbeFailure.EMPTY_MODELS -> stringResource(
            R.string.provider_edit_model_list_failed,
            stringResource(R.string.provider_edit_no_listed_models),
        )
        else -> stringResource(R.string.provider_edit_model_list_failed, stringResource(failure.messageRes()))
    }
    val needsManualModel = failure == ProviderProbeFailure.ENDPOINT ||
        failure == ProviderProbeFailure.EMPTY_MODELS || (!canList && !hasTestTarget)
    val showManualEntry = needsManualModel || (savedNew && result is ProviderProbeResult.Replied && !canChooseDefault && !busy)
    val showDefaultChoice = result is ProviderProbeResult.Replied && savedNew && canChooseDefault

    Column(
        modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        Ui106ProviderSectionTitle(stringResource(R.string.ui106_provider_connection_test))
        status?.let {
            Ui106ProviderReadout(
                stringResource(it),
                MuseIcons.activity,
                modifier = if (reply == null && catalogMessage == null) {
                    Modifier.settingsFeedback(feedback, MaterialTheme.colorScheme.primary)
                } else {
                    Modifier
                },
            )
        }
        reply?.let {
            val color = if (result is ProviderProbeResult.Replied) MaterialTheme.statusColors.success else MaterialTheme.colorScheme.error
            Ui106ProviderReadout(
                message = it,
                icon = if (result is ProviderProbeResult.Replied) MuseIcons.check else MuseIcons.activity,
                modifier = Modifier.settingsFeedback(feedback, color),
                color = color,
            )
        }
        catalogMessage?.let {
            val color = if (canList) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
            Ui106ProviderReadout(
                it,
                MuseIcons.atom,
                modifier = if (reply == null) Modifier.settingsFeedback(feedback, color) else Modifier,
                color = color,
            )
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            if (showDefaultChoice) {
                Ui106ProviderSetupAction(R.string.provider_edit_choose_default, onChooseDefault, !busy)
            }
            if (hasTestTarget || (canList && failure == null)) {
                Ui106ProviderSetupAction(
                    label = if (hasTestTarget) R.string.provider_edit_test_model else R.string.provider_edit_discover_models,
                    onClick = onFindTestModel,
                    enabled = canStart && enabled && !busy && !needsSave,
                    loading = setup.action == ProviderSetupAction.TEST || setup.action == ProviderSetupAction.DISCOVER,
                    emphasized = !showDefaultChoice,
                )
            }
            if (failure != null && canList) {
                Ui106ProviderSetupAction(R.string.provider_edit_retry_model_list, onRetry, !busy && !needsSave, emphasized = false)
            }
            if (showManualEntry) {
                Ui106ProviderSetupAction(R.string.provider_edit_add_model_manually, onAddModel, !busy, emphasized = needsManualModel)
            }
        }
    }
}

@Composable
private fun Ui106ProviderSetupAction(
    label: Int,
    onClick: () -> Unit,
    enabled: Boolean,
    loading: Boolean = false,
    emphasized: Boolean = true,
) {
    MuseCapsuleButton(
        text = stringResource(label),
        onClick = onClick,
        enabled = enabled,
        loading = loading,
        variant = if (emphasized) IosCapsuleButtonVariant.Secondary else IosCapsuleButtonVariant.Text,
        size = MuseButtonSize.Compact,
        fillWidth = false,
        labelMaxLines = 3,
    )
}
