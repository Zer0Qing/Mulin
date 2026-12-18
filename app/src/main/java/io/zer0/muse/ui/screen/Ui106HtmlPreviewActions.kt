package io.zer0.muse.ui.screen

import androidx.annotation.StringRes
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.zer0.muse.ui.common.surface.MuseListItem

@Composable
internal fun Ui106PreviewAction(@StringRes label: Int, onClick: () -> Unit) {
    MuseListItem(
        onClick = onClick,
        headlineContent = { Text(stringResource(label)) },
    )
}
