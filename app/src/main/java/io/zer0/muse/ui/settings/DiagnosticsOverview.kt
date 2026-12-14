package io.zer0.muse.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import io.zer0.muse.R
import io.zer0.muse.data.session.LastMigrationRun
import io.zer0.muse.diagnostics.ConnectionProbe
import io.zer0.muse.diagnostics.DatabaseFootprint
import io.zer0.muse.diagnostics.DiagnosticsSnapshot
import io.zer0.muse.diagnostics.MainThreadJankTracker
import io.zer0.muse.schedule.WakeDiagnostics
import io.zer0.muse.schedule.WakeState
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.CardGroupScope
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import java.text.SimpleDateFormat
import java.time.Instant
import java.util.Date
import java.util.Locale

@Composable
internal fun DiagnosticsOverview(
    data: DiagnosticsSnapshot,
    storageReadWrite: Boolean,
    connection: ConnectionProbe.Result?,
) {
    // The card builds its rows together, including the detail entries and their disclosure state.
    var networkExpanded by rememberSaveable { mutableStateOf(false) }
    var mainThreadExpanded by rememberSaveable { mutableStateOf(false) }
    var storageExpanded by rememberSaveable { mutableStateOf(false) }
    var appExpanded by rememberSaveable { mutableStateOf(false) }
    var backgroundExpanded by rememberSaveable { mutableStateOf(false) }
    val web = data.webHost
    val mainThread = data.mainThread
    val delays = mainThread.jankCount + mainThread.slowCount + mainThread.blockCount
    CardGroup(title = { Text(stringResource(R.string.settings_diagnostics27_recent, formatTime(data.collectedAt))) }) {
        diagnosticsCheck(
            key = "network",
            expanded = networkExpanded,
            onToggle = { networkExpanded = !networkExpanded },
            title = stringResource(R.string.settings_diagnostics27_network),
            status = stringResource(diagnosticNetworkStatus(web, connection?.status)),
            isProblem = connection != null && connection.status != ConnectionProbe.Status.PASSED,
        ) { WebHostDetails(web, connection) }
        diagnosticsCheck(
            key = "main_thread",
            expanded = mainThreadExpanded,
            onToggle = { mainThreadExpanded = !mainThreadExpanded },
            title = stringResource(R.string.settings_diagnostics27_main_thread),
            status = if (delays > 0) {
                stringResource(R.string.settings_diagnostics27_main_delays, delays)
            } else {
                stringResource(R.string.settings_diagnostics27_main_clear)
            },
            isProblem = delays > 0,
        ) { MainThreadDetails(mainThread) }
        diagnosticsCheck(
            key = "storage",
            expanded = storageExpanded,
            onToggle = { storageExpanded = !storageExpanded },
            title = stringResource(R.string.settings_diagnostics_storage),
            status = stringResource(
                if (storageReadWrite) R.string.ui107_system_storage_ok else R.string.ui107_system_storage_failed,
            ),
            isProblem = !storageReadWrite,
        ) { StorageDetails(data.storage) }
        diagnosticsCheck(
            key = "app",
            expanded = appExpanded,
            onToggle = { appExpanded = !appExpanded },
            title = stringResource(R.string.settings_diagnostics_app),
            status = stringResource(diagnosticMigrationStatus(data.migration)),
            isProblem = data.migration?.failedAtVersion != null,
        ) { AppDetails(data.app, data.migration) }
        if (data.background.hasDiagnosticProblem()) {
            backgroundCheck(data.background, backgroundExpanded) { backgroundExpanded = !backgroundExpanded }
        }
    }
}

@Composable
internal fun DiagnosticsBackground(data: WakeDiagnostics) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    CardGroup { backgroundCheck(data, expanded) { expanded = !expanded } }
}

internal fun WakeDiagnostics.hasDiagnosticProblem(): Boolean =
    error != null || entries.any { it.state == WakeState.FAILED || it.state == WakeState.BLOCKED }

@Composable
private fun CardGroupScope.backgroundCheck(data: WakeDiagnostics, expanded: Boolean, onToggle: () -> Unit) {
    val problem = data.hasDiagnosticProblem()
    diagnosticsCheck(
        key = "background",
        expanded = expanded,
        onToggle = onToggle,
        title = stringResource(R.string.settings_diagnostics_background),
        status = stringResource(
            when {
                data.error != null -> R.string.settings_diagnostics_bg_error
                problem -> R.string.settings_diagnostics27_background_issue
                data.entries.none { it.state != WakeState.NOT_REGISTERED } -> R.string.settings_diagnostics27_background_empty
                else -> R.string.settings_diagnostics27_recorded
            },
        ),
        isProblem = problem,
    ) { BackgroundDetails(data) }
}

@StringRes
internal fun diagnosticNetworkStatus(web: DiagnosticsSnapshot.WebHostSection, probe: ConnectionProbe.Status?): Int =
    when (probe) {
        ConnectionProbe.Status.PASSED -> R.string.settings_diagnostics27_probe_passed
        ConnectionProbe.Status.TIMED_OUT -> R.string.settings_diagnostics27_probe_timeout
        ConnectionProbe.Status.INVALID_CONFIG -> R.string.settings_diagnostics27_probe_invalid
        ConnectionProbe.Status.AUTH_REQUIRED -> R.string.settings_diagnostics27_probe_auth
        ConnectionProbe.Status.DNS_FAILED -> R.string.settings_diagnostics27_probe_dns
        ConnectionProbe.Status.HTTP_ERROR, ConnectionProbe.Status.CONNECTION_FAILED -> R.string.settings_diagnostics27_probe_failed
        null -> when {
            web.latencySamples == 0 -> R.string.settings_diagnostics_no_requests
            !web.p95Reliable || web.p95Ms == null -> R.string.settings_diagnostics_few_samples
            else -> R.string.settings_diagnostics27_recorded
        }
    }

@StringRes
internal fun diagnosticMigrationStatus(run: LastMigrationRun?): Int = when {
    run == null -> R.string.settings_diagnostics27_migration_none
    run.failedAtVersion != null -> R.string.settings_diagnostics27_migration_failed
    else -> R.string.settings_diagnostics27_migration_passed
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CardGroupScope.diagnosticsCheck(
    key: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    title: String,
    status: String,
    isProblem: Boolean,
    details: @Composable () -> Unit,
) {
    val expansion = stringResource(
        if (expanded) R.string.settings_diagnostics27_expanded else R.string.settings_diagnostics27_collapsed,
    )
    item(
        key = key,
        onClick = onToggle,
        modifier = Modifier.semantics {
            stateDescription = expansion
            liveRegion = LiveRegionMode.Polite
        },
        leadingContent = {
            Icon(
                imageVector = if (expanded) MuseIcons.chevronDown else MuseIcons.chevronRight,
                contentDescription = null,
                modifier = Modifier.size(MuseIconSizes.iconTiny),
            )
        },
        headlineContent = {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(title)
                Text(
                    text = status,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isProblem) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    )
    if (expanded) {
        content(key = "$key-details") {
            Column(
                modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) { details() }
        }
    }
}

@Composable
private fun WebHostDetails(web: DiagnosticsSnapshot.WebHostSection, connection: ConnectionProbe.Result?) {
    Detail(stringResource(R.string.settings_diagnostics_samples), web.latencySamples.toString())
    val p95 = web.p95Ms
    val latency = when {
        web.latencySamples == 0 -> stringResource(R.string.settings_diagnostics_no_requests)
        p95 == null -> stringResource(R.string.settings_diagnostics_few_samples)
        !web.p95Reliable -> "$p95 ms · " + stringResource(R.string.settings_diagnostics_few_samples)
        else -> "$p95 ms"
    }
    Detail(stringResource(R.string.settings_diagnostics_p95), latency)
    if (connection != null) {
        val outcome = if (
            connection.route == ConnectionProbe.Route.DIRECT && connection.status in setOf(
                ConnectionProbe.Status.TIMED_OUT, ConnectionProbe.Status.DNS_FAILED, ConnectionProbe.Status.CONNECTION_FAILED,
            )
        ) {
            stringResource(diagnosticNetworkStatus(web, connection.status))
        } else {
            connectionOutcome(connection)
        }
        Detail(outcome)
    }
}

@Composable
private fun MainThreadDetails(mainThread: DiagnosticsSnapshot.MainThreadSection) {
    Detail(stringResource(R.string.settings_diagnostics_window), "${mainThread.windowSeconds} s")
    Detail(
        stringResource(R.string.settings_diagnostics_jank_counts),
        "${mainThread.jankCount} / ${mainThread.slowCount} / ${mainThread.blockCount}",
    )
    Detail(stringResource(R.string.settings_diagnostics_worst), "${mainThread.worstMs} ms")
    Detail(
        stringResource(R.string.settings_diagnostics_thresholds),
        "${MainThreadJankTracker.JANK_MS} / ${MainThreadJankTracker.SLOW_MS} / ${MainThreadJankTracker.BLOCK_MS} ms",
    )
}

@Composable
private fun StorageDetails(storage: DiagnosticsSnapshot.StorageSection) {
    Detail(stringResource(R.string.settings_diagnostics_total_bytes), formatBytes(storage.totalBytes))
    Detail(stringResource(R.string.settings_diagnostics_log_bytes), formatBytes(storage.logBytes))
    storage.databases.forEach { db ->
        val label = when {
            db.name in DatabaseFootprint.KNOWN_DB_NAMES -> db.name
            db.known -> stringResource(R.string.settings_diagnostics27_scoped_db)
            else -> stringResource(R.string.settings_diagnostics_unknown_db)
        }
        Detail(label, "${formatBytes(db.mainBytes)} + wal ${formatBytes(db.walBytes)}")
    }
}

@Composable
private fun AppDetails(app: DiagnosticsSnapshot.AppSection, run: LastMigrationRun?) {
    Detail(stringResource(R.string.settings_diagnostics_version), "${app.versionName} (${app.versionCode})")
    Detail(
        stringResource(R.string.settings_diagnostics_db_versions),
        "muse ${app.museDbVersion} · facts ${app.factDbVersion} · memory ${app.memoryDbVersion}",
    )
    if (run == null) {
        Detail(stringResource(R.string.settings_diagnostics_migration_none))
    } else {
        Detail(
            stringResource(R.string.settings_diagnostics_migration),
            "v${run.fromVersion} → v${run.toVersion}",
        )
        Detail(stringResource(R.string.settings_diagnostics_migration_summary, run.steps, run.totalMillis, run.slowestStepMillis))
        run.failedAtVersion?.let { Detail(stringResource(R.string.settings_diagnostics_migration_failed, it)) }
    }
}

@Composable
private fun BackgroundDetails(data: WakeDiagnostics) {
    if (data.error != null) {
        Detail(stringResource(R.string.settings_diagnostics27_background_unavailable))
    } else if (data.entries.isEmpty()) {
        Detail(stringResource(R.string.settings_diagnostics_bg_none))
    }
    data.entries.forEach { entry ->
        val at = entry.nextRunAtMillis
        val next = when {
            at == null -> "—"
            at < System.currentTimeMillis() - 60_000L -> "${formatEpochMillis(at)} (!)"
            else -> formatEpochMillis(at)
        }
        Detail(entry.kind.name.lowercase(), "${entry.state.name} · $next")
    }
}

@Composable
private fun Detail(label: String, value: String? = null) {
    Column(Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        if (value != null) {
            Text(value, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1_000_000_000L -> String.format(Locale.US, "%.2f GB", bytes / 1_000_000_000.0)
    bytes >= 1_000_000L -> String.format(Locale.US, "%.1f MB", bytes / 1_000_000.0)
    bytes >= 1_000L -> String.format(Locale.US, "%.1f KB", bytes / 1_000.0)
    else -> "$bytes B"
}

private fun formatTime(iso: String): String = runCatching {
    formatEpochMillis(Instant.parse(iso).toEpochMilli())
}.getOrDefault(iso)

private fun formatEpochMillis(millis: Long): String =
    SimpleDateFormat(MuseDateFormats.DATE_TIME_FULL_SEC, Locale.getDefault()).format(Date(millis))
