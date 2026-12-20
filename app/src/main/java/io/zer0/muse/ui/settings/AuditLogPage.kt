package io.zer0.muse.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.core.content.FileProvider
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.audit.AuditLogEntity
import io.zer0.muse.diagnostics.CONNECTION_PROBE_ACTION
import io.zer0.muse.diagnostics.ConnectionProbe
import io.zer0.muse.data.audit.AuditLogger
import io.zer0.muse.data.audit.Ui107DataAuditActions
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseDropdown
import io.zer0.muse.ui.common.form.MuseSearchField
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.destructiveItem
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.titleSmallStrong
import io.zer0.muse.util.ShareIntentHelper
import java.io.File
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.koin.compose.koinInject
import io.zer0.muse.data.primaryLocale

/**
 * P2-4: 审计日志页 — 展示应用内关键操作日志,并支持类别筛选 / 关键词搜索 / JSON 导出。
 *
 * 结构:
 *  - 顶部 MuseTopBar(返回 + 标题 + 导出 JSON + 清空按钮)
 *  - 筛选区:类别单选和关键词搜索
 *  - LazyColumn 按需渲染，筛选和导出基于同一份快照。
 *
 * @param onBack 返回回调(由 NavHost 注入)
 */
@Composable
fun AuditLogPage(onBack: () -> Unit, onOpenProxy: (() -> Unit)? = null) {
    val auditLogger: AuditLogger = koinInject()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val localizedResources by rememberUpdatedState(LocalResources.current)

    var logs by remember { mutableStateOf<List<AuditLogEntity>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    var retry by remember { mutableStateOf(0) }
    var exportPreview by remember { mutableStateOf<List<AuditLogEntity>?>(null) }
    var exporting by remember { mutableStateOf(false) }
    var detailDialog by remember { mutableStateOf<AuditLogEntity?>(null) }
    // 清空确认弹窗
    var showClearDialog by remember { mutableStateOf(false) }
    // P2-4 增强:类别筛选 + 关键词搜索
    var selectedCategory by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedSource by rememberSaveable { mutableStateOf("") }
    var searchQuery by rememberSaveable { mutableStateOf("") }

    val locale = localizedResources.primaryLocale()
    val dateFormat = remember(locale) { SimpleDateFormat(MuseDateFormats.DATE_TIME_FULL_SEC, locale) }
    val dayFormat = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }
    val zone = ZoneId.systemDefault()

    LaunchedEffect(retry) {
        isLoading = true
        try {
            logs = auditLogger.snapshot()
            failed = false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w("AuditLogPage", "Unable to load audit records", e)
            failed = true
        } finally {
            isLoading = false
        }
    }

    // 客户端筛选:类别 + 关键词(忽略大小写,匹配 action / target / detail)
    val filteredLogs = remember(logs, selectedCategory, searchQuery, selectedSource, locale) {
        filterAuditLogs(logs, selectedCategory, searchQuery, AuditSource.entries.firstOrNull { it.name == selectedSource }) { log ->
            auditActionLabelRes(log.action)?.let { localizedResources.getString(it) } ?: log.action
        }
    }
    val logsByDay = remember(filteredLogs, zone) {
        filteredLogs.groupBy { Instant.ofEpochMilli(it.timestamp).atZone(zone).toLocalDate() }
    }

    SettingsSubPageScaffold(
        title = stringResource(R.string.settings_audit_log),
        onBack = onBack,
        headerActions = {
            MuseTactileButton(
                icon = MuseIcons.share,
                enabled = filteredLogs.isNotEmpty() && !isLoading && !failed && !clearing && !exporting,
                onClick = { exportPreview = filteredLogs },
                contentDescription = stringResource(R.string.audit_log_export),
                compact = true,
            )
        },
    ) {
        if (isLoading) {
            item { MuseSpinner(size = MuseIconSizes.iconMedium) }
        } else if (failed) {
            item {
                CardGroup {
                    item(headlineContent = { Text(stringResource(R.string.settings_fix_load_failed)) })
                    item(onClick = { retry++ }, headlineContent = { Text(stringResource(R.string.common_retry)) })
                }
            }
        } else if (logs.isEmpty()) {
            item(key = "empty") {
                Text(
                    text = stringResource(R.string.audit_log_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(MusePaddings.cardInner),
                )
            }
        } else {
            item(key = "filter_header") {
                FilterHeader(
                    selectedCategory = selectedCategory,
                    onCategorySelected = { selectedCategory = it },
                    selectedSource = selectedSource,
                    onSourceSelected = { selectedSource = it },
                    searchQuery = searchQuery,
                    onSearchQueryChanged = { searchQuery = it },
                )
            }
            // 结果计数:仅当有筛选条件时显示"显示 X 条 / 共 Y 条"
            if (selectedCategory != null || selectedSource.isNotEmpty() || searchQuery.isNotBlank()) {
                item(key = "result_count") {
                    Text(
                        text = stringResource(
                            R.string.audit_log_result_count,
                            filteredLogs.size,
                            logs.size,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = MusePaddings.tightGap),
                    )
                }
            }
            if (filteredLogs.isEmpty()) {
                // 有原始日志但筛选无匹配
                item(key = "empty_filtered") {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(vertical = MusePaddings.contentGap),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = stringResource(R.string.audit_log_no_match),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(onClick = {
                            selectedCategory = null
                            selectedSource = ""
                            searchQuery = ""
                        }) {
                            Text(stringResource(R.string.quick_notes_clear_filters))
                        }
                    }
                }
            } else {
                logsByDay.forEach { (day, entries) ->
                    item(key = "day_$day") {
                        Text(
                            text = dayFormat.format(day),
                            style = MaterialTheme.typography.titleSmallStrong,
                            modifier = Modifier.semantics { heading() }.padding(horizontal = MusePaddings.tightGap),
                        )
                    }
                    items(entries, key = { it.id }) { log ->
                        AuditLogRow(log = log, dateFormat = dateFormat, onOpen = { detailDialog = log })
                    }
                }
            }
            if (logs.isNotEmpty()) {
                item(key = "clear_history") {
                    CardGroup {
                        destructiveItem(
                            title = stringResource(R.string.audit_log_clear),
                            onClick = { showClearDialog = true },
                        )
                    }
                }
            }
        }
    }

    exportPreview?.let { entries ->
        MuseDialog(
            onDismissRequest = { exportPreview = null },
            title = stringResource(R.string.ui106_system_audit_export_preview),
            content = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        stringResource(R.string.debug_log_count, entries.size),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    val oldest = dateFormat.format(Date(entries.minOf { it.timestamp }))
                    val newest = dateFormat.format(Date(entries.maxOf { it.timestamp }))
                    if (oldest != newest) {
                        Text(oldest, style = MaterialTheme.typography.bodySmall)
                    }
                    Text(newest, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(MusePaddings.contentGap))
                    Text(
                        stringResource(R.string.ui107_system_audit_export_fields),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            },
            confirmText = stringResource(R.string.audit_log_export),
            onConfirm = {
                exportPreview = null
                exporting = true
                scope.launch {
                    try {
                        shareAuditLogsAsJson(context, entries)
                    } finally {
                        exporting = false
                    }
                }
            },
        )
    }

    // 详情弹窗:展示完整 detail JSON
    detailDialog?.let { log ->
        MuseDialog(
            onDismissRequest = { detailDialog = null },
            title = formatDialogTitle(log, dateFormat),
            content = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.Start,
                ) {
                    InfoLine(label = stringResource(R.string.audit_log_field_action), value = auditActionLabel(log))
                    InfoLine(label = stringResource(R.string.ui107_system_audit_source), value = stringResource(auditSource(log).label))
                    val authorization = when (log.action) {
                        Ui107DataAuditActions.IMPORT_PREVIEW -> R.string.ui107_system_audit_user_initiated
                        CONNECTION_PROBE_ACTION, Ui107DataAuditActions.LOCAL_BACKUP, Ui107DataAuditActions.IMPORT_APPLY ->
                            R.string.ui107_system_audit_user_confirmed
                        else -> null
                    }
                    if (authorization != null) {
                        InfoLine(
                            label = stringResource(R.string.ui107_system_audit_authorization),
                            value = stringResource(authorization),
                        )
                    }
                    val categoryLabel = when (log.category) {
                        "api_call" -> stringResource(R.string.audit_log_category_api)
                        "user_action" -> stringResource(R.string.audit_log_category_user)
                        "auth" -> stringResource(R.string.audit_log_category_auth)
                        "system" -> stringResource(R.string.audit_log_category_system)
                        "agent_run" -> stringResource(R.string.audit_log_category_agent)
                        else -> log.category
                    }
                    InfoLine(label = stringResource(R.string.ui106_system_audit_category), value = categoryLabel)
                    if (log.target.isNotBlank()) {
                        InfoLine(
                            label = stringResource(R.string.audit_log_field_target),
                            value = auditTargetLabel(log),
                        )
                    }
                    InfoLine(
                        label = stringResource(R.string.audit_log_field_result),
                        value = stringResource(
                            if (log.success) R.string.audit_log_result_ok else R.string.audit_log_result_fail,
                        ),
                    )
                    if (log.detail.isNotBlank() && log.detail != "{}") {
                        Spacer(Modifier.height(MusePaddings.contentGap))
                        Text(
                            text = stringResource(R.string.audit_log_field_detail),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(MusePaddings.tightGap))
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = MuseShapes.small,
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        ) {
                            SelectionContainer {
                                Text(
                                    text = prettyJson(log.detail),
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(MusePaddings.contentGap),
                                )
                            }
                        }
                    }
                    if (log.action == CONNECTION_PROBE_ACTION && onOpenProxy != null) {
                        TextButton(onClick = {
                            detailDialog = null
                            onOpenProxy()
                        }) { Text(stringResource(R.string.proxy_title)) }
                    }
                }
            },
            confirmText = stringResource(R.string.common_confirm),
            onConfirm = { detailDialog = null },
            dismissText = null,
        )
    }

    // 清空确认弹窗
    if (showClearDialog) {
        MuseDialog(
            onDismissRequest = { showClearDialog = false },
            title = stringResource(R.string.audit_log_clear),
            content = {
                Text(
                    text = stringResource(R.string.audit_log_clear_confirm),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            },
            confirmText = stringResource(R.string.audit_log_clear),
            confirmEnabled = !clearing,
            onConfirm = {
                if (!clearing) {
                    clearing = true
                    scope.launch {
                        try {
                            auditLogger.clearAll()
                            logs = emptyList()
                            selectedCategory = null
                            selectedSource = ""
                            searchQuery = ""
                            showClearDialog = false
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            MuseToast.show(localizedResources.getString(R.string.settings_fix_clear_failed))
                        } finally {
                            clearing = false
                        }
                    }
                }
            },
            destructive = true,
        )
    }
}

@Composable
private fun FilterHeader(
    selectedCategory: String?,
    onCategorySelected: (String?) -> Unit,
    selectedSource: String,
    onSourceSelected: (String) -> Unit,
    searchQuery: String,
    onSearchQueryChanged: (String) -> Unit,
) {
    val categories = remember {
        listOf(
            null to R.string.common_all,
            "api_call" to R.string.audit_log_category_api,
            "user_action" to R.string.audit_log_category_user,
            "auth" to R.string.audit_log_category_auth,
            "system" to R.string.audit_log_category_system,
            // F-08: Agent 运行收据(工具执行状态机记录)
            "agent_run" to R.string.audit_log_category_agent,
        )
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = MusePaddings.tightGap),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
    ) {
        MuseSearchField(
            query = searchQuery,
            onQueryChange = onSearchQueryChanged,
            placeholder = stringResource(R.string.audit_log_search_hint),
        )
        MuseDropdown(
            label = stringResource(R.string.ui107_system_audit_source),
            value = selectedSource,
            onValueChange = onSourceSelected,
            options = listOf("" to stringResource(R.string.common_all)) +
                AuditSource.entries.map { it.name to stringResource(it.label) },
        )
        MuseDropdown(
            label = stringResource(R.string.ui106_system_audit_category),
            value = selectedCategory.orEmpty(),
            onValueChange = { onCategorySelected(it.takeIf(String::isNotEmpty)) },
            options = categories.map { (category, label) -> category.orEmpty() to stringResource(label) },
        )
    }
}

/**
 * 单条审计日志的行视图。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AuditLogRow(log: AuditLogEntity, dateFormat: SimpleDateFormat, onOpen: () -> Unit) {
    Surface(
        shape = MuseShapes.extraLarge,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth().clip(MuseShapes.extraLarge).combinedClickable(onClick = onOpen, onLongClick = onOpen),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = MusePaddings.touchTarget)
                .padding(MusePaddings.cardInner),
            horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val icon = when (log.category) {
                "api_call" -> MuseIcons.code
                "user_action" -> MuseIcons.user
                "auth" -> MuseIcons.lock
                "agent_run" -> MuseIcons.activity
                else -> MuseIcons.computer
            }
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(MuseIconSizes.iconMedium),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = auditActionLabel(log),
                    style = MaterialTheme.typography.titleSmallStrong,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (log.target.isNotBlank()) {
                    Text(
                        text = auditTargetLabel(log),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = dateFormat.format(Date(log.timestamp)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                imageVector = if (log.success) MuseIcons.check else MuseIcons.x,
                contentDescription = stringResource(
                    if (log.success) R.string.audit_log_result_ok else R.string.audit_log_result_fail,
                ),
                tint = if (log.success) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                modifier = Modifier.size(MuseIconSizes.iconSmall),
            )
            Icon(
                MuseIcons.chevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(MuseIconSizes.iconSmall),
            )
        }
    }
}

/** 详情弹窗中的键值对行。 */
@Composable
private fun InfoLine(label: String, value: String) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = MusePaddings.tightGap),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.tinyGap),
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

/** 详情弹窗标题(时间 + action)。 */
private fun formatDialogTitle(log: AuditLogEntity, dateFormat: SimpleDateFormat): String {
    return dateFormat.format(Date(log.timestamp))
}

/**
 * 把紧凑的 JSON 字符串格式化为带缩进的可读形式。
 *
 * 用极简状态机解析,避免引入额外 JSON 库依赖。输入非合法 JSON 时原样返回。
 */
private fun prettyJson(json: String): String {
    if (json.isBlank()) return ""
    val builder = StringBuilder(json.length * 2)
    var indent = 0
    var inString = false
    var escaped = false
    for (ch in json) {
        if (inString) {
            builder.append(ch)
            if (escaped) {
                escaped = false
            } else if (ch == '\\') {
                escaped = true
            } else if (ch == '"') {
                inString = false
            }
            continue
        }
        when (ch) {
            '"' -> {
                inString = true
                builder.append(ch)
            }
            '{', '[' -> {
                builder.append(ch)
                indent++
                builder.append('\n').append("  ".repeat(indent))
            }
            '}', ']' -> {
                indent = (indent - 1).coerceAtLeast(0)
                builder.append('\n').append("  ".repeat(indent)).append(ch)
            }
            ',' -> {
                builder.append(ch)
                builder.append('\n').append("  ".repeat(indent))
            }
            ':' -> {
                builder.append(": ")
            }
            ' ', '\t', '\n', '\r' -> {
                // 跳过原有空白,用我们的格式替代
            }
            else -> {
                builder.append(ch)
            }
        }
    }
    return builder.toString()
}

/**
 * 把筛选后的日志列表导出为 JSON 文件并通过 ACTION_SEND 分享。
 *
 * 共享摘要字段为编号、时间、来源、动作与结果。
 * 文件位于 cacheDir(已在 file_paths.xml 中通过 cache-path 暴露给 FileProvider)。
 */
private suspend fun shareAuditLogsAsJson(context: android.content.Context, logs: List<AuditLogEntity>) {
    if (logs.isEmpty()) {
        MuseToast.show(context.getString(R.string.audit_log_export_empty))
        return
    }
    try {
        val exportFile = withContext(Dispatchers.IO) {
            File.createTempFile("audit_logs_export_", ".json", context.cacheDir).apply {
                bufferedWriter().use { writer ->
                    writeAuditJson(logs, writer)
                }
            }
        }
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            exportFile,
        )
        val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "application/json"
            putExtra(android.content.Intent.EXTRA_STREAM, uri)
            putExtra(
                android.content.Intent.EXTRA_SUBJECT,
                context.getString(R.string.audit_log_export_subject, logs.size),
            )
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        ShareIntentHelper.startChooserSafely(
            context,
            intent,
            context.getString(R.string.audit_log_export_chooser),
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        MuseToast.show(context.getString(R.string.audit_log_export_failed))
    }
}

/**
 * 目标常常是 uuid：整串贴在一行里既挤又读不出名堂，截到短前缀就够定位了。
 * 非 uuid 的目标（工具名、路径）原样显示。
 */
private val uuidTargetPattern = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

internal fun auditTargetDisplay(target: String): String = if (uuidTargetPattern.matches(target)) "${target.take(8)}…" else target

internal fun filterAuditLogs(
    logs: List<AuditLogEntity>,
    category: String?,
    query: String,
    source: AuditSource? = null,
    actionLabel: (AuditLogEntity) -> String = { it.action },
): List<AuditLogEntity> {
    val needle = query.trim()
    if (category == null && source == null && needle.isEmpty()) return logs
    return logs.filter { log ->
        (category == null || category == log.category) && (source == null || source == auditSource(log)) &&
            (
                needle.isEmpty() || log.action.contains(needle, ignoreCase = true) ||
                    actionLabel(log).contains(needle, ignoreCase = true) ||
                    log.target.contains(needle, ignoreCase = true) || log.detail.contains(needle, ignoreCase = true)
                )
    }
}

internal fun writeAuditJson(logs: List<AuditLogEntity>, writer: java.io.Writer) {
    val isoFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.getDefault())
    writer.write("[")
    logs.forEachIndexed { index, log ->
        if (index > 0) writer.write(",")
        writer.write(
            buildJsonObject {
                put("id", log.id)
                put("timestamp", log.timestamp)
                put("iso_time", isoFormat.format(Date(log.timestamp)))
                put("source", auditSource(log).name)
                put("action", log.action.takeIf { it in exportedAuditActions } ?: "other")
                put("success", log.success)
            }.toString(),
        )
    }
    writer.write("]")
}

internal enum class AuditSource(val label: Int) {
    DATA(R.string.ui107_system_audit_data),
    TOOLS(R.string.ui107_system_audit_tools),
    SYSTEM(R.string.audit_log_category_system),
    OTHER(R.string.ui107_system_audit_other),
}

private val dataAuditActions = setOf("export_session", "soft_delete_session")
private val toolAuditActions = setOf("approve_tool", "tool_auto_review", "autonomous_accessibility_run", "tool_policy_change")

internal fun auditSource(log: AuditLogEntity): AuditSource = when {
    log.action.startsWith("backup_") || log.action.startsWith("restore_") ||
        log.action.startsWith("import_") || log.action in dataAuditActions -> AuditSource.DATA
    log.category == "agent_run" || log.action in toolAuditActions -> AuditSource.TOOLS
    log.category == "system" -> AuditSource.SYSTEM
    else -> AuditSource.OTHER
}

private val exportedAuditActions = dataAuditActions + toolAuditActions + setOf(
    CONNECTION_PROBE_ACTION, "add_provider", "update_provider", "delete_provider", "send_message",
    "anr_detected", "backup_create", "restore_backup", "import_apply",
    Ui107DataAuditActions.LOCAL_BACKUP, Ui107DataAuditActions.IMPORT_PREVIEW, Ui107DataAuditActions.IMPORT_APPLY,
)

@Composable
private fun auditActionLabel(log: AuditLogEntity): String =
    auditActionLabelRes(log.action)?.let { stringResource(it) } ?: log.action

private fun auditActionLabelRes(action: String): Int? = when (action) {
    CONNECTION_PROBE_ACTION -> R.string.proxy_test_action
    Ui107DataAuditActions.LOCAL_BACKUP -> R.string.ui107_backup_create_snapshot
    Ui107DataAuditActions.IMPORT_PREVIEW -> R.string.ui107_system_audit_preview_import
    Ui107DataAuditActions.IMPORT_APPLY -> R.string.ui107_system_audit_apply_import
    "tool_policy_change" -> R.string.audit04_approval_policy_changed
    else -> null
}

@Composable
private fun auditTargetLabel(log: AuditLogEntity): String {
    if (log.action == CONNECTION_PROBE_ACTION) {
        ConnectionProbe.Route.entries.firstOrNull { it.name == log.target }?.let { return connectionRouteLabel(it) }
    }
    return auditTargetDisplay(log.target)
}
