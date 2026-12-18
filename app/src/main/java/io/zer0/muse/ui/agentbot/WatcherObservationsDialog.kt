package io.zer0.muse.ui.agentbot

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentWatcherEngine
import io.zer0.muse.data.agentbot.AgentWatcherEntity
import io.zer0.muse.data.agentbot.GitHubPullRequestWatcher
import io.zer0.muse.data.agentbot.WatcherObservation
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseSpacing
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import org.koin.compose.koinInject

private sealed interface ObservationFeed {
    data object Loading : ObservationFeed
    data object Failed : ObservationFeed
    data class Ready(val rows: List<WatcherObservation>) : ObservationFeed
}

@Composable
internal fun WatcherObservationsDialog(watcher: AgentWatcherEntity, onClose: () -> Unit) {
    val engine = koinInject<AgentWatcherEngine>()
    var retry by remember { mutableIntStateOf(0) }
    val feed = remember(engine, watcher.watcherId, watcher.createdAt, watcher.botId, watcher.originSessionId, retry) {
        engine.observeHistory(watcher)
            .map<List<WatcherObservation>, ObservationFeed> { ObservationFeed.Ready(it) }
            .catch { error ->
                Logger.w("WatcherObservations", "Could not read observations", error)
                emit(ObservationFeed.Failed)
            }
    }
    val observations by feed.collectAsStateWithLifecycle(initialValue = ObservationFeed.Loading)
    val revision by ProcessWriteGate.restoreChanges.collectAsStateWithLifecycle()
    val initialRevision = remember { revision }
    LaunchedEffect(revision) { if (revision != initialRevision) onClose() }
    if (revision != initialRevision || ProcessWriteGate.restoring) return
    MuseDialog(
        title = stringResource(R.string.ui107_bot_observations),
        onDismissRequest = onClose,
        dismissText = stringResource(R.string.common_close),
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.md)) {
                Text(watcher.title, style = MaterialTheme.typography.titleSmall)
                when (val state = observations) {
                    ObservationFeed.Loading -> MuseSpinner()
                    ObservationFeed.Failed -> {
                        Text(stringResource(R.string.common_load_failed))
                        MuseTextAction(text = stringResource(R.string.common_retry), onClick = { retry++ })
                    }
                    is ObservationFeed.Ready -> {
                        if (state.rows.isEmpty()) Text(stringResource(R.string.ui107_bot_no_observations))
                        state.rows.forEach { ObservationEntry(it, watcher.scriptKind) }
                    }
                }
            }
        },
    )
}

@Composable
private fun ObservationEntry(observation: WatcherObservation, scriptKind: String) {
    val date = MuseDateFormats.dateTimeShort().format(Date(observation.checkedAt))
    val label = when (observation.status) {
        WatcherObservation.Status.BASELINE -> R.string.ui107_bot_observation_baseline
        WatcherObservation.Status.UNCHANGED -> R.string.ui107_bot_observation_unchanged
        WatcherObservation.Status.CHANGED -> R.string.ui107_bot_observation_changed
        WatcherObservation.Status.FAILED -> R.string.ui107_bot_observation_failed
    }
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
        Text(stringResource(label), style = MaterialTheme.typography.titleSmall)
        Text(date, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (observation.reading.isNotBlank()) {
            val reading = if (scriptKind == GitHubPullRequestWatcher.KIND) {
                GitHubPullRequestWatcher.describeSnapshot(observation.reading, Locale.getDefault().language)
            } else {
                observation.reading
            }
            SelectionContainer { Text(reading, style = MaterialTheme.typography.bodyMedium) }
        }
    }
}
