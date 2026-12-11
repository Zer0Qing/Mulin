package io.zer0.muse.ui.settings

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.zer0.muse.R
import io.zer0.muse.data.provider.ProviderProbeFailure
import io.zer0.muse.data.provider.ProviderProbeResult
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.statusColors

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
    val status = when {
        setup.action == ProviderSetupAction.DISCOVER -> R.string.provider_edit_discovering_models
        setup.action == ProviderSetupAction.REFRESH -> R.string.provider_edit_refreshing_models
        needsSave -> R.string.provider_edit_save_before_test
        !enabled -> R.string.provider_edit_enable_before_test
        missingCredentials -> if (needsAuthorization) R.string.provider_edit_test_needs_auth else R.string.provider_edit_test_needs_key
        savedNew && result == null -> R.string.provider_edit_saved
        else -> null
    }
    Column(
        modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        val reply = when (result) {
            is ProviderProbeResult.Replied -> stringResource(R.string.provider_edit_generation_succeeded, result.modelId)
            is ProviderProbeResult.Failed -> stringResource(R.string.provider_edit_generation_failed, stringResource(result.reason.messageRes()))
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
        Column {
            ProviderFeedback(
                message = status?.let { stringResource(it) },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ProviderFeedback(
                message = reply,
                color = if (result is ProviderProbeResult.Replied) MaterialTheme.statusColors.success else MaterialTheme.colorScheme.error,
            )
            ProviderFeedback(message = catalogMessage, color = MaterialTheme.colorScheme.error)
        }
        val showRetry = failure != null && canList
        ProviderActionVisibility(showRetry) {
            MuseCapsuleButton(
                text = stringResource(R.string.provider_edit_retry_model_list),
                onClick = onRetry,
                enabled = showRetry && !busy && !needsSave,
                variant = IosCapsuleButtonVariant.Secondary,
                fillWidth = false,
                labelMaxLines = 2,
            )
        }
        val needsManualModel = !hasTestTarget && (!canList || failure == ProviderProbeFailure.ENDPOINT || failure == ProviderProbeFailure.EMPTY_MODELS)
        val showManualEntry = needsManualModel || (savedNew && result is ProviderProbeResult.Replied && !canChooseDefault && !busy)
        ProviderActionVisibility(showManualEntry) {
            MuseCapsuleButton(
                text = stringResource(R.string.provider_edit_add_model_manually),
                onClick = onAddModel,
                variant = IosCapsuleButtonVariant.Text,
                enabled = showManualEntry && !busy,
                fillWidth = false,
                labelMaxLines = 2,
            )
        }
        val showDefaultChoice = result is ProviderProbeResult.Replied && savedNew && canChooseDefault
        ProviderActionVisibility(showDefaultChoice) {
            MuseCapsuleButton(
                text = stringResource(R.string.provider_edit_choose_default),
                onClick = onChooseDefault,
                enabled = showDefaultChoice && !busy,
                variant = IosCapsuleButtonVariant.Secondary,
                fillWidth = false,
                labelMaxLines = 2,
            )
        }
        if (hasTestTarget || (canList && failure == null)) {
            MuseCapsuleButton(
                text = stringResource(
                    if (hasTestTarget) R.string.provider_edit_test_model else R.string.provider_edit_discover_models,
                ),
                onClick = onFindTestModel,
                enabled = canStart && enabled && !busy && !needsSave,
                loading = setup.action == ProviderSetupAction.TEST || setup.action == ProviderSetupAction.DISCOVER,
                variant = if (savedNew && result == null) IosCapsuleButtonVariant.Primary else IosCapsuleButtonVariant.Secondary,
                fillWidth = false,
                labelMaxLines = 2,
            )
        }
    }
}

@Composable
private fun ProviderActionVisibility(visible: Boolean, content: @Composable () -> Unit) {
    val reducedMotion = MuseMotion.isReducedMotion()
    AnimatedVisibility(
        visible = visible,
        enter = if (reducedMotion) MuseMotion.fadeEnter(MuseAnimation.FAST_MS) else
            MuseMotion.expandFadeEnter(MuseAnimation.FAST_NORMAL_MS),
        exit = if (reducedMotion) MuseMotion.fadeExit(MuseAnimation.FAST_MS) else
            MuseMotion.expandFadeExit(MuseAnimation.FAST_MS),
    ) { content() }
}

@Composable
private fun ProviderFeedback(message: String?, color: Color) {
    val reducedMotion = MuseMotion.isReducedMotion()
    AnimatedContent(
        targetState = message,
        transitionSpec = {
            val enter = if (reducedMotion) MuseMotion.fadeEnter(MuseAnimation.FAST_MS) else
                MuseMotion.expandFadeEnter(MuseAnimation.FAST_NORMAL_MS)
            val exit = if (reducedMotion) MuseMotion.fadeExit(MuseAnimation.FAST_MS) else
                MuseMotion.expandFadeExit(MuseAnimation.FAST_MS)
            (enter togetherWith exit).using(null)
        },
        label = "provider_feedback",
    ) { displayed ->
        if (displayed != null) {
            Text(
                text = displayed,
                style = MaterialTheme.typography.bodyMedium,
                color = color,
                modifier = Modifier.padding(bottom = MuseSpacing.xs).semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}
