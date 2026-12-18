package io.zer0.muse.ui.channel

import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.titleSmallStrong

@Composable
internal fun Ui106ChannelsHeading(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier.semantics { heading() },
        style = MaterialTheme.typography.titleSmallStrong,
        color = MaterialTheme.colorScheme.onSurface,
    )
}

@Composable
internal fun ChannelUnreadLabel() {
    Text(
        text = stringResource(R.string.ui107_channels_unread),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurface,
    )
}

@Composable
internal fun Ui106ChannelsAction(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    destructive: Boolean = false,
) {
    MuseCapsuleButton(
        text = text,
        onClick = onClick,
        enabled = enabled,
        destructive = destructive,
        fillWidth = false,
        variant = IosCapsuleButtonVariant.Text,
        labelMaxLines = 3,
        modifier = Modifier.sizeIn(minWidth = MuseIconSizes.touchTarget, minHeight = MuseIconSizes.touchTarget),
    )
}
