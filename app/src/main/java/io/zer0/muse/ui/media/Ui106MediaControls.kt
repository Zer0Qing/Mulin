package io.zer0.muse.ui.media

import android.text.format.DateUtils
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import coil.compose.AsyncImage
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.MuseChoiceRow
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import java.io.File

@Composable
internal fun Ui106MediaSectionHeading(title: String) {
    Text(
        text = title,
        modifier = Modifier.padding(vertical = MuseSpacing.xs).semantics { heading() },
        style = MaterialTheme.typography.titleSmall,
    )
}

@Composable
internal fun Ui106MediaParametersRow(expanded: Boolean, summary: List<String>, onToggle: () -> Unit) {
    MuseChoiceRow(
        title = stringResource(if (expanded) R.string.media_studio_hide_parameters else R.string.media_studio_show_parameters),
        modifier = Modifier.fillMaxWidth(),
        supportingText = summary.filter(String::isNotBlank).joinToString(" · "),
        trailingIcon = if (expanded) MuseIcons.chevronUp else MuseIcons.chevronDown,
        onClick = onToggle,
    )
}

@Composable
internal fun Ui106StudioParameters(expanded: Boolean, content: @Composable (Boolean) -> Unit) {
    val reducedMotion = MuseMotion.isReducedMotion()
    val sizeMotion = MuseMotion.tween<androidx.compose.ui.unit.IntSize>(MuseAnimation.NORMAL_MS)
    AnimatedVisibility(
        visible = expanded,
        enter = if (reducedMotion) EnterTransition.None else {
            expandVertically(sizeMotion, expandFrom = Alignment.Top) + MuseMotion.fadeEnter(MuseAnimation.FAST_MS)
        },
        exit = if (reducedMotion) ExitTransition.None else {
            shrinkVertically(sizeMotion, shrinkTowards = Alignment.Top) + MuseMotion.fadeExit(MuseAnimation.FAST_MS)
        },
    ) {
        // Keep the outgoing pixels while removing actions and accessibility targets.
        Box(if (expanded) Modifier else Modifier.clearAndSetSemantics { hideFromAccessibility() }) {
            content(expanded)
        }
    }
}

@Composable
internal fun Ui106MediaThumbnail(path: String?, isVideo: Boolean, durationMs: Long, enabled: Boolean) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        if (path != null) {
            AsyncImage(
                model = File(path),
                contentDescription = stringResource(R.string.media_studio_preview_cd),
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                imageVector = if (isVideo) MuseIcons.video else MuseIcons.image,
                contentDescription = stringResource(R.string.media_studio_preview_cd),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(MuseIconSizes.iconLarge),
            )
        }
        if (isVideo && enabled) {
            Surface(
                modifier = Modifier.align(Alignment.BottomEnd).padding(MuseSpacing.xs),
                color = MaterialTheme.colorScheme.surface,
                shape = MuseShapes.small,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = MuseSpacing.sm, vertical = MuseSpacing.xs),
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        MuseIcons.play,
                        contentDescription = stringResource(R.string.chat_video_play_cd),
                        modifier = Modifier.size(MuseIconSizes.iconSmall),
                    )
                    if (durationMs > 0) {
                        Text(DateUtils.formatElapsedTime(durationMs / 1_000), style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

@Composable
internal fun Ui106MediaOption(title: String, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    MuseChoiceRow(
        title = title,
        selected = selected,
        enabled = enabled,
        singleLine = LocalDensity.current.fontScale < 1.3f,
        onClick = onClick,
    )
}
