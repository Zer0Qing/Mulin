package io.zer0.muse.ui.runtime

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.zer0.muse.R
import io.zer0.muse.runtime.ConfigDiff
import io.zer0.muse.runtime.LastKnownGoodManifest
import io.zer0.muse.runtime.RuntimeInstallOperation
import io.zer0.muse.runtime.RuntimeRecoveryState
import io.zer0.muse.runtime.RuntimeRepairAction
import io.zer0.muse.runtime.RuntimeRepairGuidePolicy
import io.zer0.muse.runtime.StartupFailureKind
import io.zer0.muse.runtime.StartupStage
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MusePaddings

/**
 * 运行时设置页里的「临时安全模式与启动诊断」区块。
 *
 * 只展示持久化状态与差异预览；进入/退出安全模式、恢复最近成功配置都必须由用户点击触发。
 */
@Composable
internal fun RuntimeRecoverySection(
    state: RuntimeRecoveryState,
    diff: ConfigDiff,
    busy: Boolean,
    operation: RuntimeInstallOperation? = null,
    onEnterSafeMode: () -> Unit,
    onExitSafeMode: () -> Unit,
    onRestoreLastGood: () -> Unit,
    onRollback: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val copiedLabel = stringResource(R.string.runtime_recovery_diagnostics_copied)
    val safe = state.safeMode

    CardGroup {
        content(key = "runtime_recovery") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(MusePaddings.cardInner),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
            ) {
                Text(
                    text = stringResource(R.string.runtime_recovery_title),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = stringResource(
                        if (safe.active) R.string.runtime_recovery_safe_mode_on else R.string.runtime_recovery_safe_mode_off,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (safe.active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                if (safe.active) {
                    RecoveryHint(stringResource(R.string.runtime_recovery_safe_mode_desc))
                    if (safe.reason.isNotBlank()) {
                        RecoveryHint(stringResource(R.string.runtime_recovery_reason, safe.reason))
                    }
                    RecoveryHint(
                        stringResource(
                            R.string.runtime_recovery_isolated_active,
                            safe.isolatedPluginIds.size,
                            safe.isolatedMcpIds.size,
                        ),
                    )
                } else {
                    RecoveryHint(
                        stringResource(
                            R.string.runtime_recovery_isolate_preview,
                            diff.wouldIsolatePlugins.size,
                            diff.wouldIsolateMcp.size,
                        ),
                    )
                }

                state.lastFailure?.let { failure ->
                    Text(
                        text = stringResource(
                            R.string.runtime_recovery_last_failure,
                            stringResource(recoveryFailureKindLabel(failure.kind)),
                            stringResource(recoveryStageLabel(failure.stage)),
                            state.consecutiveFailures,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (failure.detail.isNotBlank()) {
                        RecoveryHint(stringResource(R.string.runtime_recovery_failure_detail, failure.detail))
                    }
                }
                val repairGuide = RuntimeRepairGuidePolicy.forState(state, operation)
                RecoveryHint(
                    stringResource(
                        R.string.audit13_repair_guide,
                        stringResource(repairActionLabel(repairGuide.action)),
                        stringResource(
                            repairGuide.stage?.let(::recoveryStageLabel) ?: R.string.audit13_stage_unknown,
                        ),
                    ),
                )
                if (!safe.active && state.consecutiveFailures > 0) {
                    val remaining = state.nextAutoRetryAtMs - System.currentTimeMillis()
                    if (remaining > 0L) {
                        RecoveryHint(
                            stringResource(R.string.runtime_recovery_backoff, formatRecoveryDuration(remaining)),
                        )
                    } else {
                        RecoveryHint(
                            stringResource(R.string.runtime_recovery_retries_exhausted),
                            error = true,
                        )
                    }
                }

                Text(
                    text = stringResource(R.string.runtime_recovery_diff_title),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                when {
                    !diff.hasBaseline -> RecoveryHint(stringResource(R.string.runtime_recovery_diff_no_baseline))
                    !diff.hasChanges -> RecoveryHint(stringResource(R.string.runtime_recovery_diff_same))
                    else -> RecoveryDiffLines(diff)
                }

                state.lastGood?.let { good ->
                    RecoveryHint(
                        stringResource(
                            R.string.runtime_recovery_last_good,
                            good.plugins.count { it.enabled },
                            good.mcpServers.count { it.enabled },
                        ),
                    )
                } ?: RecoveryHint(stringResource(R.string.runtime_recovery_never_success))
                if (state.pendingManualReview.isNotEmpty()) {
                    RecoveryHint(
                        stringResource(
                            R.string.runtime_recovery_manual_review,
                            state.pendingManualReview.size,
                            state.pendingManualReview.joinToString("、"),
                        ),
                        error = true,
                    )
                }

                val diagnostics = state.diagnostics
                if (diagnostics.startupEntryElapsedMs > 0L || diagnostics.runtimeReadyElapsedMs > 0L ||
                    diagnostics.firstToolElapsedMs > 0L || diagnostics.peakRssKb != null
                ) {
                    RecoveryHint(
                        stringResource(
                            R.string.runtime_recovery_metrics,
                            formatRecoveryMillis(diagnostics.startupEntryElapsedMs),
                            formatRecoveryMillis(diagnostics.runtimeReadyElapsedMs),
                            formatRecoveryMillis(diagnostics.firstToolElapsedMs),
                        ),
                    )
                    val rssText = diagnostics.peakRssKb?.let { "$it kB" }
                        ?: stringResource(R.string.runtime_recovery_peak_rss_unknown)
                    RecoveryHint(
                        stringResource(R.string.runtime_recovery_peak_rss, rssText),
                    )
                } else {
                    RecoveryHint(stringResource(R.string.runtime_recovery_metrics_empty))
                }

                if (safe.active) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.runtime_recovery_exit),
                        onClick = onExitSafeMode,
                        enabled = !busy,
                        loading = busy,
                        size = MuseButtonSize.Compact,
                        fillWidth = false,
                    )
                } else {
                    MuseCapsuleButton(
                        text = stringResource(R.string.runtime_recovery_enter),
                        onClick = onEnterSafeMode,
                        enabled = !busy,
                        variant = IosCapsuleButtonVariant.Secondary,
                        size = MuseButtonSize.Compact,
                        fillWidth = false,
                    )
                }
                if (state.lastGood != null) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.runtime_recovery_restore),
                        onClick = onRestoreLastGood,
                        enabled = !busy,
                        variant = IosCapsuleButtonVariant.Secondary,
                        size = MuseButtonSize.Compact,
                        fillWidth = false,
                    )
                }
                onRollback?.let { rollback ->
                    MuseCapsuleButton(
                        text = stringResource(R.string.runtime_recovery_rollback),
                        onClick = rollback,
                        enabled = !busy,
                        variant = IosCapsuleButtonVariant.Secondary,
                        size = MuseButtonSize.Compact,
                        fillWidth = false,
                    )
                }
                MuseCapsuleButton(
                    text = stringResource(R.string.runtime_recovery_copy_diagnostics),
                    onClick = {
                        val text = recoveryDiagnosticsText(state, diff, System.currentTimeMillis())
                        val copied = copyDiagnostics(context, text)
                        if (copied) MuseToast.show(copiedLabel)
                    },
                    enabled = !busy,
                    variant = IosCapsuleButtonVariant.Secondary,
                    size = MuseButtonSize.Compact,
                    fillWidth = false,
                )
            }
        }
    }
}

@Composable
private fun RecoveryHint(text: String, error: Boolean = false) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun RecoveryDiffLines(diff: ConfigDiff) {
    if (diff.pluginMissingSinceLastGood.isNotEmpty()) {
        RecoveryHint(stringResource(R.string.runtime_recovery_diff_plugin_missing, diff.pluginMissingSinceLastGood.joinToString("、")))
    }
    if (diff.pluginAddedSinceLastGood.isNotEmpty()) {
        RecoveryHint(stringResource(R.string.runtime_recovery_diff_plugin_added, diff.pluginAddedSinceLastGood.joinToString("、")))
    }
    if (diff.pluginChangedSinceLastGood.isNotEmpty()) {
        RecoveryHint(stringResource(R.string.runtime_recovery_diff_plugin_changed, diff.pluginChangedSinceLastGood.joinToString("、")))
    }
    if (diff.mcpMissingSinceLastGood.isNotEmpty()) {
        RecoveryHint(stringResource(R.string.runtime_recovery_diff_mcp_missing, diff.mcpMissingSinceLastGood.joinToString("、")))
    }
    if (diff.mcpAddedSinceLastGood.isNotEmpty()) {
        RecoveryHint(stringResource(R.string.runtime_recovery_diff_mcp_added, diff.mcpAddedSinceLastGood.joinToString("、")))
    }
    if (diff.mcpChangedSinceLastGood.isNotEmpty()) {
        RecoveryHint(stringResource(R.string.runtime_recovery_diff_mcp_changed, diff.mcpChangedSinceLastGood.joinToString("、")))
    }
}

@StringRes
internal fun recoveryFailureKindLabel(kind: StartupFailureKind): Int = when (kind) {
    StartupFailureKind.RUNTIME_NOT_INSTALLED -> R.string.runtime_recovery_kind_runtime_not_installed
    StartupFailureKind.RUNTIME_BROKEN -> R.string.runtime_recovery_kind_runtime_broken
    StartupFailureKind.EXTENSION_PLUGIN_FAILED -> R.string.runtime_recovery_kind_plugin_failed
    StartupFailureKind.EXTENSION_MCP_FAILED -> R.string.runtime_recovery_kind_mcp_failed
    StartupFailureKind.CONNECTION_LOST -> R.string.runtime_recovery_kind_connection_lost
    StartupFailureKind.WORKSPACE_PERMISSION -> R.string.runtime_recovery_kind_permission
    StartupFailureKind.STORAGE_FULL -> R.string.runtime_recovery_kind_storage_full
    StartupFailureKind.TIMEOUT -> R.string.runtime_recovery_kind_timeout
    StartupFailureKind.UNKNOWN -> R.string.runtime_recovery_kind_unknown
}

@StringRes
internal fun repairActionLabel(action: RuntimeRepairAction): Int = when (action) {
    RuntimeRepairAction.RESUME_INSTALL -> R.string.audit13_repair_resume_install
    RuntimeRepairAction.REPAIR_RUNTIME -> R.string.audit13_repair_repair_runtime
    RuntimeRepairAction.RESTORE_LAST_GOOD -> R.string.audit13_repair_restore_last_good
    RuntimeRepairAction.RECONNECT_EXTENSIONS -> R.string.audit13_repair_reconnect_extensions
    RuntimeRepairAction.NONE -> R.string.audit13_repair_none
}

@StringRes
internal fun recoveryStageLabel(stage: StartupStage): Int = when (stage) {
    StartupStage.RUNTIME -> R.string.runtime_recovery_stage_runtime
    StartupStage.PLUGIN -> R.string.runtime_recovery_stage_plugin
    StartupStage.MCP -> R.string.runtime_recovery_stage_mcp
    StartupStage.SERVICE -> R.string.runtime_recovery_stage_service
    StartupStage.OTHER -> R.string.runtime_recovery_stage_other
}

internal fun formatRecoveryMillis(ms: Long): String = if (ms > 0L) "${ms}ms" else "—"

internal fun formatRecoveryDuration(ms: Long): String {
    val seconds = ((ms + 999L) / 1000L).coerceAtLeast(1L)
    return if (seconds >= 60L) "${seconds / 60L}m ${seconds % 60L}s" else "${seconds}s"
}

/** 脱敏诊断文本：只包含状态、计数、枚举名与已脱敏短详情，不含 URL/令牌/环境变量。 */
internal fun recoveryDiagnosticsText(state: RuntimeRecoveryState, diff: ConfigDiff, nowMs: Long): String {
    val safe = state.safeMode
    val lines = buildList {
        add("temporary_safe_mode=${if (safe.active) "on" else "off"}")
        if (safe.active) {
            add("safe_mode_trigger=${safe.trigger.ifBlank { "unknown" }}")
            add("safe_mode_reason=${safe.reason.take(160)}")
            add("isolated_plugins=${safe.isolatedPluginIds.size}")
            add("isolated_mcp=${safe.isolatedMcpIds.size}")
        }
        add("consecutive_failures=${state.consecutiveFailures}")
        state.lastFailure?.let { failure ->
            add("last_failure_stage=${failure.stage.name}")
            add("last_failure_kind=${failure.kind.name}")
            if (failure.detail.isNotBlank()) add("last_failure_detail=${failure.detail.take(160)}")
        }
        if (!safe.active && state.consecutiveFailures > 0) {
            add("next_retry_in_ms=${(state.nextAutoRetryAtMs - nowMs).coerceAtLeast(0L)}")
        }
        val diag = state.diagnostics
        add("startup_entry_ms=${diag.startupEntryElapsedMs}")
        add("runtime_ready_ms=${diag.runtimeReadyElapsedMs}")
        add("first_tool_ms=${diag.firstToolElapsedMs}")
        add("peak_rss_kb=${diag.peakRssKb?.toString() ?: "unknown"}")
        if (state.pendingManualReview.isNotEmpty()) {
            add("pending_manual_review=${state.pendingManualReview.joinToString(",")}")
        }
        state.lastGood?.let { good -> add(lastGoodSummary(good)) }
        add(
            "diff_baseline=${diff.hasBaseline} diff_changes=${diff.hasChanges} " +
                "isolate_plugins=${diff.wouldIsolatePlugins.size} isolate_mcp=${diff.wouldIsolateMcp.size}",
        )
    }
    return lines.joinToString("\n")
}

private fun lastGoodSummary(good: LastKnownGoodManifest): String =
    "last_good_plugins=${good.plugins.count { it.enabled }} last_good_mcp=${good.mcpServers.count { it.enabled }} " +
        "last_good_runtime=${good.runtimeRevision.ifBlank { "none" }}"

private fun copyDiagnostics(context: Context, text: String): Boolean = runCatching {
    val clipboard = checkNotNull(context.getSystemService(ClipboardManager::class.java))
    clipboard.setPrimaryClip(ClipData.newPlainText("runtime_recovery_diagnostics", text))
}.isSuccess
