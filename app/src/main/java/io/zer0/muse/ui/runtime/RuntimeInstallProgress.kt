package io.zer0.muse.ui.runtime

import android.text.format.Formatter
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.zer0.muse.R
import io.zer0.muse.runtime.RuntimeInstaller
import io.zer0.muse.ui.common.state.MuseIndeterminateProgressBar
import io.zer0.muse.ui.common.state.MuseProgressBar
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseMotion
import java.text.NumberFormat

@Composable
internal fun RuntimeInstallProgress(progress: RuntimeInstaller.Progress?, showRoute: Boolean = false) {
    val label = when (progress) {
        null -> R.string.runtime_stage_preparing
        is RuntimeInstaller.Progress.Downloading -> R.string.runtime_stage_downloading
        RuntimeInstaller.Progress.Verifying -> R.string.runtime_stage_verifying
        is RuntimeInstaller.Progress.Extracting -> R.string.runtime_stage_extracting
        RuntimeInstaller.Progress.SelfCheck -> R.string.runtime_stage_self_check
        RuntimeInstaller.Progress.Done -> R.string.resource_state_ready
    }
    ResourceActivityStage(label)
    if (progress is RuntimeInstaller.Progress.Downloading && progress.total > 0) {
        val fraction = (progress.downloaded.toDouble() / progress.total).coerceIn(0.0, 1.0)
        val locale = LocalConfiguration.current.locales[0]
        val percent = remember(locale) { NumberFormat.getPercentInstance(locale) }
        MuseProgressBar(fraction.toFloat(), Modifier.fillMaxWidth())
        Text(
            percent.format(fraction),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (showRoute && progress.speedBytesPerSecond > 0) {
            Text(
                stringResource(
                    R.string.resource_source_speed,
                    progress.sourceIndex + 1,
                    Formatter.formatShortFileSize(LocalContext.current, progress.speedBytesPerSecond),
                ),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    } else if (progress != RuntimeInstaller.Progress.Done) {
        MuseIndeterminateProgressBar()
    }
}

@Composable
internal fun ResourceActivityStage(label: Int) {
    val reduced = MuseMotion.isReducedMotion()
    AnimatedContent(
        targetState = label,
        transitionSpec = {
            if (reduced) {
                EnterTransition.None togetherWith ExitTransition.None
            } else {
                MuseMotion.fadeEnter(MuseAnimation.FAST_MS) togetherWith MuseMotion.fadeExit(MuseAnimation.FAST_MS)
            }
        },
        label = "resource stage",
    ) { stage ->
        Text(
            stringResource(stage),
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
