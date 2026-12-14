package io.zer0.muse.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBarIconButton
import io.zer0.muse.ui.screen.DrawerFloatingCircleButton
import io.zer0.muse.ui.theme.LightSurface
import io.zer0.muse.ui.theme.LocalIsDarkTheme
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.pill
import io.zer0.muse.ui.theme.titleSmallStrong

@Composable
internal fun ConversationTitleBar(
    onBack: (() -> Unit)?,
    menuOpen: Boolean,
    onOpenMenu: () -> Unit,
    titleModifier: Modifier = Modifier,
    trailingAction: (@Composable () -> Unit)? = null,
    museClassic: Boolean = false,
    title: @Composable () -> Unit,
) {
    val band = if (museClassic) Modifier.background(museClassicHeaderColor()) else Modifier
    val titleIsland = if (museClassic) {
        Modifier.clip(MuseShapes.pill).background(MaterialTheme.colorScheme.surfaceVariant)
    } else {
        Modifier
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(band)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        if (onBack == null) {
            Spacer(Modifier.width(MuseIconSizes.touchTarget))
        } else if (museClassic) {
            MuseTopBarIconButton(MuseIcons.arrowLeft, stringResource(R.string.action_back), onBack)
        } else {
            DrawerFloatingCircleButton(MuseIcons.arrowLeft, stringResource(R.string.action_back), onBack)
        }
        Box(
            modifier = Modifier.weight(1f).heightIn(min = MuseIconSizes.touchTarget)
                .then(titleIsland).then(titleModifier),
            contentAlignment = Alignment.Center,
        ) {
            title()
        }
        trailingAction?.invoke()
        if (museClassic) {
            MuseTopBarIconButton(
                icon = MuseIcons.moreVertical,
                contentDescription = stringResource(R.string.chat_top_menu_cd),
                onClick = onOpenMenu,
                tint = if (menuOpen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            )
        } else {
            DrawerFloatingCircleButton(
                icon = MuseIcons.moreHorizontal,
                contentDescription = stringResource(R.string.chat_top_menu_cd),
                onClick = onOpenMenu,
                active = menuOpen,
            )
        }
    }
}

@Composable
internal fun museClassicHeaderColor() = if (LocalIsDarkTheme.current) MaterialTheme.colorScheme.surface.copy(alpha = 1f) else LightSurface

@Composable
internal fun MuseClassicConversationTitle(
    title: String,
    duration: String?,
    subtitle: String? = null,
    subtitleModifier: Modifier = Modifier,
) {
    Column(
        modifier = Modifier.padding(horizontal = MuseSpacing.sm, vertical = MuseSpacing.xs),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ConversationTitleText(title)
        if (subtitle != null) MuseClassicTitleDetail(subtitle, subtitleModifier)
        if (duration != null) MuseClassicTitleDetail(duration)
    }
}

@Composable
private fun MuseClassicTitleDetail(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        textAlign = TextAlign.Center,
        overflow = TextOverflow.Ellipsis,
    )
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
