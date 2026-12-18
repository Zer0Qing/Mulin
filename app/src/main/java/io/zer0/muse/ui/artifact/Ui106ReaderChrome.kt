package io.zer0.muse.ui.artifact

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import io.zer0.muse.R
import io.zer0.muse.ui.common.MuseFloatingActionItem
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBarMenu
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors

@Composable
internal fun Ui106ReaderHeader(
    title: String,
    subtitle: String?,
    options: List<MuseFloatingActionItem>,
    onDismiss: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = MuseSpacing.xs),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MuseTactileButton(
            icon = MuseIcons.arrowLeft,
            onClick = onDismiss,
            contentDescription = stringResource(R.string.action_back),
        )
        Column(
            modifier = Modifier.weight(1f).padding(vertical = MuseSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (options.isNotEmpty()) {
            MuseTopBarMenu(items = options, contentDescription = stringResource(R.string.action_more))
        }
    }
}

@Composable
internal fun Ui106ReaderProgress(scroll: ScrollState) {
    val progress by remember(scroll) {
        derivedStateOf {
            val max = scroll.maxValue
            if (max in 1 until Int.MAX_VALUE) (scroll.value.toFloat() / max).coerceIn(0f, 1f) else null
        }
    }
    val fraction = progress
    if (fraction != null) {
        Box(
            Modifier.fillMaxWidth().height(MuseSpacing.xxs)
                .background(MaterialTheme.colorScheme.surfaceContainer)
                .semantics { progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f) },
        ) {
            Box(
                Modifier.fillMaxWidth(fraction).height(MuseSpacing.xxs)
                    .background(MaterialTheme.accentColors.accent),
            )
        }
    } else {
        MuseDivider(startIndent = Dp.Hairline)
    }
}

@Composable
internal fun Ui106ReaderFooter(
    onSave: (() -> Unit)?,
    onCopy: (() -> Unit)?,
    onOpenSession: (() -> Unit)?,
    onOpenSource: (() -> Unit)?,
    openSourceEnabled: Boolean,
    copyEnabled: Boolean,
) {
    if (onSave == null && onCopy == null && onOpenSession == null && onOpenSource == null) {
        Box(Modifier.navigationBarsPadding())
        return
    }
    MuseDivider(startIndent = Dp.Hairline)
    val actionScroll = if (onOpenSource == null) Modifier.horizontalScroll(rememberScrollState()) else Modifier
    Row(
        modifier = Modifier.fillMaxWidth().navigationBarsPadding().then(actionScroll)
            .padding(horizontal = MuseSpacing.sm),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val actionModifier = if (onOpenSource == null) Modifier else Modifier.weight(1f)
        onSave?.let {
            Ui106ReaderAction(MuseIcons.deviceFloppy, stringResource(R.string.artifact_save_file), it, actionModifier)
        }
        onCopy?.let {
            Ui106ReaderAction(MuseIcons.copy, stringResource(R.string.common_copy), it, actionModifier, enabled = copyEnabled)
        }
        onOpenSession?.let {
            Ui106ReaderAction(MuseIcons.messages, stringResource(R.string.artifact_jump_to_chat), it, actionModifier)
        }
        onOpenSource?.let {
            Ui106ReaderAction(
                MuseIcons.messages,
                stringResource(R.string.quote_open_source),
                it,
                actionModifier.semantics { role = Role.Button },
                enabled = openSourceEnabled,
            )
        }
    }
}

@Composable
private fun Ui106ReaderAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier,
    enabled: Boolean = true,
) {
    val disabledStyle = if (enabled) Modifier else Modifier
        .alpha(MuseAlpha.disabled)
        .semantics(mergeDescendants = true) { disabled() }
    MuseSurface(
        onClick = onClick.takeIf { enabled },
        shape = MuseShapes.small,
        modifier = modifier.widthIn(max = MusePaddings.compactSelectorMaxWidth).then(disabledStyle),
    ) {
        Row(
            modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget)
                .padding(horizontal = MuseSpacing.sm, vertical = MuseSpacing.xs),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(MuseIconSizes.iconMedium))
            Text(label, style = MaterialTheme.typography.labelLarge)
        }
    }
}
