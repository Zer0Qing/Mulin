package io.zer0.muse.ui.debug

// ST-01 → ST-09: 错误态覆盖说明(上一轮"本页无需错误态"结论过窄,已补齐)。
//  - 日志列表:数据源 DebugLogStore.getAll() 为纯内存读取(buffer.toList()),轮询无 DB/网络可失败步骤,
//    因此列表本身不设 loading/error 分支;
//  - 数据库完整性面板(DbIntegritySheet):数据源 IntegrityChecker.getLatestStatus() 为 Room 查询,
//    会抛异常 → 该面板统一 MuseLoadingState + MuseErrorStateBox(失败可重试);
//  - 导出失败:DebugLogStore.exportToFile(filteredLogs) 返回 null 时 toast(debug_export_failed_no_logs),
//    FileProvider.getUriForFile 失败也 toast(debug_export_failed_no_uri)。

import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import io.zer0.muse.R
import io.zer0.muse.data.stats.DbIntegrityLogEntity
import io.zer0.muse.data.stats.IntegrityChecker
import io.zer0.muse.debug.DebugLogEntry
import io.zer0.muse.debug.DebugLogStore
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseDropdown
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.destructiveItem
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseStatusColors
import io.zer0.muse.ui.theme.labelSmallEmphasis
import io.zer0.muse.ui.theme.statusColors
import io.zer0.muse.ui.theme.tiny
import io.zer0.muse.util.ShareIntentHelper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/**
 * 调试日志页 — 支持查看、过滤、导出。
 *
 * 功能:
 *  - 顶部保留跟随控制，日志工具集中在更多面板
 *  - 过滤器行:等级下拉(ALL/ERROR/WARN/INFO/DEBUG) + Tag 搜索 + 关键字搜索
 *  - 主体 LazyColumn 展示日志,每条可展开查看完整消息 + stack trace
 *  - 自动滚动到底部(最新日志);新日志到达时若用户在底部则继续跟随,
 *    否则停在原位置;暂停按钮可冻结滚动
 *
 * 数据源:[DebugLogStore.getAll] 每 500ms 轮询一次。日志由 [Logger.sink] 推送。
 *
 * @param onBack 返回回调(由 NavHost 注入)
 */
@Composable
fun DebugScreen(
    onBack: () -> Unit,
    onOpenDiagnostics: (() -> Unit)? = null,
    onOpenProxy: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val exportScope = rememberCoroutineScope()
    val localizedResources = LocalResources.current

    // ── 过滤器状态 ───────────────────────────────────────────────────────
    // 等级过滤:ALL 表示不过滤;其余值与 DebugLogStore.LEVELS 对齐
    var levelFilter by rememberSaveable { mutableStateOf("ALL") }
    var tagQuery by rememberSaveable { mutableStateOf("") }
    var keywordQuery by rememberSaveable { mutableStateOf("") }

    var paused by rememberSaveable { mutableStateOf(false) }
    val listState = rememberLazyListState()
    var followTail by remember { mutableStateOf(true) }

    var allLogs by remember { mutableStateOf(DebugLogStore.getAll()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(500)
            val latest = DebugLogStore.getAll()
            if (latest != allLogs) {
                // Measure against the previous snapshot before the new entries extend the list.
                followTail = !listState.canScrollForward
                allLogs = latest
            }
        }
    }

    // 应用过滤器(在 Composable 侧做,避免 DebugLogStore 维护过滤状态)
    val filteredLogs by remember(levelFilter, tagQuery, keywordQuery, allLogs, localizedResources) {
        derivedStateOf {
            val tagTrim = tagQuery.trim()
            val kwTrim = keywordQuery.trim()
            allLogs.asSequence()
                .filter { levelFilter == "ALL" || it.level == levelFilter }
                .filter { tagTrim.isEmpty() || it.tag.contains(tagTrim, ignoreCase = true) }
                .filter {
                    kwTrim.isEmpty() ||
                        it.message.contains(kwTrim, ignoreCase = true) ||
                        it.localizedMessage(localizedResources).contains(kwTrim, ignoreCase = true) ||
                        (it.throwable?.contains(kwTrim, ignoreCase = true) == true)
                }
                .toList()
        }
    }

    LaunchedEffect(filteredLogs.lastOrNull()?.id) {
        if (!paused && followTail && filteredLogs.isNotEmpty()) {
            listState.scrollToItem(filteredLogs.lastIndex)
        }
    }

    // ── 清空确认弹窗 ───────────────────────────────────────────────────
    var showClearDialog by remember { mutableStateOf(false) }
    if (showClearDialog) {
        MuseDialog(
            onDismissRequest = { showClearDialog = false },
            title = stringResource(R.string.debug_clear_logs_title),
            content = { Text(stringResource(R.string.settings_fix_debug_clear, DebugLogStore.size())) },
            confirmText = stringResource(R.string.common_clear),
            destructive = true, // ST-02: 清空日志为不可撤销操作,确认按钮用 error 红色
            onConfirm = {
                DebugLogStore.clear()
                allLogs = emptyList()
                showClearDialog = false
                MuseToast.show(localizedResources.getString(R.string.settings_fix_debug_cleared))
            },
            onDismiss = { showClearDialog = false },
        )
    }

    // ── 展开状态:记录当前展开的 entry(用 timestamp+tag+message 作 key,简单近似唯一) ──
    var expandedKey by rememberSaveable { mutableStateOf<String?>(null) }

    // ── 崩溃日志面板(P1-4:把 MuseCrashHandler 已有但未 UI 化的崩溃日志列表/导出能力透出)
    //  - 入口:MuseTopBar 上的 History 图标
    //  - 面板内列出 listCrashLogs() 全部崩溃日志文件,可展开查看内容、单条分享、一键打包 ZIP 分享
    var showCrashSheet by remember { mutableStateOf(false) }
    if (showCrashSheet) {
        CrashLogSheet(onDismiss = { showCrashSheet = false })
    }

    // ── 本地数据分析面板(P3-2:把 LocalAnalyticsTracker 已采集但未 UI 化的指标透出)
    //  - 入口:MuseTopBar 上的 Analytics 图标
    //  - 面板内展示 DAU/MAU/总会话/总消息/启动次数/崩溃率 + D1/D7/D30 留存 + 功能使用 Top 10
    var showAnalyticsSheet by remember { mutableStateOf(false) }
    if (showAnalyticsSheet) {
        AnalyticsSheet(onDismiss = { showAnalyticsSheet = false })
    }

    // ── 数据库完整性面板(P3-3:把 IntegrityChecker 已有但未 UI 化的完整性检查结果透出)
    //  - 入口:MuseTopBar 上的 HealthAndSafety 图标
    //  - 面板内展示最近一次完整性检查结果(状态 / DB 大小 / 时间)+ "立即检查"按钮
    var showDbIntegritySheet by remember { mutableStateOf(false) }
    if (showDbIntegritySheet) {
        DbIntegritySheet(onDismiss = { showDbIntegritySheet = false })
    }

    ScaffoldLayout(
        levelFilter = levelFilter,
        onLevelChange = { levelFilter = it },
        tagQuery = tagQuery,
        onTagChange = { tagQuery = it },
        keywordQuery = keywordQuery,
        onKeywordChange = { keywordQuery = it },
        paused = paused,
        onTogglePause = {
            paused = !paused
            if (!paused && filteredLogs.isNotEmpty()) {
                val lastIndex = filteredLogs.lastIndex
                exportScope.launch { listState.scrollToItem(lastIndex) }
            }
        },
        onClear = { showClearDialog = true },
        onShowCrashLogs = { showCrashSheet = true },
        onShowAnalytics = { showAnalyticsSheet = true },
        onShowDbIntegrity = { showDbIntegritySheet = true },
        // v1.0.4 (P3-7): 一键复制当前过滤后的日志到剪贴板(纯文本),便于内测用户粘贴反馈
        onCopy = {
            if (filteredLogs.isEmpty()) {
                MuseToast.show(localizedResources.getString(R.string.debug_no_logs_to_copy))
            } else {
                val text = buildString {
                    filteredLogs.forEach { entry ->
                        append(entry.formatLine())
                        append('\n')
                    }
                }
                val copied = runCatching {
                    val clipboard = checkNotNull(context.getSystemService(android.content.ClipboardManager::class.java))
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Mulin Debug Log", text))
                }.isSuccess
                MuseToast.show(
                    if (copied) {
                        localizedResources.getString(R.string.debug_logs_copied_toast, filteredLogs.size)
                    } else {
                        localizedResources.getString(R.string.chat_copy_failed)
                    },
                )
            }
        },
        onExport = {
            val snapshot = filteredLogs
            exportScope.launch {
                val file = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    DebugLogStore.exportToFile(snapshot)
                }
                if (file == null) {
                    MuseToast.show(localizedResources.getString(R.string.debug_export_failed_no_logs))
                } else {
                    val uri = runCatching {
                        FileProvider.getUriForFile(
                            context,
                            "${context.packageName}.fileprovider",
                            file,
                        )
                    }.getOrNull()
                    if (uri == null) {
                        MuseToast.show(localizedResources.getString(R.string.debug_export_failed_no_uri))
                    } else {
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        ShareIntentHelper.startChooserSafely(
                            context,
                            intent,
                            localizedResources.getString(R.string.debug_share_log_chooser),
                        )
                    }
                }
            }
        },
        logs = filteredLogs,
        hasLogs = allLogs.isNotEmpty(),
        listState = listState,
        expandedKey = expandedKey,
        onToggleExpand = { key -> expandedKey = if (expandedKey == key) null else key },
        onOpenDiagnostics = onOpenDiagnostics,
        onOpenProxy = onOpenProxy,
        onBack = onBack,
    )
}

/**
 * Scaffold 包装 — 把状态从主 Composable 抽离,使布局可预览/可测试。
 *
 * 单独 private 是因为外部无需直接调用。
 */
@Composable
private fun ScaffoldLayout(
    levelFilter: String,
    onLevelChange: (String) -> Unit,
    tagQuery: String,
    onTagChange: (String) -> Unit,
    keywordQuery: String,
    onKeywordChange: (String) -> Unit,
    paused: Boolean,
    onTogglePause: () -> Unit,
    onClear: () -> Unit,
    onShowCrashLogs: () -> Unit,
    onShowAnalytics: () -> Unit,
    onShowDbIntegrity: () -> Unit,
    onCopy: () -> Unit,
    onExport: () -> Unit,
    logs: List<DebugLogEntry>,
    hasLogs: Boolean,
    listState: androidx.compose.foundation.lazy.LazyListState,
    expandedKey: String?,
    onToggleExpand: (String) -> Unit,
    onOpenDiagnostics: (() -> Unit)?,
    onOpenProxy: (() -> Unit)?,
    onBack: () -> Unit,
) {
    var showFilters by rememberSaveable { mutableStateOf(false) }
    var showActions by rememberSaveable { mutableStateOf(false) }
    val moreLabel = stringResource(R.string.agent_screen_more_actions)
    val filterLabel = stringResource(R.string.ui106_system_log_filters)
    val filtered = levelFilter != "ALL" || tagQuery.isNotBlank() || keywordQuery.isNotBlank()

    Column(
        modifier = Modifier.fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .navigationBarsPadding()
            .imePadding(),
    ) {
        MuseTopBar(
            title = stringResource(R.string.debug_screen_title),
            onBack = onBack,
            actions = {
                MuseTactileButton(
                    icon = if (paused) MuseIcons.play else MuseIcons.pause,
                    onClick = onTogglePause,
                    contentDescription = stringResource(
                        if (paused) R.string.debug_cd_resume_follow else R.string.debug_cd_pause_follow,
                    ),
                )
                MuseTactileButton(
                    icon = MuseIcons.moreHorizontal,
                    onClick = { showActions = true },
                    contentDescription = moreLabel,
                )
            },
        )
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = MusePaddings.screen),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                MuseTextField(
                    value = keywordQuery,
                    onValueChange = onKeywordChange,
                    modifier = Modifier.weight(1f),
                    label = { Text(stringResource(R.string.debug_keyword_label)) },
                    leadingIcon = { Icon(MuseIcons.search, contentDescription = null) },
                    singleLine = true,
                )
                MuseTactileButton(
                    icon = MuseIcons.filter,
                    onClick = { showFilters = true },
                    contentDescription = filterLabel,
                )
            }
            val countLabel = stringResource(R.string.debug_log_count, logs.size)
            val status = buildList {
                add(countLabel)
                if (levelFilter != "ALL") add(levelFilter)
                if (tagQuery.isNotBlank()) add(tagQuery)
            }.joinToString(" · ")
            Text(
                text = status + if (paused) stringResource(R.string.debug_log_count_paused_suffix) else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                horizontal = MusePaddings.screen,
                vertical = MusePaddings.contentGap,
            ),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
        ) {
            if (logs.isEmpty()) {
                item(key = "empty") {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(vertical = MusePaddings.sectionGap),
                        verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = stringResource(
                                if (filtered && hasLogs) R.string.ui106_system_log_no_match else R.string.debug_empty_title,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (filtered && hasLogs) {
                            MuseCapsuleButton(
                                text = stringResource(R.string.quick_notes_clear_filters),
                                onClick = {
                                    onLevelChange("ALL")
                                    onTagChange("")
                                    onKeywordChange("")
                                },
                                fillWidth = false,
                            )
                        }
                    }
                }
            }
            items(logs, key = { it.id }) { entry ->
                val entryKey = entry.id.toString()
                LogEntryItem(
                    entry = entry,
                    expanded = expandedKey == entryKey,
                    onClick = { onToggleExpand(entryKey) },
                    highlight = keywordQuery.trim(),
                    onOpenProxy = onOpenProxy?.takeIf { entry.tag == "ConnectionProbe" },
                )
            }
        }
    }

    if (showFilters) {
        MuseSelectionSheet(title = filterLabel, onDismissRequest = { showFilters = false }) {
            MuseDropdown(
                value = levelFilter,
                onValueChange = onLevelChange,
                label = stringResource(R.string.debug_level_label),
                options = listOf("ALL" to stringResource(R.string.common_all)) + DebugLogStore.LEVELS.map { it to it },
                modifier = Modifier.fillMaxWidth(),
            )
            MuseTextField(
                value = tagQuery,
                onValueChange = onTagChange,
                label = { Text(stringResource(R.string.ui106_system_log_tag)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    if (showActions) {
        MuseSelectionSheet(title = moreLabel, onDismissRequest = { showActions = false }) {
            val actions = listOfNotNull(
                onOpenDiagnostics?.let { Triple(R.string.settings_screen_diagnostics, MuseIcons.activity, it) },
                Triple(R.string.debug_cd_crash_logs, MuseIcons.alertTriangle, onShowCrashLogs),
                Triple(R.string.debug_cd_db_integrity, MuseIcons.shieldCheck, onShowDbIntegrity),
                Triple(R.string.debug_cd_analytics, MuseIcons.chartLine, onShowAnalytics),
                Triple(R.string.common_copy, MuseIcons.copy, onCopy),
                Triple(R.string.debug_cd_export, MuseIcons.share, onExport),
            )
            CardGroup {
                actions.forEach { (label, icon, action) ->
                    item(
                        key = label,
                        onClick = {
                            showActions = false
                            action()
                        },
                        leadingContent = { Icon(icon, contentDescription = null, modifier = Modifier.size(MuseIconSizes.iconMedium)) },
                        headlineContent = { Text(stringResource(label)) },
                    )
                }
            }
            val clearLabel = stringResource(R.string.common_clear)
            CardGroup {
                destructiveItem(
                    title = clearLabel,
                    onClick = {
                        showActions = false
                        onClear()
                    },
                )
            }
        }
    }
}

/**
 * 单条日志条目。点击切换展开/折叠。
 *
 * 展开后显示完整消息(无 maxLines)和 throwable stack trace(若有)。
 * 折叠时消息最多 2 行,末尾省略号。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LogEntryItem(
    entry: DebugLogEntry,
    expanded: Boolean,
    onClick: () -> Unit,
    // v1.0.4 (P3-7): 关键字高亮 — 非空时在 message 中以黄色背景高亮所有匹配子串
    highlight: String = "",
    onOpenProxy: (() -> Unit)? = null,
) {
    val timeStr = remember(entry.timestamp) {
        MuseDateFormats.format(MuseDateFormats.TIME_WITH_MILLIS, entry.timestamp, Locale.US)
    }
    // v1.0.52: 语义状态色替代硬编码,深色模式自动切亮档
    val statusColors = MaterialTheme.statusColors
    val onSurfaceColor = MaterialTheme.colorScheme.onSurface
    val levelColor = remember(entry.level, statusColors) { levelColor(entry.level, statusColors) }
    // v1.0.4 (P3-7): 把 message 构建为带高亮的 AnnotatedString
    val message = entry.localizedMessage(LocalResources.current)
    val messageAnnotated = remember(message, highlight, statusColors, onSurfaceColor) {
        buildAnnotatedString {
            if (highlight.isEmpty()) {
                append(message)
                return@buildAnnotatedString
            }
            // 大小写不敏感查找:遍历所有匹配位置,用 yellow background + black text 高亮
            val text = message
            var idx = 0
            while (idx < text.length) {
                val hit = text.indexOf(highlight, startIndex = idx, ignoreCase = true)
                if (hit < 0) {
                    append(text.substring(idx))
                    break
                }
                if (hit > idx) append(text.substring(idx, hit))
                pushStyle(
                    androidx.compose.ui.text.SpanStyle(
                        background = statusColors.highlight,
                        color = onSurfaceColor,
                    ),
                )
                append(text.substring(hit, hit + highlight.length))
                pop()
                idx = hit + highlight.length
            }
        }
    }

    Surface(
        shape = MuseShapes.extraLarge,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth().heightIn(min = MusePaddings.touchTarget).clickable(
            onClickLabel = stringResource(
                if (expanded) R.string.common_close else R.string.ui106_system_log_detail,
            ),
            onClick = onClick,
        ),
    ) {
        Column(modifier = Modifier.padding(MusePaddings.cardInner)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = messageAnnotated,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = if (expanded) Int.MAX_VALUE else 2,
                    overflow = if (expanded) TextOverflow.Visible else TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = if (expanded) MuseIcons.chevronDown else MuseIcons.chevronRight,
                    contentDescription = null,
                    modifier = Modifier.size(MuseIconSizes.iconSmall),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(MusePaddings.tightGap))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
            ) {
                LevelChip(level = entry.level, color = levelColor)
                Text(timeStr, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(entry.tag, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (expanded && onOpenProxy != null) {
                TextButton(onClick = onOpenProxy) { Text(stringResource(R.string.proxy_title)) }
            }
            // 展开后:throwable stack trace(若有)
            AnimatedVisibility(
                visible = expanded && !entry.throwable.isNullOrEmpty(),
                enter = MuseMotion.expandFadeEnter(),
                exit = MuseMotion.expandFadeExit(),
            ) {
                Column {
                    Spacer(Modifier.height(MusePaddings.contentGap))
                    Surface(
                        shape = MuseShapes.small,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        SelectionContainer {
                            Text(
                                text = entry.throwable.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .padding(MusePaddings.contentGap)
                                    .horizontalScroll(rememberScrollState()),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 完整级别名称便于区分日志状态。
 *
 * 颜色约定:ERROR 红 / WARN 橙 / INFO 蓝 / DEBUG 灰。
 */
@Composable
private fun LevelChip(level: String, color: Color) {
    Surface(
        shape = MuseShapes.tiny,
        color = color.copy(alpha = 0.18f),
    ) {
        Text(
            text = level,
            style = MaterialTheme.typography.labelSmallEmphasis,
            color = color,
            modifier = Modifier.padding(MusePaddings.tightGap),
        )
    }
}

/**
 * 把等级字符串映射为展示颜色。
 *
 * v1.0.52: 颜色来源改为 [MuseStatusColors](由 Composable 调用方从主题读取后传入),
 * 深色模式自动使用亮档色,避免深底上深红/深蓝不可读。
 */
private fun levelColor(level: String, colors: MuseStatusColors): Color {
    return when (level) {
        DebugLogStore.LEVEL_ERROR -> colors.error
        DebugLogStore.LEVEL_WARN -> colors.warning
        DebugLogStore.LEVEL_INFO -> colors.info
        DebugLogStore.LEVEL_DEBUG -> colors.neutral
        else -> colors.neutral
    }
}

// ════════════════════════════════════════════════════════════════════════════

// ════════════════════════════════════════════════════════════════════════════
// P3-3:数据库完整性面板 — 把 IntegrityChecker 已有但未 UI 化的检查结果透出
//
//  数据源:IntegrityChecker.getLatestStatus() → DbIntegrityLogEntity?
//  触发检查:IntegrityChecker.checkAndLog() → Boolean(同步等待结果)
//  落盘:每次检查结果写入 db_integrity_log 表,自动保留最近 30 条
// ════════════════════════════════════════════════════════════════════════════

/**
 * 数据库完整性底部面板。
 *
 * 展示内容:
 *  - 最近一次检查结果:状态(ok / error)+ DB 大小 + 检查时间 + 详情
 *  - "立即检查"按钮:触发 [IntegrityChecker.checkAndLog],显示 loading + 结果
 *  - 异常状态显示备份提示(引导用户从自动备份恢复)
 *
 * ST-09: 该面板是 DebugScreen 内唯一的可失败数据源(Room 查询),
 * 因此加载态统一 [MuseLoadingState],读取失败统一 [MuseErrorStateBox] + 重试按钮。
 */
@Composable
private fun DbIntegritySheet(onDismiss: () -> Unit) {
    val checker: IntegrityChecker = koinInject()
    val scope = rememberCoroutineScope()
    val localizedResources = LocalResources.current

    var latest by remember { mutableStateOf<DbIntegrityLogEntity?>(null) }
    var loading by remember { mutableStateOf(true) }
    var checking by remember { mutableStateOf(false) }
    // ST-09: 读取失败原因 + 重试键(重试时 key 变化触发重跑 LaunchedEffect)
    var loadError by remember { mutableStateOf<String?>(null) }
    var reloadKey by remember { mutableStateOf(0) }
    val dateFormat = remember { SimpleDateFormat(MuseDateFormats.DATE_TIME_FULL_SEC, Locale.getDefault()) }

    // 打开时拉一次最近状态(失败给可读原因 + 重试,不再裸转圈/静默)
    LaunchedEffect(reloadKey) {
        loading = true
        loadError = null
        try {
            latest = checker.getLatestStatus()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            loadError = e.message?.take(120)
                ?: localizedResources.getString(R.string.common_load_failed)
        } finally {
            loading = false
        }
    }

    MuseBottomSheet(onDismissRequest = onDismiss) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.debug_db_integrity_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
                // LAYOUT-01: Row 内文本取宽 + 限行，防放大字号下逐字换行
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Spacer(Modifier.height(MusePaddings.contentGap))

        when {
            loading -> {
                // ST-09: 统一加载态组件(替代裸 Text "正在加载")
                MuseLoadingState(message = stringResource(R.string.debug_loading_db_integrity))
            }
            loadError != null -> {
                // ST-09: 读取失败 → 可读原因 + 重试
                MuseErrorStateBox(
                    message = loadError.orEmpty(),
                    onRetry = {
                        loadError = null
                        reloadKey++
                    },
                )
            }
            else -> {
                latest?.let { entity ->
                    val isOk = entity.status.equals("ok", ignoreCase = true)
                    // ── 状态卡片:圆形图标 + 状态文字 + DB 大小 + 检查时间 ────────
                    Surface(
                        shape = MuseShapes.large,
                        color = if (isOk) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
                        } else {
                            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.4f)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(MusePaddings.screen),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Surface(
                                shape = androidx.compose.foundation.shape.CircleShape,
                                color = if (isOk) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.error
                                },
                                modifier = Modifier.size(40.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = if (isOk) {
                                            MuseIcons.check
                                        } else {
                                            MuseIcons.x
                                        },
                                        contentDescription = null,
                                        tint = if (isOk) {
                                            MaterialTheme.colorScheme.onPrimary
                                        } else {
                                            MaterialTheme.colorScheme.onError
                                        },
                                        modifier = Modifier.size(24.dp),
                                    )
                                }
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (isOk) {
                                        stringResource(R.string.debug_db_status_ok)
                                    } else {
                                        stringResource(R.string.debug_db_status_error)
                                    },
                                    style = MaterialTheme.typography.titleMedium,
                                    color = if (isOk) {
                                        MaterialTheme.colorScheme.onSurface
                                    } else {
                                        MaterialTheme.colorScheme.error
                                    },
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = stringResource(
                                        R.string.debug_db_size_label,
                                        DebugFormatters.formatFileSize(entity.dbSizeBytes),
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = stringResource(
                                        R.string.debug_db_check_time_label,
                                        dateFormat.format(Date(entity.checkedAt)),
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    // ── 异常时显示详情 + 备份提示 ─────────────────────────────
                    if (!isOk) {
                        Spacer(Modifier.height(MusePaddings.contentGap))
                        Surface(
                            shape = MuseShapes.small,
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = entity.details.takeIf { it.isNotBlank() }
                                    ?: stringResource(R.string.debug_no_details),
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                ),
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier
                                    .padding(MusePaddings.contentGap)
                                    .heightIn(max = 160.dp)
                                    .verticalScroll(rememberScrollState()),
                            )
                        }
                        Spacer(Modifier.height(MusePaddings.contentGap))
                        Text(
                            text = stringResource(R.string.debug_db_error_advice),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }

                    Spacer(Modifier.height(MusePaddings.contentGap))

                    // ── 立即检查按钮 ─────────────────────────────────────────
                    MuseCapsuleButton(
                        text = if (checking) {
                            stringResource(R.string.debug_checking)
                        } else {
                            stringResource(R.string.debug_check_now)
                        },
                        onClick = {
                            if (checking) return@MuseCapsuleButton
                            scope.launch {
                                checking = true
                                // ST-09: 检查本身可能抛(Room/PRAGMA 异常)→ 捕获后给可读原因,不再让 checking 卡死
                                val result = runCatching { checker.checkAndLog() }
                                latest = runCatching { checker.getLatestStatus() }.getOrNull()
                                checking = false
                                result.onSuccess { ok ->
                                    MuseToast.show(
                                        localizedResources.getString(
                                            if (ok) {
                                                R.string.debug_integrity_check_passed
                                            } else {
                                                R.string.debug_integrity_check_failed
                                            },
                                        ),
                                    )
                                }.onFailure { e ->
                                    if (e is kotlinx.coroutines.CancellationException) throw e
                                    loadError = e.message?.take(120)
                                        ?: localizedResources.getString(R.string.debug_integrity_check_failed)
                                }
                            }
                        },
                        enabled = !checking,
                        loading = checking,
                        leadingIcon = MuseIcons.shieldCheck,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } ?: run {
                    // 无任何检查记录(首次使用 / 表为空)
                    Text(
                        text = stringResource(R.string.debug_no_check_record),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = MusePaddings.contentGap),
                    )
                    MuseCapsuleButton(
                        text = if (checking) {
                            stringResource(R.string.debug_checking)
                        } else {
                            stringResource(R.string.debug_check_now)
                        },
                        onClick = {
                            if (checking) return@MuseCapsuleButton
                            scope.launch {
                                checking = true
                                // ST-09: 同"有记录"分支 — 首次检查失败也给可读原因 + 重试
                                val result = runCatching { checker.checkAndLog() }
                                latest = runCatching { checker.getLatestStatus() }.getOrNull()
                                checking = false
                                result.onFailure { e ->
                                    if (e is kotlinx.coroutines.CancellationException) throw e
                                    loadError = e.message?.take(120)
                                        ?: localizedResources.getString(R.string.debug_integrity_check_failed)
                                }
                            }
                        },
                        enabled = !checking,
                        loading = checking,
                        leadingIcon = MuseIcons.shieldCheck,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}
