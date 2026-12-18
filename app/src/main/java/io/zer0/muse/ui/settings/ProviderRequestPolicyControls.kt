package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.zer0.ai.core.ProviderRequestPolicy
import io.zer0.muse.R
import io.zer0.muse.ui.common.settings.SettingsSliderRow
import io.zer0.muse.ui.common.surface.CardGroupScope
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.theme.MusePaddings
import kotlin.math.roundToInt

private const val AUTOMATIC_RETRIES = -1

@Composable
internal fun CardGroupScope.providerRequestPolicyItems(
    policy: ProviderRequestPolicy,
    onChange: (ProviderRequestPolicy) -> Unit,
) {
    val timeout = policy.timeoutSeconds
    switchItem(
        key = "provider_request_custom_timeout",
        title = stringResource(R.string.ui107_provider_custom_timeout),
        checked = timeout != null,
        onCheckedChange = { enabled ->
            onChange(policy.copy(timeoutSeconds = ProviderRequestPolicy.DEFAULT_CUSTOM_TIMEOUT_SECONDS.takeIf { enabled }))
        },
        titleMaxLines = 2,
    )
    if (timeout != null) {
        content(key = "provider_request_timeout") {
            SettingsSliderRow(
                title = stringResource(R.string.ui107_provider_timeout),
                value = timeout.toFloat(),
                valueRange = ProviderRequestPolicy.MIN_TIMEOUT_SECONDS.toFloat()..ProviderRequestPolicy.MAX_TIMEOUT_SECONDS.toFloat(),
                steps = (ProviderRequestPolicy.MAX_TIMEOUT_SECONDS - ProviderRequestPolicy.MIN_TIMEOUT_SECONDS) / 5 - 1,
                valueText = stringResource(R.string.ui107_provider_seconds, timeout),
                onValueChange = { onChange(policy.copy(timeoutSeconds = it.roundToInt())) },
            )
        }
    }
    val retries = policy.retryCount
    content(key = "provider_request_retries") {
        SettingsSliderRow(
            title = stringResource(R.string.ui107_provider_retries),
            value = (retries ?: AUTOMATIC_RETRIES).toFloat(),
            valueRange = AUTOMATIC_RETRIES.toFloat()..ProviderRequestPolicy.MAX_RETRIES.toFloat(),
            steps = ProviderRequestPolicy.MAX_RETRIES,
            valueText = if (retries == null) stringResource(R.string.ui107_provider_automatic) else retries.toString(),
            onValueChange = { value -> onChange(policy.copy(retryCount = value.roundToInt().takeIf { it >= 0 })) },
            onValueInput = null,
        )
    }
    if (retries != null && retries > 0) {
        content(key = "provider_request_backoff") {
            SettingsSliderRow(
                title = stringResource(R.string.ui107_provider_retry_interval),
                value = policy.initialRetryDelaySeconds.toFloat(),
                valueRange = 1f..ProviderRequestPolicy.MAX_INITIAL_RETRY_DELAY_SECONDS.toFloat(),
                steps = ProviderRequestPolicy.MAX_INITIAL_RETRY_DELAY_SECONDS - 2,
                valueText = stringResource(R.string.ui107_provider_seconds, policy.initialRetryDelaySeconds),
                onValueChange = { onChange(policy.copy(initialRetryDelaySeconds = it.roundToInt())) },
            )
        }
    }
    switchItem(
        key = "provider_request_stream_replies",
        title = stringResource(R.string.ui107_provider_stream_replies),
        checked = policy.streamReplies,
        onCheckedChange = { onChange(policy.copy(streamReplies = it)) },
        titleMaxLines = 2,
    )
    content(key = "provider_request_scope") {
        Text(
            text = stringResource(R.string.ui107_provider_request_scope),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(MusePaddings.cardInner),
        )
    }
}
