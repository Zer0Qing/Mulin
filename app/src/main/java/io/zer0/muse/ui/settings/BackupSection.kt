package io.zer0.muse.ui.settings

import android.content.res.Resources
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.backup.AutoBackupRestorePreview
import io.zer0.muse.backup.BackupImportMode
import io.zer0.muse.backup.BackupService
import io.zer0.muse.backup.CloudBackupConfig
import io.zer0.muse.backup.destinationId
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.audit.AuditLogger
import io.zer0.muse.data.audit.Ui107DataAuditActions
import io.zer0.muse.data.export.ConversationExporter
import io.zer0.muse.data.session.CARD_FAVORITE_SESSION_MARKER
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.settings.ChevronRight
import io.zer0.muse.ui.common.settings.StatusDot
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.CardGroupScope
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date
import java.util.Locale

/**
 * 阶段 7 + P1 修复: 备份与统计 section — 分组列表。
 *
 * 三个 [SettingsGroup]:
 *  - 使用统计:会话总数 + 消息总数
 *  - 本地备份与恢复:导出 + 导入(SAF launcher)
 *  - 云备份(P1 新增):类型选择 + S3/WebDAV 配置 + 自动同步开关 + 立即同步 + 上次同步时间
 */
@Suppress("LongMethod", "CyclomaticComplexMethod") // 屏幕级设置分组: 使用统计/本地备份/云备份/备份记录四个 SettingsGroup 与多个对话框为固有长结构(项目惯例,见 ChatListScreen)
@Composable
internal fun BackupSection(
    sessionCount: Int,
    messageCount: Int,
    backupService: BackupService,
    settings: SettingsRepository,
    sessionRepository: SessionRepository,
    /** F-04: 备份记录持久化(诊断页可见最近备份结果)。 */
    autoBackupLogDao: io.zer0.muse.data.stats.AutoBackupLogDao,
    onOpenCloudBackup: (Boolean) -> Unit = {},
) {
    val operations = backupOperations()
    val operation = operations.active
    val busy = operation != null
    val context = LocalContext.current
    val snapshotHelper = org.koin.compose.koinInject<io.zer0.muse.data.stats.AutoBackupHelper>()
    val audit = org.koin.compose.koinInject<AuditLogger>()
    val resources by rememberUpdatedState(LocalResources.current)
    val cloudConfig by settings.cloudBackupConfigFlow.collectAsStateWithLifecycle(
        initialValue = CloudBackupConfig(),
    )
    val exportableSessions by sessionRepository.observeExportableSessions()
        .collectAsStateWithLifecycle(initialValue = emptyList())
    var sessionExportQuery by rememberSaveable { mutableStateOf("") }
    val filteredExportSessions =
        exportableSessions.filter { session ->
            session.deletedAt == null && !session.isMiniPhone && !session.externalA2aSession &&
                session.folderId != CARD_FAVORITE_SESSION_MARKER &&
                (sessionExportQuery.isBlank() || session.title.contains(sessionExportQuery.trim(), ignoreCase = true))
        }
    // P3-4: 云备份配置与自动同步间隔编辑收敛到独立「云备份」页(CloudBackupPage)。
    // v2.x: 首页整组收敛为单行入口(状态展示 + 导航),开关与快捷操作统一在云备份页。
    // Store only the user's manual export choice. Automatic backups have their own policy.
    val exportPreferences = remember(context) {
        context.applicationContext.getSharedPreferences("manual_backup_options", android.content.Context.MODE_PRIVATE)
    }
    var includeSecrets by remember(exportPreferences) {
        mutableStateOf(exportPreferences.getBoolean("include_provider_keys", false))
    }
    var exportScopeVisible by rememberSaveable { mutableStateOf(false) }

    // 进度反馈状态
    var openRun by remember { mutableStateOf<Long?>(null) }
    var showSessionExportDialog by remember { mutableStateOf(false) }
    var pendingSessionExport by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingSessionCreatedAt by rememberSaveable { mutableStateOf<Long?>(null) }
    // F-27: 自动备份恢复
    var autoRestoreTarget by remember { mutableStateOf<io.zer0.muse.data.stats.AutoBackupLogEntity?>(null) }
    val autoRestoring = operation?.action == BackupAction.RESTORE
    var confirmSnapshotCreation by remember { mutableStateOf(false) }

    // 云端备份状态
    var cloudStatus by remember(cloudConfig) { mutableStateOf(BackupService.CloudStatus.EMPTY) }
    var checkingCloudBackup by remember { mutableStateOf(false) }
    // v1.48: h17 区分"检查失败"与"无备份",不再静默吞错误
    var cloudCheckError by remember { mutableStateOf(false) }

    val destination = remember(cloudConfig) { cloudConfig.destinationId() }
    LaunchedEffect(cloudConfig, operations.uploadVersion(destination)) {
        if (cloudConfig.isConfigured) {
            checkingCloudBackup = true
            cloudCheckError = false
            // v1.48: h17 用 onSuccess/onFailure 区分错误态,失败不再伪装成"无备份"
            resultOf { backupService.cloudStatus(cloudConfig) }
                .onSuccess { cloudStatus = it }
                .onError { _, _ -> cloudCheckError = true }
            checkingCloudBackup = false
        } else {
            cloudStatus = BackupService.CloudStatus.EMPTY
            cloudCheckError = false
        }
    }

    var pendingExport by remember { mutableStateOf<BackupExportRequest?>(null) }
    var pendingExportSecrets by rememberSaveable { mutableStateOf(false) }
    var exportNotice by rememberSaveable { mutableStateOf<String?>(null) }
    // 导入失败要留得住：toast 三秒就消失，用户回到备份页时看不到任何痕迹。
    var importErrorMessage by remember { mutableStateOf<String?>(null) }
    // 导入完成摘要：让"某块是空的"能当场判读，而不是让用户猜是没恢复还是备份里本来没有。
    var importSummary by remember { mutableStateOf<io.zer0.muse.backup.BackupImportSummary?>(null) }

    fun startExport(uri: android.net.Uri, request: BackupExportRequest, includeSecrets: Boolean) {
        openRun = operations.start(BackupAction.EXPORT) {
            resultOf {
                backupService.exportSelectedBackup(context.applicationContext, uri, request.categories, includeSecrets, request.password)
            }
                .onSuccess { report ->
                    if (report.skippedBinaryFiles > 0) {
                        receipt = resources.getString(R.string.motion_backup_export_partial)
                        exportNotice = resources.getString(R.string.settings_backup_export_partial, report.skippedBinaryFiles)
                    } else {
                        receipt = resources.getString(
                            if (request.categories.isEmpty()) R.string.settings_backup_export_success
                            else R.string.ui107_backup_selected_exported,
                            report.sessions,
                            report.messages,
                        )
                    }
                }.onError { message, error ->
                    exportNotice = resources.getString(R.string.settings_backup_export_failed, error?.localizedMessage ?: message)
                    receipt = exportNotice
                }
            if (receipt == null) receipt = resources.getString(R.string.motion_backup_export_incomplete)
        }
    }

    fun startSessionExport(id: String, createdAt: Long, uri: android.net.Uri) {
        openRun = operations.start(BackupAction.EXPORT) {
            resultOf {
                val (session, messages) = sessionRepository.readSessionForExport(id, createdAt)
                    ?: error(resources.getString(R.string.storage_export_unavailable))
                val json =
                    ConversationExporter.exportToJson(
                        sessionId = session.id,
                        messages = messages,
                        chatTitle = io.zer0.muse.data.session.displaySessionTitle(
                            session.title,
                            resources.getString(R.string.chat_new_session),
                        ),
                        locale = Locale.getDefault(),
                    )
                withContext(kotlinx.coroutines.Dispatchers.IO) {
                    json.byteInputStream(Charsets.UTF_8).use { source ->
                        backupService.publishArchive(context.applicationContext, uri, source)
                    }
                }
                receipt = resources.getString(R.string.settings_backup_export_session_success, messages.size)
            }.onError { _, t ->
                receipt = resources.getString(R.string.settings_backup_export_session_failed, t?.message)
            }
            if (receipt == null) receipt = resources.getString(R.string.motion_backup_export_incomplete)
        }
    }

    // 导出 launcher(SAF CreateDocument)
    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        // 用户取消选择时不产生任何文件；真正写入只在这里发生。
        val request = pendingExport
        pendingExport = null
        if (uri != null) {
            if (request != null) startExport(uri, request, pendingExportSecrets)
            else MuseToast.show(resources.getString(R.string.ui107_backup_retry_export))
        }
    }

    // 用可读日期而非 13 位毫秒：后者在选择器里会被截断，
    // 既看不出导出时间，也看不到 .json 后缀，多份备份还同名。
    fun launchExport() {
        runCatching {
            exportLauncher.launch(
                "muse-backup-${
                    java.time.format.DateTimeFormatter
                        .ofPattern("yyyyMMdd-HHmmss")
                        .format(java.time.LocalDateTime.now())
                }.json",
            )
        }.onFailure {
            MuseToast.show(resources.getString(R.string.settings_backup_export_start_failed, it.message))
        }
    }

    val sessionExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        val id = pendingSessionExport
        val createdAt = pendingSessionCreatedAt
        pendingSessionExport = null
        pendingSessionCreatedAt = null
        if (uri != null) {
            if (id != null && createdAt != null) {
                startSessionExport(id, createdAt, uri)
            } else {
                MuseToast.show(resources.getString(R.string.storage_export_unavailable))
            }
        }
    }

    // U-4: 待导入的本地备份 URI — 选中文件后先弹覆盖确认框,确认后才真正执行导入
    var pendingImportUri by remember { mutableStateOf<android.net.Uri?>(null) }
    // 导入 launcher(SAF OpenDocument)
    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        // U-4: 覆盖式导入不直接执行,先记录所选文件触发确认框,由确认对话框 onConfirm 发起导入
        uri?.let { pendingImportUri = it }
    }

    val phase = operation?.takeIf { it.destination == null }?.phaseText(null)
    CardGroup(title = { Text(stringResource(R.string.settings_backup_local_title)) }) {
        backupOperationStatus(phase, operations.lastLocal?.resultText()) { openRun = operation?.id }
        if (sessionCount >= 0 && messageCount >= 0) {
            content(key = "backup_local_counts") {
                Text(
                    stringResource(R.string.settings_backup_summary_sessions, sessionCount, messageCount),
                    modifier = Modifier.padding(MusePaddings.cardInner),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        navigationItem(
            key = "backup_export",
            modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.ExportBackup),
            title = stringResource(R.string.settings_backup_export),
            icon = MuseIcons.upload,
            titleMaxLines = Int.MAX_VALUE,
            enabled = !busy,
            onClick = {
                exportScopeVisible = true
            },
        )
        navigationItem(
            key = "backup_import",
            modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.ImportBackup),
            title = stringResource(R.string.settings_backup_import),
            icon = MuseIcons.download,
            titleMaxLines = Int.MAX_VALUE,
            enabled = !busy,
            onClick = {
                runCatching {
                    importLauncher.launch(
                        arrayOf("application/json", "application/zip", "application/octet-stream", "text/plain", "*/*"),
                    )
                }.onFailure {
                    MuseToast.show(resources.getString(R.string.settings_backup_import_start_failed, it.message))
                }
            },
        )
        switchItem(
            key = "backup_include_secrets",
            title = stringResource(R.string.settings_backup_include_secrets),
            checked = includeSecrets,
            onCheckedChange = { selected ->
                includeSecrets = selected
                exportPreferences.edit().putBoolean("include_provider_keys", selected).apply()
            },
            titleMaxLines = Int.MAX_VALUE,
            leadingContent = {
                Icon(
                    imageVector = MuseIcons.key,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(MuseIconSizes.iconMedium),
                )
            },
        )
        navigationItem(
            key = "backup_export_session",
            title = stringResource(R.string.settings_backup_export_session),
            icon = MuseIcons.messages,
            titleMaxLines = Int.MAX_VALUE,
            enabled = !busy,
            onClick = { showSessionExportDialog = true },
        )
    }

    if (showSessionExportDialog) {
        MuseDialog(
            onDismissRequest = { showSessionExportDialog = false },
            title = stringResource(R.string.settings_backup_export_session_title),
            content = {
                if (exportableSessions.isEmpty()) {
                    Text(
                        text = stringResource(R.string.settings_backup_export_session_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        MuseTextField(
                            value = sessionExportQuery,
                            onValueChange = { sessionExportQuery = it },
                            placeholder = {
                                Text(stringResource(R.string.settings_backup_export_session_search))
                            },
                            singleLine = true,
                        )
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 420.dp),
                        ) {
                            items(filteredExportSessions, key = { it.id }) { session ->
                                // v2.5.2 fix: 与首页列表(CHAT-16)同口径 —— 历史导入/自动命名
                                // 可能把标题存成 "…"/"..." 等纯省略号,导出列表此前直接显示像坏数据。
                                val sessionDefaultTitle = stringResource(R.string.session_repo_default_title)
                                // 长标题仍可区分：导出列表比普通设置行多给一行。
                                val titleMaxLines = 2
                                MuseListItem(
                                    onClick = {
                                        showSessionExportDialog = false
                                        sessionExportQuery = ""
                                        pendingSessionExport = session.id
                                        pendingSessionCreatedAt = session.createdAt
                                        runCatching {
                                            sessionExportLauncher.launch(
                                                "muse-session-${safeExportFileName(session.title)}.json",
                                            )
                                        }.onFailure {
                                            pendingSessionExport = null
                                            pendingSessionCreatedAt = null
                                            MuseToast.show(
                                                resources.getString(
                                                    R.string.settings_backup_export_start_failed,
                                                    it.message,
                                                ),
                                            )
                                        }
                                    },
                                    leadingContent = {
                                        Icon(
                                            imageVector = MuseIcons.chat,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                                        )
                                    },
                                    headlineContent = {
                                        Text(
                                            text = io.zer0.muse.data.session.displaySessionTitle(
                                                session.title,
                                                sessionDefaultTitle,
                                            ),
                                            maxLines = titleMaxLines,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                    supportingContent = {
                                        Text(
                                            stringResource(
                                                R.string.settings_backup_export_session_count,
                                                session.messageCount,
                                            ),
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
            },
            onConfirm = null,
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { showSessionExportDialog = false },
        )
    }

    // ── 云备份(P1 新增;v2.x: 收敛为单行入口 — 配置、开关与操作统一在独立云备份页)──
    CardGroup(
        modifier = Modifier.padding(top = MusePaddings.cardGap),
    ) {
        val cloudRun = operation?.takeIf { it.destination != null }
        backupOperationStatus(cloudRun?.phaseText(destination), operations.lastCloud?.resultText(destination)) {
            openRun = cloudRun?.id
        }
        // 云端备份状态(StatusDot + 文字);点击进入独立云备份页
        val statusColor = when {
            !cloudConfig.isConfigured -> MaterialTheme.colorScheme.outlineVariant
            checkingCloudBackup -> MaterialTheme.colorScheme.tertiary
            cloudCheckError -> MaterialTheme.colorScheme.error
            cloudStatus != BackupService.CloudStatus.EMPTY -> MaterialTheme.colorScheme.primary
            else -> MaterialTheme.colorScheme.outlineVariant
        }
        val statusText = when {
            !cloudConfig.isConfigured -> stringResource(R.string.settings_backup_status_unconfigured)
            checkingCloudBackup -> stringResource(R.string.settings_backup_status_checking)
            cloudCheckError -> stringResource(R.string.settings_backup_status_check_failed)
            cloudStatus == BackupService.CloudStatus.DEVICE_ACCESS_REQUIRED -> stringResource(R.string.backup_device_access_required)
            cloudStatus == BackupService.CloudStatus.DEVICE -> stringResource(R.string.device_backup_ready)
            cloudStatus == BackupService.CloudStatus.STANDARD -> stringResource(R.string.settings_backup_status_has_backup)
            else -> stringResource(R.string.settings_backup_status_no_backup)
        }
        item(
            key = "backup_cloud_entry",
            onClick = { onOpenCloudBackup(includeSecrets) },
            leadingContent = {
                Icon(
                    imageVector = MuseIcons.cloud,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(MuseIconSizes.iconMedium),
                )
            },
            headlineContent = { Text(stringResource(R.string.settings_backup_cloud_title)) },
            supportingContent = { Text(statusText) },
            trailingContent = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusDot(color = statusColor, pulse = checkingCloudBackup)
                    Spacer(modifier = Modifier.width(MuseSpacing.sm))
                    ChevronRight()
                }
            },
        )
    }

    // ── F-04: 最近备份记录(诊断可见,来自 auto_backup_log 表)──
    CardGroup(title = {
        Text(
            stringResource(R.string.settings_backup_log_title),
            modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.Snapshots),
        )
    }) {
        navigationItem(
            key = "backup_create_local_snapshot",
            title = stringResource(R.string.ui107_backup_create_snapshot),
            icon = MuseIcons.archive,
            enabled = !busy,
            onClick = { confirmSnapshotCreation = true },
        )
        val history = remember(autoBackupLogDao, autoRestoring, context) {
            autoBackupLogDao.observeRecent(20).map { logs ->
                val directory = java.io.File(context.getDatabasePath("muse.db").parentFile, "backups")
                io.zer0.muse.backup.localSnapshotHistory(directory, logs)
            }.flowOn(kotlinx.coroutines.Dispatchers.IO)
        }
        val historyState by history.collectAsStateWithLifecycle(initialValue = null)
        val logs = historyState
        if (logs == null) {
            content(key = "backup_log_loading") {
                io.zer0.muse.ui.common.state.MuseLoadingState(
                    message = stringResource(R.string.settings_backup_preview_reading),
                )
            }
        } else if (logs.isEmpty()) {
            item(
                key = "backup_log_empty",
                leadingContent = {
                    Icon(
                        imageVector = MuseIcons.info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(MuseIconSizes.iconMedium),
                    )
                },
                headlineContent = { Text(stringResource(R.string.settings_backup_log_empty)) },
            )
        } else {
            val logFmt = remember { MuseDateFormats.dateTimeShort() }
            val snapshots = logs.filter { it.status == "success" }
            if (snapshots.isNotEmpty()) {
                content(key = "backup_log_size") {
                    Text(
                        formatBackupSize(snapshots.sumOf { it.fileSizeBytes }),
                        modifier = Modifier.padding(MusePaddings.cardInner),
                        style = MaterialTheme.typography.headlineSmall,
                    )
                }
            }
            logs.forEach { log ->
                val isSuccess = log.status == "success"
                item(
                    key = if (isSuccess) log.backupPath else "backup_log_${log.id}",
                    onClick = if (isSuccess && !busy) {
                        { autoRestoreTarget = log }
                    } else {
                        null
                    },
                    leadingContent = {
                        Icon(
                            imageVector = if (isSuccess) MuseIcons.check else MuseIcons.x,
                            contentDescription = null,
                            tint = if (isSuccess) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.error
                            },
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                    headlineContent = {
                        Text(
                            logFmt.format(Date(log.createdAt)) + " · " +
                                stringResource(
                                    if (isSuccess) {
                                        R.string.settings_backup_log_success
                                    } else {
                                        R.string.settings_backup_log_failed
                                    },
                                ),
                        )
                    },
                    // 成功显示备份体量;失败显示错误摘要(errorMessage 为英文诊断串,
                    // 缺失时回退失败文案,便于用户理解而非显示空行)
                    supportingContent = {
                        Text(
                            if (isSuccess) {
                                // F-27: 成功行提示可点击恢复(含记忆/经验数据)
                                stringResource(
                                    R.string.settings_backup_log_restore_hint,
                                    formatBackupSize(log.fileSizeBytes),
                                )
                            } else {
                                log.errorMessage.takeIf { it.isNotBlank() }
                                    ?: stringResource(R.string.settings_backup_log_failed)
                            },
                        )
                    },
                )
            }
        }
    }

    if (confirmSnapshotCreation) {
        MuseDialog(
            onDismissRequest = { confirmSnapshotCreation = false },
            title = stringResource(R.string.ui107_backup_create_snapshot),
            content = { Text(stringResource(R.string.ui107_backup_snapshot_details)) },
            confirmText = stringResource(R.string.ui107_backup_create_snapshot),
            onConfirm = {
                confirmSnapshotCreation = false
                openRun = operations.start(BackupAction.SNAPSHOT) {
                    val created = resultOf { snapshotHelper.backupNow() }
                        .onError { _, error ->
                            val errorType = error?.let { " (${it.javaClass.simpleName})" }.orEmpty()
                            Logger.w("BackupSection", "Could not create local snapshot$errorType")
                        }
                        .getOrNull() == true
                    audit.log(category = "user_action", action = Ui107DataAuditActions.LOCAL_BACKUP, success = created)
                    receipt = resources.getString(
                        if (created) R.string.ui107_backup_snapshot_created else R.string.settings_backup_log_failed,
                    )
                }
            },
        )
    }

    autoRestoreTarget?.let { target ->
        var preview by remember(target) { mutableStateOf<AutoBackupRestorePreview?>(null) }
        var previewFailed by remember(target) { mutableStateOf(false) }
        var browsingSnapshot by remember(target) { mutableStateOf<AutoBackupRestorePreview?>(null) }
        LaunchedEffect(target) {
            resultOf { backupService.previewAutoBackup(target.backupPath) }
                .onSuccess { preview = it }
                .onError { _, error ->
                    Logger.w("BackupSection", "读取本机快照预览失败", error)
                    previewFailed = true
                }
        }
        val selectedSnapshot = preview
        var confirmingSnapshot by remember(target) { mutableStateOf(false) }
        val dismissSnapshot = {
            if (confirmingSnapshot) confirmingSnapshot = false
            else if (!autoRestoring) autoRestoreTarget = null
        }
        MuseDialog(
            onDismissRequest = dismissSnapshot,
            title = stringResource(if (confirmingSnapshot) R.string.ui106_safety_review_restore else R.string.settings_backup_preview_title),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                    when {
                        selectedSnapshot != null -> {
                            Text(
                                formatBackupSize(target.fileSizeBytes),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            AutoBackupPreviewContents(selectedSnapshot, target.createdAt)
                            Text(stringResource(R.string.ui107_backup_snapshot_scope))
                            if (!confirmingSnapshot) {
                                MuseCapsuleButton(
                                    text = stringResource(R.string.snapshot_browser_open),
                                    variant = IosCapsuleButtonVariant.Text,
                                    onClick = { browsingSnapshot = selectedSnapshot },
                                )
                            }
                        }
                        previewFailed -> Text(stringResource(R.string.backup_import_error_unreadable))
                        else -> Text(stringResource(R.string.settings_backup_preview_reading))
                    }
                }
            },
            confirmText = stringResource(if (confirmingSnapshot) R.string.settings_backup_restore_auto_confirm_action else R.string.ui106_safety_review_restore),
            confirmEnabled = selectedSnapshot != null && !busy,
            destructive = confirmingSnapshot,
            onConfirm = {
                if (!confirmingSnapshot) {
                    confirmingSnapshot = true
                } else if (selectedSnapshot != null && !busy) {
                    autoRestoreTarget = null
                    openRun = operations.start(BackupAction.RESTORE) {
                        resultOf { backupService.restoreFromAutoBackup(selectedSnapshot) }
                            .onSuccess { (sessions, messages) ->
                                receipt = resources.getString(R.string.settings_backup_restore_auto_done, sessions, messages)
                                MuseToast.show(resources.getString(R.string.settings_backup_restore_auto_restart_hint))
                            }
                            .onError { _, error ->
                                Logger.w("BackupSection", "自动备份恢复失败", error)
                                val message = when {
                                    io.zer0.common.ProcessWriteGate.requiresRecovery -> R.string.backup_recovery_required
                                    error is io.zer0.muse.backup.SnapshotRolledBack -> R.string.settings_backup_restore_auto_failed
                                    error is io.zer0.muse.backup.BackupService.SnapshotVersionTooNewException -> R.string.backup_snapshot_too_new
                                    error is io.zer0.muse.backup.BackupService.SnapshotVersionUnsupportedException -> R.string.backup_snapshot_unsupported
                                    error is io.zer0.muse.backup.BackupService.SnapshotCorruptException -> R.string.backup_snapshot_corrupt
                                    else -> R.string.backup_snapshot_unavailable
                                }
                                receipt = resources.getString(message)
                            }
                    }
                }
            },
            dismissText = stringResource(if (confirmingSnapshot) R.string.ui106_safety_back_to_scope else R.string.common_cancel),
            onDismiss = dismissSnapshot,
        )
        browsingSnapshot?.let { snapshot ->
            SnapshotChatBrowserDialog(
                preview = snapshot,
                backupService = backupService,
                onDismiss = { browsingSnapshot = null },
            )
        }
    }

    if (exportScopeVisible) {
        BackupExportScopeDialog(
            service = backupService,
            includeSecrets = includeSecrets,
            localFile = true,
            onDismiss = { exportScopeVisible = false },
            onConfirm = { request ->
                pendingExport = request
                pendingExportSecrets = includeSecrets
                exportScopeVisible = false
                launchExport()
            },
        )
    }

    pendingImportUri?.let { uri ->
        BackupRestorePreviewDialog(
            uri = uri,
            backupService = backupService,
            onDismiss = { pendingImportUri = null },
            onRestore = { prepared, chosenMode ->
                pendingImportUri = null
                openRun = operations.start(BackupAction.IMPORT, prepared = prepared) {
                    resultOf {
                        withContext(io.zer0.muse.backup.RestoreProgress { percent -> importPercent.value = percent }) {
                            backupService.importPrepared(context.applicationContext, prepared, chosenMode)
                        }
                    }
                        .onSuccess { (sessions, messages) ->
                            val messageRes = if (chosenMode.mode == BackupImportMode.MERGE) {
                                R.string.settings_backup_merge_success
                            } else {
                                R.string.settings_backup_import_success
                            }
                            val restored = backupService.lastImportSummary
                            receipt = if (chosenMode.selective != null) {
                                scopedBackupReceipt(resources, restored)
                            } else {
                                resources.getString(messageRes, sessions, messages)
                            }
                            importSummary = restored
                        }
                        .onError { _, error ->
                            importErrorMessage = if (error is io.zer0.muse.backup.BackupRestoreChanged) {
                                resources.getString(R.string.ui107_backup_restore_changed)
                            } else {
                                friendlyImportError(error?.message, resources)
                            }
                            receipt = importErrorMessage
                        }
                }
            },
        )
    }

    exportNotice?.let { message ->
        MuseDialog(
            onDismissRequest = { exportNotice = null },
            title = stringResource(R.string.settings_backup_export),
            content = { Text(message) },
            confirmText = stringResource(R.string.common_confirm),
            onConfirm = { exportNotice = null },
        )
    }

    importErrorMessage?.let { message ->
        MuseDialog(
            onDismissRequest = { importErrorMessage = null },
            title = stringResource(R.string.settings_backup_import_failed_title),
            content = { Text(message) },
            confirmText = stringResource(R.string.common_confirm),
            onConfirm = { importErrorMessage = null },
        )
    }

    // 导入完成摘要：把"备份里到底有什么"如实摊开
    importSummary?.let { summary ->
        MuseDialog(
            onDismissRequest = { importSummary = null },
            title = stringResource(R.string.settings_backup_summary_title),
            content = {
                val feedback = rememberSettingsFeedback(summary, onFirstDisplay = true)
                Column(
                    modifier = Modifier.settingsFeedback(feedback, MaterialTheme.colorScheme.primary),
                    verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(MusePaddings.tightGap),
                ) {
                    Text(
                        stringResource(
                            R.string.settings_backup_summary_sessions,
                            summary.sessions,
                            summary.messages,
                        ),
                    )
                    if (summary.skippedLegacyLinks > 0) {
                        Text(stringResource(R.string.backup_legacy_links_skipped, summary.skippedLegacyLinks))
                    }
                    if (summary.quickTaskReceipts > 0 || summary.quickTaskTemplates > 0) {
                        Text(stringResource(R.string.quick_task_backup_counts, summary.quickTaskReceipts, summary.quickTaskTemplates))
                        Text(stringResource(R.string.quick_task_backup_reminders_review), style = MaterialTheme.typography.bodySmall)
                    }
                    if (summary.quickTaskMaterials > 0) {
                        Text(stringResource(R.string.quick_task_inbox_backup_count, summary.quickTaskMaterials))
                    }
                    if (summary.mode == BackupImportMode.OVERWRITE) {
                        Text(
                            stringResource(
                                R.string.settings_backup_summary_assets,
                                summary.assistants,
                                summary.knowledgeDocs,
                                summary.scheduledTasks,
                                summary.quickNotes,
                                summary.groupChats,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            stringResource(R.string.settings_backup_summary_settings_count, summary.settingsKeys),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            stringResource(
                                if (summary.providersIncluded) {
                                    R.string.settings_backup_summary_providers_included
                                } else {
                                    R.string.settings_backup_summary_providers_missing
                                },
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (summary.mcpServersIncluded > 0) {
                        Text(
                            stringResource(
                                R.string.settings_backup_summary_mcp_servers,
                                summary.mcpServersIncluded,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (summary.mcpCredentialsOmitted) {
                        Text(
                            stringResource(R.string.settings_backup_summary_mcp_credentials_missing),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (summary.skippedFiles > 0) {
                        Text(
                            stringResource(R.string.settings_backup_summary_skipped_files, summary.skippedFiles),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (summary.skippedMiniPhoneSessions > 0) {
                        Text(
                            stringResource(
                                R.string.settings_backup_summary_skipped_miniphone,
                                summary.skippedMiniPhoneSessions,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmText = stringResource(R.string.common_close),
            onConfirm = { importSummary = null },
        )
    }

    // 导出/导入进行中:进度对话框
    if (operation != null && openRun == operation.id) {
        BackupRunDialog(operation, operations, destination) { openRun = null }
    }

    // 云备份配置编辑已收敛到独立「云备份」页(CloudBackupPage),此处不再内嵌字段表单与快捷操作
}

@Composable
internal fun BackupRunDialog(
    run: BackupRun,
    operations: BackupOperations,
    currentDestination: String? = null,
    collapse: () -> Unit,
) {
    val phase = run.phaseText(currentDestination)
    val percent by run.importPercent.collectAsStateWithLifecycle()
    MuseDialog(
        onDismissRequest = collapse,
        title = stringResource(R.string.motion_backup_progress),
        content = {
            val feedback = rememberSettingsFeedback(phase, onFirstDisplay = true)
            SettingsProgressStatus(
                percent?.let { "$phase · ${java.text.NumberFormat.getPercentInstance().format(it / 100.0)}" } ?: phase,
                progress = percent?.let { it / 100f },
                modifier = Modifier.settingsFeedback(feedback, MaterialTheme.colorScheme.primary),
            )
        },
        confirmText = stringResource(R.string.common_cancel),
        onConfirm = if (run.checking) ({ operations.cancelCheck(run.id) }) else null,
        dismissText = stringResource(R.string.action_collapse),
        onDismiss = collapse,
    )
}

@Composable
internal fun CardGroupScope.backupOperationStatus(phase: String?, receipt: String?, reopen: () -> Unit) {
    val status = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    if (phase != null) {
        navigationItem(
            key = "backup_progress",
            title = phase,
            modifier = status,
            onClick = reopen,
        )
    } else if (receipt != null) {
        content(key = "backup_receipt") {
            Text(receipt, modifier = status.padding(MusePaddings.cardInner), style = MaterialTheme.typography.bodySmall)
        }
    }
}

/**
 * F-04: 备份体量展示(B/KB/MB,无 CJK 字面量)。
 */
private fun safeExportFileName(title: String): String = title
    .replace(Regex("""[\\/:*?"<>|\n\r\t]"""), "_")
    .trim()
    .take(48)
    .ifBlank { "session" }

private fun formatBackupSize(bytes: Long): String = when {
    // I18N-06: 数字格式跟随系统 Locale(原 Locale.US 固定)
    bytes >= 1_048_576L -> String.format(Locale.getDefault(), "%.1f MB", bytes / 1_048_576.0)
    bytes >= 1024L -> String.format(Locale.getDefault(), "%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}

/**
 * 把导入失败的内部错误翻译成用户能理解的一句话。
 *
 * 原始信息里有数据库表名（如 knowledgeDocs）、「声明 / 入库」这类内部术语，
 * 直接展示等于什么都没说。这里按常见成因给出可操作提示。
 */
private fun friendlyImportError(raw: String?, resources: Resources): String {
    if (raw.isNullOrBlank()) return resources.getString(R.string.backup_import_error_unreadable)
    val lower = raw.lowercase()
    // 0 字节 / 空文件排在最前：它既不缺密码也不是版本不符，说成「已回滚」会让人
    // 以为备份被搞坏了，实际是那个文件根本没内容。
    // 「空」用码点写：这里比较的是后端抛出的原始文案，不是给用户看的字面量。
    if ("empty" in lower || "0 b" in lower || "\u7a7a" in raw || "unrecognized" in lower) {
        return resources.getString(R.string.backup_import_error_empty)
    }
    val rules = listOf(
        listOf("verify", "check") to resources.getString(R.string.backup_import_error_mismatch),
        listOf("password", "decrypt") to resources.getString(R.string.backup_import_error_password),
        listOf("version") to resources.getString(R.string.backup_import_error_version),
        listOf("no such file", "not found") to resources.getString(R.string.backup_import_error_missing),
        listOf("space") to resources.getString(R.string.backup_import_error_space),
    )
    val hit = rules.firstOrNull { (keys, _) -> keys.any { it in lower } }
    return hit?.second ?: resources.getString(R.string.backup_import_error_unknown)
}
