package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.crash.ArchivedCrashReport
import io.zer0.muse.crash.CrashReporterFactory
import io.zer0.muse.crash.CrashShareSummary
import io.zer0.muse.crash.crashReportTime
import io.zer0.muse.crash.MuseCrashHandler
import io.zer0.muse.crash.SubmitOutcome
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.actionItem
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.titleSmallStrong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import okhttp3.OkHttpClient
import org.koin.compose.koinInject
import org.koin.core.qualifier.named
import io.zer0.muse.data.primaryLocale

/**
 * 崩溃上报页 — 一个按钮，没有需要用户填的东西。
 *
 * 三件事：看有多少条待上报、点「立即上报」直接发到服务器、服务器不可达时自动改用邮件。
 *
 * 隐私边界：
 *  - 上报只发生在用户点按钮时，无任何后台静默上报
 *  - 崩溃堆栈先经 [MuseCrashHandler.redactSensitive] 脱敏
 *  - 只收集型号 / 品牌 / Android 版本 / ABI / App 版本 / 时间戳
 */
@Composable
fun CrashReportSettingsPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val settings: SettingsRepository = koinInject()
    // 复用 named("chat") OkHttpClient（上报内部会覆盖超时）
    val chatClient: OkHttpClient = koinInject<OkHttpClient>(qualifier = named("chat"))
    val scope = rememberCoroutineScope()

    val anrDetection by settings.anrDetectionFlow.collectAsStateWithLifecycle(initialValue = true)

    var reports by remember { mutableStateOf<List<String>>(emptyList()) }
    var archive by remember { mutableStateOf<List<ArchivedCrashReport>>(emptyList()) }
    var selected by remember { mutableStateOf<LocalCrashSelection?>(null) }
    var cleanup by remember { mutableStateOf<Set<String>?>(null) }
    var reportingSnapshot by remember { mutableStateOf<List<String>?>(null) }
    var reporting by remember { mutableStateOf(false) }
    var reading by remember { mutableStateOf(true) }
    var readFailed by remember { mutableStateOf(false) }
    var changing by remember { mutableStateOf(false) }
    var refresh by remember { mutableStateOf(0) }
    val pendingCount = reports.size

    suspend fun reload() {
        val stored = withContext(Dispatchers.IO) {
            MuseCrashHandler.getPendingCrashReports(context) to MuseCrashHandler.getArchivedCrashReports(context)
        }
        reports = stored.first
        archive = stored.second
    }
    fun change(operation: suspend () -> Boolean) {
        changing = true
        scope.launch {
            try {
                val saved = withContext(Dispatchers.IO) { operation() }
                reload()
                if (!saved) MuseToast.show(localizedResources.getString(R.string.ui107_system_crash_save_failed))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Logger.w("CrashReportSettings", "Could not update local crash reports")
                MuseToast.show(localizedResources.getString(R.string.ui107_system_crash_save_failed))
            } finally {
                changing = false
            }
        }
    }

    LaunchedEffect(refresh) {
        reading = true
        readFailed = false
        try {
            reload()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Logger.w("CrashReportSettings", "Could not read local crash reports")
            readFailed = true
        } finally {
            reading = false
        }
    }

    SettingsSubPageScaffold(title = stringResource(R.string.settings_crash_page_title), onBack = onBack) {
        item(key = "crash_pending") {
            CardGroup(title = { Text(stringResource(R.string.settings_crash_pending_section)) }) {
                content(key = "crash_pending_count") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(MusePaddings.cardInner),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                    ) {
                        Icon(
                            imageVector = MuseIcons.bug,
                            contentDescription = null,
                            tint = if (pendingCount > 0) {
                                MaterialTheme.colorScheme.onSurface
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.settings_crash_pending_count, pendingCount),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = when {
                                    reading -> stringResource(R.string.debug_loading)
                                    readFailed -> stringResource(R.string.ui107_system_crash_read_failed)
                                    pendingCount > 0 -> stringResource(R.string.settings_crash_pending_hint_active)
                                    else -> stringResource(R.string.settings_crash_pending_hint_idle)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (reporting) {
                            MuseSpinner(size = MuseIconSizes.iconSmall)
                        }
                    }
                }
                if (readFailed) {
                    actionItem(key = "crash_retry", title = stringResource(R.string.common_retry), onClick = { refresh++ })
                }
                reports.asReversed().forEachIndexed { index, report ->
                    navigationItem(
                        key = "crash_pending_$index",
                        title = crashReportTime(report)?.let { localCrashTime(it) }
                            ?: stringResource(R.string.ui107_system_crash_report_number, index + 1),
                        onClick = { selected = LocalCrashSelection.Pending(report) },
                    )
                }
                actionItem(
                    key = "crash_report_now",
                    title = stringResource(R.string.settings_crash_report_now_button),
                    loading = reporting,
                    enabled = pendingCount > 0 && !reporting && !changing && !reading && !readFailed,
                    onClick = { reportingSnapshot = reports },
                )
                content(key = "crash_target_hint") {
                    Text(
                        text = stringResource(R.string.settings_crash_target_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(MusePaddings.cardInner),
                    )
                }
            }
        }

        item(key = "crash_archive") {
            CardGroup(title = { Text(stringResource(R.string.ui107_system_crash_archive)) }) {
                if (archive.isEmpty() && !reading && !readFailed) {
                    item(headlineContent = { Text(stringResource(R.string.ui107_system_crash_archive_empty)) })
                }
                archive.forEach { report ->
                    navigationItem(
                        key = report.id,
                        title = localCrashTime(report.archivedAt),
                        onClick = { selected = LocalCrashSelection.Archived(report) },
                    )
                }
                if (archive.isNotEmpty()) {
                    actionItem(
                        key = "clear_crash_archive",
                        title = stringResource(R.string.ui107_system_crash_clear),
                        enabled = !changing,
                        onClick = { cleanup = archive.map { it.id }.toSet() },
                    )
                }
            }
        }

        item(key = "crash_settings") {
            CardGroup(title = { Text(stringResource(R.string.settings_crash_settings_section)) }) {
                switchItem(
                    key = "crash_anr_detection",
                    title = stringResource(R.string.settings_crash_anr_title),
                    checked = anrDetection,
                    onCheckedChange = { v ->
                        scope.launch { settings.saveAnrDetection(v) }
                    },
                    leadingContent = {
                        Icon(
                            imageVector = MuseIcons.bell,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                )
            }
        }

        item(key = "crash_privacy") {
            CardGroup(title = { Text(stringResource(R.string.settings_crash_privacy_section)) }) {
                content(key = "crash_privacy_body") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(MusePaddings.cardInner),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    ) {
                        Text(
                            text = stringResource(R.string.settings_crash_privacy_title),
                            style = MaterialTheme.typography.titleSmallStrong,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = stringResource(R.string.settings_crash_privacy_content),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }

    selected?.let { report ->
        val pending = report as? LocalCrashSelection.Pending
        MuseDialog(
            title = stringResource(R.string.ui107_system_crash_detail),
            onDismissRequest = { selected = null },
            confirmText = stringResource(
                if (pending == null) R.string.common_confirm else R.string.ui107_system_crash_archive_action,
            ),
            onConfirm = {
                selected = null
                if (pending != null && !changing && !reporting) {
                    change { MuseCrashHandler.archiveCrashReport(context, pending.trace) }
                }
            },
            confirmEnabled = pending == null || (!changing && !reporting),
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { selected = null },
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    Text(stringResource(R.string.ui107_system_crash_redacted))
                    SelectionContainer { Text(report.summary, style = MaterialTheme.typography.bodySmall) }
                }
            },
        )
    }
    cleanup?.let { confirmedIds ->
        MuseDialog(
            title = stringResource(R.string.ui107_system_crash_clear),
            onDismissRequest = { cleanup = null },
            confirmText = stringResource(R.string.ui107_system_crash_clear),
            onConfirm = {
                cleanup = null
                if (!changing) change { MuseCrashHandler.clearArchivedCrashReports(context, confirmedIds) }
            },
            destructive = true,
            content = { Text(stringResource(R.string.ui107_system_crash_clear_confirm, confirmedIds.size)) },
        )
    }
    reportingSnapshot?.let { confirmed ->
        MuseDialog(
            onDismissRequest = { reportingSnapshot = null },
            title = stringResource(R.string.settings_crash_confirm_dialog_title),
            content = {
                Text(
                    text = stringResource(R.string.settings_crash_confirm_dialog_content, confirmed.size),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmText = stringResource(R.string.settings_crash_confirm_button),
            onConfirm = {
                reportingSnapshot = null
                reporting = true
                scope.launch {
                    try {
                        val outcome = CrashReporterFactory.submit(context = context, client = chatClient, crashLogs = confirmed)
                        val queueSaved = outcome !is SubmitOutcome.Uploaded || withContext(Dispatchers.IO) {
                            MuseCrashHandler.removeUploadedCrashReports(context, confirmed)
                        }
                        reload()
                        MuseToast.show(
                            when {
                                !queueSaved -> localizedResources.getString(R.string.ui107_system_crash_save_failed)
                                outcome is SubmitOutcome.Uploaded ->
                                    localizedResources.getString(R.string.settings_crash_done_uploaded, outcome.count)
                                outcome is SubmitOutcome.MailFallback -> localizedResources.getString(R.string.settings_crash_done_mail)
                                else -> localizedResources.getString(R.string.settings_crash_done_failed)
                            },
                        )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        Logger.w("CrashReportSettings", "Could not finish crash report submission")
                        MuseToast.show(localizedResources.getString(R.string.settings_crash_done_failed))
                    } finally {
                        reporting = false
                    }
                }
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { reportingSnapshot = null },
        )
    }
}

private sealed interface LocalCrashSelection {
    val summary: String

    data class Pending(val trace: String) : LocalCrashSelection {
        override val summary: String get() = CrashShareSummary.fromTrace(trace)
    }

    data class Archived(val report: ArchivedCrashReport) : LocalCrashSelection {
        override val summary: String get() = report.summary
    }
}

@Composable
private fun localCrashTime(time: Long): String {
    val locale = LocalResources.current.primaryLocale()
    return MuseDateFormats.format(MuseDateFormats.DATE_TIME_FULL_SEC, time, locale)
}
