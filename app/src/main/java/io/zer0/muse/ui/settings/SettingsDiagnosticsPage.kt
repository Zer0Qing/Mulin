package io.zer0.muse.ui.settings

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.os.PersistableBundle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.memory.fact.MemoryAuditSource
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.diagnostics.ConnectionProbe
import io.zer0.muse.diagnostics.DiagnosticsSnapshot
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.util.ShareIntentHelper
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.koin.compose.koinInject

private data class CollectedDiagnostics(val snapshot: DiagnosticsSnapshot, val storageReadWrite: Boolean)

@Composable
fun SettingsDiagnosticsPage(onBack: () -> Unit, onOpenProxy: (() -> Unit)? = null) {
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val memoryAudit = koinInject<MemoryAuditSource>()
    val settings = koinInject<SettingsRepository>()
    val proxyConfig by settings.proxyConfigFlow.collectAsStateWithLifecycle(initialValue = null)
    var connection by remember(proxyConfig) { mutableStateOf<ConnectionProbe.Result?>(null) }
    var collected by remember { mutableStateOf<Result<CollectedDiagnostics>?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var collectingZip by remember { mutableStateOf(false) }
    val sharePreview = remember { DiagnosticSharePreview89() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(reload) {
        collected = withContext(Dispatchers.IO) {
            collectDiagnostics {
                val storage = checkDiagnosticStorage(context.cacheDir)
                CollectedDiagnostics(DiagnosticsSnapshot.collect(context, memoryAudit), storage)
            }
        }
    }
    DiagnosticSharePreviewDialog(sharePreview)

    val data = collected?.getOrNull()
    val zipBusy = collectingZip || sharePreview.sharingFormat == DiagnosticShareFormat.ZIP
    val canOpenExport = !zipBusy && !sharePreview.isSharing && sharePreview.pending == null
    val retry = {
        collected = null
        reload++
        Unit
    }
    SettingsSubPageScaffold(
        title = stringResource(R.string.settings_screen_diagnostics),
        onBack = onBack,
        headerActions = {
            MuseTactileButton(
                icon = MuseIcons.refresh,
                onClick = retry,
                enabled = collected != null,
                contentDescription = stringResource(R.string.settings_diagnostics_refresh),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                compact = true,
            )
        },
    ) {
        item(key = "diagnostics_summary") {
            if (data == null) {
                DiagnosticsCollectionStatus(failed = collected?.isFailure == true, onRetry = retry)
            } else {
                DiagnosticsOverview(data.snapshot, data.storageReadWrite, connection)
            }
        }
        item(key = "diagnostics_export") {
            DiagnosticsExportActions(
                onReport = data?.let { checked ->
                    { if (!collectingZip) openDiagnosticReport(sharePreview, checked, connection, context, localizedResources) }
                },
                onZip = {
                    if (!collectingZip && sharePreview.pending == null && !sharePreview.isSharing) {
                        collectingZip = true
                        scope.launch {
                            try {
                                collectDiagnostics { sharePreview.openZip(context) }.onFailure {
                                    Logger.w("DeviceDiagnostics", "Could not prepare the diagnostic ZIP preview")
                                    MuseToast.show(localizedResources.getString(R.string.settings_diagnostics_export_failed))
                                }
                            } finally {
                                collectingZip = false
                            }
                        }
                    }
                },
                enabled = canOpenExport,
                zipBusy = zipBusy,
            )
        }
        if (data != null && !data.snapshot.background.hasDiagnosticProblem()) {
            item(key = "diagnostics_background") { DiagnosticsBackground(data.snapshot.background) }
        }
        if (onOpenProxy != null || proxyConfig != null) {
            item(key = "connection_diagnostic") {
                val proxyTitle = stringResource(R.string.proxy_title)
                CardGroup(title = if (onOpenProxy == null) ({ Text(proxyTitle) }) else null) {
                    if (onOpenProxy != null) {
                        navigationItem(title = proxyTitle, onClick = onOpenProxy, titleMaxLines = Int.MAX_VALUE)
                    }
                    proxyConfig?.let { saved ->
                        content(key = "connection_probe") { ProxyTestRow(saved, { connection = it }, "diagnostics", connection) }
                    }
                }
            }
        }
    }
}

@Composable
internal fun DiagnosticsCollectionStatus(failed: Boolean, onRetry: () -> Unit) {
    CardGroup {
        item(
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            headlineContent = {
                Text(
                    text = stringResource(
                        if (failed) R.string.settings_diagnostics27_collection_failed else R.string.settings_diagnostics_loading,
                    ),
                    color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
        )
        if (failed) {
            navigationItem(title = stringResource(R.string.common_retry), onClick = onRetry, titleMaxLines = Int.MAX_VALUE)
        }
    }
}

@Composable
internal fun DiagnosticsExportActions(
    onReport: (() -> Unit)?,
    onZip: () -> Unit,
    enabled: Boolean,
    zipBusy: Boolean,
) {
    val zipTitle = stringResource(
        if (zipBusy) R.string.settings_diagnostics27_zip_preparing else R.string.settings_diagnostics27_export_zip,
    )
    val disabledModifier = if (enabled) Modifier else Modifier.semantics { disabled() }
    CardGroup {
        if (onReport != null) {
            navigationItem(
                title = stringResource(R.string.settings_diagnostics27_view_report),
                onClick = onReport,
                enabled = enabled,
                modifier = disabledModifier,
                titleMaxLines = Int.MAX_VALUE,
            )
        }
        navigationItem(
            title = zipTitle,
            onClick = onZip,
            enabled = enabled,
            modifier = disabledModifier.semantics { liveRegion = LiveRegionMode.Polite },
            titleMaxLines = Int.MAX_VALUE,
        )
    }
}

private fun openDiagnosticReport(
    preview: DiagnosticSharePreview89,
    data: CollectedDiagnostics,
    connection: ConnectionProbe.Result?,
    context: Context,
    resources: Resources,
) {
    val payload = resultOf { connectionDiagnosticJson(data.snapshot.sanitizedJson(), connection, data.storageReadWrite) }
        .onError { _, _ ->
            Logger.w("DeviceDiagnostics", "Could not prepare the diagnostic report")
            MuseToast.show(resources.getString(R.string.settings_diagnostics_export_failed))
        }.getOrNull() ?: return
    preview.openReport(
        payload = payload,
        copy = { copyDiagnosticReport(context, resources, it) },
        share = { shareDiagnosticJson(context, it) },
    )
}

private fun copyDiagnosticReport(context: Context, resources: Resources, payload: String): Boolean {
    val copied = resultOf {
        val clipboard = checkNotNull(context.getSystemService(ClipboardManager::class.java))
        val clip = ClipData.newPlainText(resources.getString(R.string.settings_diagnostics27_report), payload)
        clip.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
        clipboard.setPrimaryClip(clip)
    }.onError { _, _ -> Logger.w("DeviceDiagnostics", "Could not copy the diagnostic report") }.isSuccess
    if (copied) MuseToast.show(resources.getString(R.string.settings_diagnostics_copied))
    return copied
}

internal fun checkDiagnosticStorage(cache: File): Boolean = try {
    val scratch = File.createTempFile("diagnostic-check-", ".tmp", cache)
    try {
        scratch.writeText("mulin-storage-check")
        scratch.readText() == "mulin-storage-check"
    } finally {
        if (!scratch.delete() && scratch.exists()) Logger.w("DeviceDiagnostics", "Could not remove the storage check file")
    }
} catch (_: IOException) {
    Logger.w("DeviceDiagnostics", "Storage read/write check failed")
    false
} catch (_: SecurityException) {
    Logger.w("DeviceDiagnostics", "Storage read/write check was denied")
    false
}

internal fun connectionDiagnosticJson(
    snapshot: String,
    connection: ConnectionProbe.Result?,
    storageReadWrite: Boolean? = null,
): String {
    val fields = Json.parseToJsonElement(snapshot).jsonObject
    val payload = buildJsonObject {
        fields.forEach { (name, value) -> put(name, value) }
        storageReadWrite?.let { put("storage_read_write_ok", it) }
        if (connection != null) {
            put("connection", buildJsonObject {
                put("route", connection.route.name)
                put("status", connection.status.name)
                connection.httpStatus?.let { put("http_status", it) }
            })
        }
    }
    return Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), payload)
}

private suspend fun shareDiagnosticJson(context: Context, payload: String) {
    val uri = withContext(Dispatchers.IO) {
        resultOf {
            val file = File.createTempFile("muse-diagnostics-", ".json", context.cacheDir)
            var ready = false
            try {
                file.writeText(payload)
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file).also { ready = true }
            } finally {
                if (!ready) file.delete()
            }
        }.onError { _, _ -> Logger.w("DeviceDiagnostics", "Could not prepare a diagnostic JSON file") }.getOrNull()
    }
    if (uri == null) {
        MuseToast.show(context.getString(R.string.settings_diagnostics_export_failed))
        return
    }
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "application/json"
        putExtra(Intent.EXTRA_STREAM, uri)
    }
    ShareIntentHelper.startChooserSafely(context, intent, context.getString(R.string.settings_diagnostics_export_file))
}

internal suspend fun <T> collectDiagnostics(read: suspend () -> T): Result<T> = try {
    Result.success(read())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}
