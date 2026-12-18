package io.zer0.muse.ui.startup

import android.content.ClipData
import android.content.ClipboardManager
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteFullException
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.session.MigrationPhase
import io.zer0.muse.data.session.MigrationProgress
import io.zer0.muse.data.session.MigrationProgressBus
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.state.MuseIndeterminateProgressBar
import io.zer0.muse.ui.common.state.MuseProgressBar
import io.zer0.muse.ui.theme.MuseDialogSizes
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.readableTextColor
import kotlin.math.roundToInt

@StringRes
internal fun migrationFailureHint(error: Exception): Int {
    val causes = generateSequence<Throwable>(error) { cause -> cause.cause?.takeUnless { it === cause } }.take(8).toList()
    return when {
        causes.any { it is SQLiteFullException } -> R.string.error_storage_db_full
        causes.any { it is SQLiteDiskIOException || it is SQLiteDatabaseCorruptException } -> R.string.error_storage_io_error
        else -> R.string.migration_failure_open
    }
}

@Composable
fun MigrationProgressOverlay(onRetry: (() -> Unit)?, @StringRes failureHint: Int? = null, retrying: Boolean = false) {
    val progress by MigrationProgressBus.progress.collectAsStateWithLifecycle()
    val showFailure = failureHint != null || (!retrying && progress.phase == MigrationPhase.FAILED)
    val upgrading = progress.phase == MigrationPhase.RUNNING
    val colors = MaterialTheme.colorScheme
    Surface(modifier = Modifier.fillMaxSize(), color = colors.background) {
        Box(
            modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(MuseSpacing.xxl),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier.widthIn(max = MuseDialogSizes.maxWidth).fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (showFailure) {
                    MigrationFailure(progress, failureHint, onRetry)
                } else {
                    Text(
                        stringResource(if (upgrading) R.string.migration_title else R.string.migration_opening),
                        style = MaterialTheme.typography.titleLarge,
                        textAlign = TextAlign.Center,
                    )
                    if (upgrading && progress.totalSteps > 0) {
                        val fraction = (progress.completedSteps.toFloat() / progress.totalSteps).coerceIn(0f, 1f)
                        Text(
                            stringResource(
                                R.string.migration_progress_detail,
                                (progress.completedSteps + 1).coerceAtMost(progress.totalSteps),
                                progress.totalSteps,
                                (fraction * 100).roundToInt(),
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        MuseProgressBar(progress = fraction)
                    } else {
                        MuseIndeterminateProgressBar()
                    }
                }
            }
        }
    }
}

@Composable
private fun MigrationFailure(progress: MigrationProgress, @StringRes failureHint: Int?, onRetry: (() -> Unit)?) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val title = stringResource(R.string.migration_failure_title)
    val reason = when {
        failureHint != null && failureHint != R.string.migration_failure_open -> stringResource(failureHint)
        progress.phase == MigrationPhase.FAILED && progress.currentToVersion > 0 ->
            stringResource(R.string.migration_failure_step, progress.currentFromVersion, progress.currentToVersion)
        else -> stringResource(R.string.migration_failure_open)
    }
    val diagnostic = buildString {
        appendLine(title)
        append(reason)
        if (progress.currentToVersion > 0) {
            append("\n${progress.currentFromVersion} → ${progress.currentToVersion}")
            append("\n${progress.completedSteps}/${progress.totalSteps}")
        }
    }
    val copyLabel = stringResource(R.string.migration_copy_diagnostics)
    Surface(
        shape = MuseShapes.large,
        color = colors.errorContainer,
        contentColor = readableTextColor(colors.onErrorContainer, colors.errorContainer),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(MuseSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            Text(reason, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
        }
    }
    onRetry?.let { MuseCapsuleButton(text = stringResource(R.string.common_retry), onClick = it) }
    MuseCapsuleButton(
        text = copyLabel,
        variant = IosCapsuleButtonVariant.Secondary,
        onClick = {
            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(
                ClipData.newPlainText(copyLabel, diagnostic),
            )
        },
    )
}
