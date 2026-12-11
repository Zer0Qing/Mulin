package io.zer0.muse.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.screen.DrawerFloatingCircleButton
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.titleSmallStrong

@Composable
internal fun ConversationTitleBar(
    onBack: (() -> Unit)?,
    menuOpen: Boolean,
    onOpenMenu: () -> Unit,
    titleModifier: Modifier = Modifier,
    trailingAction: (@Composable () -> Unit)? = null,
    title: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        if (onBack != null) {
            DrawerFloatingCircleButton(MuseIcons.arrowLeft, stringResource(R.string.action_back), onBack)
        } else {
            Spacer(Modifier.width(MuseIconSizes.touchTarget))
        }
        Box(
            modifier = Modifier.weight(1f).heightIn(min = MuseIconSizes.touchTarget).then(titleModifier),
            contentAlignment = Alignment.Center,
        ) {
            title()
        }
        trailingAction?.invoke()
        DrawerFloatingCircleButton(
            icon = MuseIcons.moreHorizontal,
            contentDescription = stringResource(R.string.chat_top_menu_cd),
            onClick = onOpenMenu,
            active = menuOpen,
        )
    }
}

@Composable
internal fun ConversationTitleText(title: String, modifier: Modifier = Modifier) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmallStrong,
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 2,
        textAlign = TextAlign.Center,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}
