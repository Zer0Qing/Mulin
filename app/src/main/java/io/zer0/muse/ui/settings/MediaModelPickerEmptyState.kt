package io.zer0.muse.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.icons.MuseIcons

@Composable
internal fun MediaModelPickerEmptyState(
    @StringRes message: Int,
    onConfigureProviders: (() -> Unit)?,
    onDismiss: () -> Unit,
    enabled: Boolean,
) {
    Column {
        Text(
            text = stringResource(message),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (onConfigureProviders != null) {
            MuseCapsuleButton(
                text = stringResource(R.string.settings_media_gen_configure_providers),
                onClick = {
                    onDismiss()
                    onConfigureProviders()
                },
                enabled = enabled,
                variant = IosCapsuleButtonVariant.Text,
                fillWidth = false,
                leadingIcon = MuseIcons.server,
                labelMaxLines = 3,
            )
        }
    }
}
