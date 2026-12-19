package io.zer0.muse.ui.runtime

import android.text.format.Formatter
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
import io.zer0.muse.ui.settings.SettingsDownloadProgress
import io.zer0.muse.ui.settings.rememberSettingsFeedback
import io.zer0.muse.ui.settings.settingsFeedback
import java.text.NumberFormat
import io.zer0.muse.data.primaryLocale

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
        val locale = LocalConfiguration.current.primaryLocale()
        val percent = remember(locale) { NumberFormat.getPercentInstance(locale) }
        SettingsDownloadProgress(fraction.toFloat(), Modifier.fillMaxWidth())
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
        SettingsDownloadProgress(progress = null)
    }
}

@Composable
internal fun ResourceActivityStage(label: Int) {
    val feedback = rememberSettingsFeedback(label)
    Text(
        stringResource(label),
        modifier = Modifier.settingsFeedback(feedback, MaterialTheme.colorScheme.primary)
            .semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurface,
    )
}
