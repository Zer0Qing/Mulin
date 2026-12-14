package io.zer0.muse.ui.agentbot

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing

@Composable
internal fun Ui106BotDeskSurface(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MuseShapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant),
        content = content,
    )
}

@Composable
internal fun Ui106BotDeskDisclosure(
    title: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    onOpenCollapsedTask: (() -> Unit)? = null,
    animateExpansion: Boolean = false,
    content: @Composable () -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Ui106BotDeskRow(
                title, detail.takeUnless { expanded },
                modifier = Modifier.weight(1f),
                expanded = expanded,
                onClick = { expanded = !expanded },
            )
            if (!expanded && onOpenCollapsedTask != null) {
                MuseTactileButton(
                    icon = MuseIcons.clipboard,
                    contentDescription = stringResource(R.string.agent_task_open_details_action),
                    onClick = onOpenCollapsedTask,
                )
            }
        }
        if (animateExpansion && !MuseMotion.isReducedMotion()) {
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(MuseMotion.tween(MuseAnimation.NORMAL_MS), expandFrom = Alignment.Top) +
                    fadeIn(MuseMotion.tween(MuseAnimation.FAST_NORMAL_MS)),
                // Dispose the log editor and its actions as soon as the user collapses the record.
                exit = ExitTransition.None,
            ) {
                if (expanded) Column { content() }
            }
        } else if (expanded) {
            content()
        }
    }
}

@Composable
internal fun Ui106BotDeskRow(
    title: String,
    detail: String? = null,
    modifier: Modifier = Modifier,
    expanded: Boolean? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val expansionState = if (expanded == null) null else {
        stringResource(if (expanded) R.string.bot_details_expanded else R.string.bot_details_collapsed)
    }
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget)
            .clip(MuseShapes.large)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { expansionState?.let { stateDescription = it } }
            .padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.sm),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
            if (!detail.isNullOrBlank()) {
                Text(detail, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                    maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
        if (enabled) {
            Icon(
                imageVector = when (expanded) {
                    null -> MuseIcons.chevronRight
                    true -> MuseIcons.chevronUp
                    false -> MuseIcons.chevronDown
                },
                contentDescription = null,
                modifier = Modifier.size(MuseIconSizes.iconSmall),
                tint = colors.onSurfaceVariant,
            )
        }
    }
}
