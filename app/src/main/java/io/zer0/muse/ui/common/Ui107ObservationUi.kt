package io.zer0.muse.ui.common

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.BriefingConversations
import io.zer0.muse.data.DailyBriefingRecord
import io.zer0.muse.data.Ui107ObservationReading
import io.zer0.muse.data.Ui107ObservationStore
import io.zer0.muse.data.Ui107ObservationVisibility
import io.zer0.muse.data.ui107ObservationKey
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MusePropertyOptions
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import io.zer0.muse.data.primaryLocale

private sealed interface ObservationState {
    data object Loading : ObservationState
    data object Failed : ObservationState
    data class Ready(val reading: Ui107ObservationReading?) : ObservationState
}

@Composable
internal fun Ui107ObservationAction(entry: DailyBriefingRecord, onOpen: () -> Unit) {
    val state = rememberObservationState(entry)
    val reading = (state as? ObservationState.Ready)?.reading
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        reading?.let { ObservationReading(it) }
        MuseCapsuleButton(
            text = stringResource(if (reading == null) R.string.ui107_observation_fill else R.string.ui107_observation_view),
            onClick = onOpen,
            variant = IosCapsuleButtonVariant.Secondary,
            size = MuseButtonSize.Medium,
            modifier = Modifier.fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget),
            labelMaxLines = 2,
        )
    }
}

@Composable
internal fun Ui107ObservationDialog(
    entry: DailyBriefingRecord,
    conversations: BriefingConversations,
    onDismiss: () -> Unit,
) {
    val live = rememberBriefingContent(entry, conversations, includeImage = false)
    val ready = live as? BriefingConversations.Content.Available
    if (ready?.canRecordObservation == true) {
        val state = rememberObservationState(entry)
        if (state is ObservationState.Ready) {
            ObservationForm(entry, state.reading, conversations, onDismiss)
            return
        }
        ObservationStatus(onDismiss, state == ObservationState.Loading, R.string.ui107_observation_error)
        return
    }
    ObservationStatus(onDismiss, live == null, R.string.ux91_daily_source_unavailable)
}

@Composable
private fun ObservationStatus(onDismiss: () -> Unit, loading: Boolean, @StringRes message: Int) {
    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.ui107_observation_title),
        dismissText = stringResource(R.string.common_close),
        content = {
            if (loading) {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(vertical = MuseSpacing.md),
                    contentAlignment = Alignment.Center,
                ) {
                    MuseSpinner()
                }
            } else {
                Text(
                    stringResource(message),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    )
}

@Composable
private fun rememberObservationState(entry: DailyBriefingRecord): ObservationState {
    val recordKey = entry.ui107ObservationKey() ?: return ObservationState.Failed
    val context = LocalContext.current
    val states = remember(context, recordKey) {
        Ui107ObservationStore.get(context).observe(recordKey)
            .map<Ui107ObservationReading?, ObservationState> { ObservationState.Ready(it) }
            .catch {
                Logger.w("DailyObservation", "Could not load local observations")
                emit(ObservationState.Failed)
            }
    }
    val state by states.collectAsStateWithLifecycle(initialValue = ObservationState.Loading)
    return state
}

@Composable
private fun ObservationForm(
    entry: DailyBriefingRecord,
    reading: Ui107ObservationReading?,
    conversations: BriefingConversations,
    onDismiss: () -> Unit,
) {
    val recordKey = entry.ui107ObservationKey() ?: return
    val context = LocalContext.current
    val coroutine = rememberCoroutineScope()
    var search by remember(recordKey, reading) { mutableStateOf(reading?.search) }
    var profile by remember(recordKey, reading) { mutableStateOf(reading?.profile) }
    var saving by remember(recordKey) { mutableStateOf(false) }
    var failed by remember(recordKey) { mutableStateOf(false) }
    MuseDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = stringResource(R.string.ui107_observation_title),
        confirmText = stringResource(R.string.ui107_observation_save),
        confirmEnabled = search != null && profile != null && !saving,
        onConfirm = confirm@{
            if (saving) return@confirm
            val searchSelection = search ?: return@confirm
            val profileSelection = profile ?: return@confirm
            val generation = ProcessWriteGate.generation
            saving = true
            failed = false
            coroutine.launch {
                try {
                    val saved = Ui107ObservationStore.get(context).save(
                        recordKey, reading, searchSelection, profileSelection, generation,
                    ) { conversations.canRecordUi107Observation(entry) }
                    if (saved && conversations.canRecordUi107Observation(entry) &&
                        ProcessWriteGate.generation == generation
                    ) onDismiss() else failed = true
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Logger.w("DailyObservation", "Could not save the local observation")
                    failed = true
                } finally {
                    saving = false
                }
            }
        },
        content = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
            ) {
                Text(
                    stringResource(R.string.ui107_observation_scope),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                reading?.let { ObservationReading(it) }
                ObservationChoices(R.string.ui107_observation_search, search, !saving) { search = it }
                ObservationChoices(R.string.ui107_observation_profile, profile, !saving) { profile = it }
                if (saving) {
                    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        MuseSpinner(size = MuseIconSizes.iconSmall)
                    }
                }
                if (failed) {
                    Text(
                        stringResource(R.string.ui107_observation_error),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
        },
    )
}

@Composable
private fun ObservationReading(reading: Ui107ObservationReading) {
    val colors = MaterialTheme.colorScheme
    val locale = LocalConfiguration.current.primaryLocale()
    val time = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, locale)
        .format(Date(reading.timeMillis))
    MuseSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = MuseShapes.small,
        color = colors.surfaceContainer,
        border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
    ) {
        Text(
            stringResource(
                R.string.ui107_observation_reading,
                time,
                stringResource(reading.search.label),
                stringResource(reading.profile.label),
            ),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
            modifier = Modifier.padding(MuseSpacing.md),
        )
    }
}

@Composable
private fun ObservationChoices(
    @StringRes title: Int,
    current: Ui107ObservationVisibility?,
    enabled: Boolean,
    onSelect: (Ui107ObservationVisibility) -> Unit,
) {
    val entries = Ui107ObservationVisibility.entries
    val label = stringResource(title)
    val options = entries.map { stringResource(it.label) }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
    ) {
        Text(label, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
        MusePropertyOptions(
            title = label,
            options = options,
            selectedIndex = current?.let { entries.indexOf(it) } ?: -1,
            onSelect = { index -> if (enabled && index in entries.indices) onSelect(entries[index]) },
        )
    }
}

private val Ui107ObservationVisibility.label: Int
    get() = when (this) {
        Ui107ObservationVisibility.VISIBLE -> R.string.ui107_observation_visible
        Ui107ObservationVisibility.NOT_VISIBLE -> R.string.ui107_observation_not_visible
        Ui107ObservationVisibility.NOT_CHECKED -> R.string.ui107_observation_not_checked
    }
