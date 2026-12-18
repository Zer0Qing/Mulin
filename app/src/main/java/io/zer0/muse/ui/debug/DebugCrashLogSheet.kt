@file:Suppress("FunctionNaming", "LongMethod")

package io.zer0.muse.ui.debug

import android.content.Context
import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.core.content.FileProvider
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.crash.CrashShareSummary
import io.zer0.muse.crash.MuseCrashHandler
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMonoFontFamily
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.bodyMediumStrong
import io.zer0.muse.util.ShareIntentHelper
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// P1-4:崩溃日志面板 — 把 MuseCrashHandler 已有但仅 SafeMode 使用的崩溃日志
//       列表 / ZIP 打包 / 单条分享能力,在正常模式下也透出给用户。
//
//  数据源:MuseCrashHandler.listCrashLogs(context) → List<File>
//  打包  :MuseCrashHandler.packageCrashLogsToZip(context) → File?(cacheDir/zip)
//  分享  :FileProvider + ACTION_SEND(走 file_paths.xml 中已声明的 files-path / cache-path)
// ════════════════════════════════════════════════════════════════════════════

/**
 * 崩溃日志底部面板。
 *
 * 行为:
 *  - 打开时异步拉取 [MuseCrashHandler.listCrashLogs],按 mtime 降序展示
 *  - 每条崩溃日志可展开，预览采用与分享相同的脱敏摘要。
 *  - 顶部"导出 ZIP 并分享"按钮调用 [MuseCrashHandler.packageCrashLogsToZip]
 *    打包全部崩溃日志 + 设备信息,通过 ACTION_SEND 分享
 *  - 每条日志右侧"分享"按钮单独分享该 .txt 文件
 *
 * 分享使用独立的堆栈摘要，避免把本地预览中的原始文字附到报告。
 */
@Composable
internal fun CrashLogSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var logs by remember { mutableStateOf<List<File>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableStateOf(0) }
    var sharing by remember { mutableStateOf(false) }
    var expandedFile by remember { mutableStateOf<String?>(null) }
    var expandedContent by remember(expandedFile) { mutableStateOf<String?>(null) }

    LaunchedEffect(retry) {
        loading = true
        failed = false
        try {
            logs = withContext(Dispatchers.IO) { MuseCrashHandler.listCrashLogs(context) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w("DebugCrashLogSheet", "Could not list crash logs", e)
            failed = true
        } finally {
            loading = false
        }
    }

    val readFailed = stringResource(R.string.settings_fix_load_failed)
    LaunchedEffect(expandedFile, readFailed) {
        val selected = logs.firstOrNull { it.name == expandedFile } ?: return@LaunchedEffect
        expandedContent = withContext(Dispatchers.IO) {
            runCatching { CrashShareSummary.read(selected) }.onFailure {
                Logger.w("DebugCrashLogSheet", "Could not preview crash log", it)
            }.getOrDefault(readFailed)
        }
    }

    fun share(action: suspend () -> Unit) {
        if (sharing) return
        sharing = true
        scope.launch {
            try {
                action()
            } finally {
                sharing = false
            }
        }
    }

    MuseSelectionSheet(
        title = stringResource(R.string.debug_crash_log_title),
        onDismissRequest = onDismiss,
    ) {
        when {
            loading || failed || logs.isEmpty() -> {
                val label = when {
                    loading -> R.string.debug_loading_crash_logs
                    failed -> R.string.settings_fix_load_failed
                    else -> R.string.debug_no_crash_logs
                }
                CardGroup {
                    item(
                        headlineContent = {
                            Text(
                                stringResource(label),
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                        },
                    )
                    if (failed) {
                        item(onClick = { retry++ }, headlineContent = { Text(stringResource(R.string.common_retry)) })
                    }
                }
            }
            else -> {
                Text(
                    stringResource(R.string.debug_crash_log_count, logs.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                CardGroup {
                    logs.forEach { file ->
                        content(key = file.name) {
                            val expanded = expandedFile == file.name
                            CrashLogItem(
                                file = file,
                                expanded = expanded,
                                expandedContent = if (expanded) expandedContent else null,
                                onToggleExpand = { expandedFile = if (expanded) null else file.name },
                                onShare = if (sharing) null else { { share { shareCrashFile(context, file) } } },
                            )
                        }
                    }
                }
                CardGroup {
                    item(
                        onClick = if (sharing) null else { { share { shareCrashZip(context) } } },
                        leadingContent = { Icon(MuseIcons.share, contentDescription = null, modifier = Modifier.size(MuseIconSizes.iconMedium)) },
                        headlineContent = { Text(stringResource(R.string.debug_export_zip_and_share)) },
                    )
                }
            }
        }
    }
}

/**
 * 单条崩溃日志条目。
 *
 * 折叠时:文件名 + 大小 + 修改时间 + 分享按钮
 * 展开时:在折叠信息下方追加内联预览(等宽字体,可垂直滚动)
 */
@Composable
private fun CrashLogItem(
    file: File,
    expanded: Boolean,
    expandedContent: String?,
    onToggleExpand: () -> Unit,
    onShare: (() -> Unit)?,
) {
    val sizeStr = remember(file) { DebugFormatters.formatFileSize(file.length()) }
    val timeStr = remember(file) {
        MuseDateFormats.format(MuseDateFormats.DATE_TIME_FULL_SEC, file.lastModified(), Locale.getDefault())
    }
    Row(
        modifier = Modifier.fillMaxWidth()
            .heightIn(min = MusePaddings.touchTarget)
            .clickable(onClick = onToggleExpand)
            .padding(MusePaddings.cardInner),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
    ) {
        Icon(MuseIcons.fileText, contentDescription = null, modifier = Modifier.size(MuseIconSizes.iconMedium))
        Column(modifier = Modifier.weight(1f)) {
            Text(timeStr, style = MaterialTheme.typography.bodyMediumStrong)
            Text(
                text = file.name,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = MuseMonoFontFamily,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(
            imageVector = if (expanded) MuseIcons.chevronDown else MuseIcons.chevronRight,
            contentDescription = null,
            modifier = Modifier.size(MuseIconSizes.iconSmall),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    AnimatedVisibility(
        visible = expanded,
        enter = MuseMotion.expandFadeEnter(),
        exit = MuseMotion.expandFadeExit(),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            Text(sizeStr, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Surface(
                shape = MuseShapes.small,
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            ) {
                SelectionContainer {
                    Text(
                        text = expandedContent ?: stringResource(R.string.debug_loading),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(MusePaddings.contentGap),
                    )
                }
            }
            TextButton(onClick = { onShare?.invoke() }, enabled = onShare != null) {
                Text(stringResource(R.string.debug_share_crash_log_chooser))
            }
        }
    }
}

/**
 * 打包全部崩溃日志为 ZIP 并通过 ACTION_SEND 分享。
 *
 * ZIP 内容由 [MuseCrashHandler.packageCrashLogsToZip] 决定:device_info.txt + 各 crash-*.txt。
 * 文件位于 cacheDir(已在 file_paths.xml 中通过 cache-path 暴露给 FileProvider)。
 */
private suspend fun shareCrashZip(context: Context) {
    val result = resultOf { withContext(Dispatchers.IO) { MuseCrashHandler.packageCrashLogsToZip(context) } }
    if (result.isError) {
        Logger.w("DebugCrashLogSheet", "Could not write crash summaries")
        MuseToast.show(context.getString(R.string.debug_share_failed_no_uri))
        return
    }
    val zipFile = result.getOrNull()
    if (zipFile == null) {
        MuseToast.show(context.getString(R.string.debug_export_failed_no_crash_logs))
        return
    }
    runCatching {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            zipFile,
        )
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Mulin crash logs — ${zipFile.name}")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        ShareIntentHelper.startChooserSafely(
            context,
            intent,
            context.getString(R.string.debug_share_crash_zip_chooser),
        )
    }.onFailure {
        MuseToast.show(context.getString(R.string.debug_share_failed_no_uri))
    }
}

private suspend fun shareCrashFile(context: Context, file: File) {
    val summary = resultOf { withContext(Dispatchers.IO) { CrashShareSummary.read(file) } }
        .onError { _, _ -> Logger.w("DebugCrashLogSheet", "Could not read crash summary") }
        .getOrNull()
    if (summary == null) {
        MuseToast.show(context.getString(R.string.debug_share_failed_no_uri))
        return
    }
    val title = context.getString(R.string.debug_share_crash_log_chooser)
    ShareIntentHelper.shareTextOrFileSafely(context, "text/plain", summary, title, title)
}

/** 崩溃日志内联预览的最大字符数,避免一次性把超大堆栈读入 Compose 状态。 */
