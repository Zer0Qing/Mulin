package io.zer0.muse.ui.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.data.provider.ProviderStreamProbeResult
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseButtonSize

@Composable
internal fun ProviderStreamProbeControl(running: Boolean, enabled: Boolean, outcome: ProviderStreamProbeResult?, onAction: () -> Unit) {
    MuseCapsuleButton(
        text = stringResource(if (running) R.string.common_cancel else R.string.provider_edit_stream_probe),
        variant = IosCapsuleButtonVariant.Text,
        fillWidth = false,
        enabled = running || enabled,
        labelMaxLines = 3,
        size = MuseButtonSize.Compact,
        onClick = onAction,
    )
    val message = when {
        running -> stringResource(R.string.ui106_provider_stream_running)
        else -> when (outcome) {
            ProviderStreamProbeResult.Verified -> stringResource(R.string.provider_edit_stream_probe_verified)
            ProviderStreamProbeResult.Unconfirmed -> stringResource(R.string.provider_edit_stream_probe_unconfirmed)
            is ProviderStreamProbeResult.Failed -> stringResource(
                R.string.provider_edit_stream_probe_failed,
                stringResource(outcome.reason.messageRes()),
            )
            null -> null
        }
    }
    val feedback = rememberSettingsFeedback(running to outcome.takeUnless { running })
    if (message != null) {
        val color = if (!running && outcome is ProviderStreamProbeResult.Failed) {
            MaterialTheme.colorScheme.error
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        }
        Ui106ProviderReadout(
            message = message,
            icon = if (!running && outcome == ProviderStreamProbeResult.Verified) MuseIcons.check else MuseIcons.activity,
            modifier = Modifier.settingsFeedback(feedback, color),
            color = color,
        )
    }
}
