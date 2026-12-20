package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.zer0.common.FileSizeFormatter
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.backup.BackupService
import io.zer0.muse.backup.CloudBackupConfig
import io.zer0.muse.backup.CloudBackupService
import io.zer0.muse.backup.RemoteBackup
import io.zer0.muse.backup.SelectiveBackupCategory
import io.zer0.muse.backup.destinationId
import io.zer0.muse.backup.operationConfig
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.primaryLocale
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseDropdown
import io.zer0.muse.ui.common.form.MuseSecretTextField
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.settings.ConfirmDeleteDialog
import io.zer0.muse.ui.common.settings.SettingsSliderRow
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.actionItem
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

internal class CloudBackupEditorState(initial: CloudBackupConfig = CloudBackupConfig()) : ViewModel() {
    var adopted by mutableStateOf(initial)
    var draft by mutableStateOf(initial)
    var passwordEdited by mutableStateOf(false)
}

/**
 * v1.132: 云备份独立设置页。
 *
 * 页面结构(每个分组是一张 [CardGroup] 卡片,分组标题保留):
 *  1. 云存储配置 — 类型选择 + S3/WebDAV 字段表单 + 加密密码 + 测试连接
 *  2. 操作 — 立即备份 / 从最新备份恢复
 *  3. 远端备份列表 — 刷新 + 按版本恢复 + 删除
 *  4. 自动备份 — 开关 + 间隔天数 slider
 *
 * 设计:
 *  - 复用 [SettingsFormScaffold]:顶栏紧凑「保存」是唯一的落盘入口,草稿与持久值
 *    有差异时才点亮;返回键 / 手势返回在有未保存改动时先弹「放弃修改」确认。
 *  - 配置表单用本地草稿,点击顶栏「保存」后才写入 DataStore。
 *  - 自动备份开关与间隔属于即时生效项:操作完立刻落盘,不参与保存按钮的 dirty 判定,
 *    否则用户会以为要先点保存才会真的开始定时备份。
 *  - 网络操作走 Dispatchers.IO + 进度对话框,防重复点击。
 *  - 密码 / 密钥 / 口令输入统一用 [MuseSecretTextField](自带显隐切换)。
 */
@Composable
fun CloudBackupPage(includeSecrets: Boolean = false, onBack: () -> Unit, onOpenDeviceBackups: (() -> Unit)? = null) {
    val settings: SettingsRepository = koinInject()
    val backupService: BackupService = koinInject()
    val cloudBackupService: CloudBackupService = koinInject()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val localizedResources by rememberUpdatedState(LocalResources.current)
    val navigationEditor = if (onOpenDeviceBackups != null) viewModel<CloudBackupEditorState>() else null

    val cloudConfigState = settings.cloudBackupConfigFlow.collectAsStateWithLifecycle(
        initialValue = navigationEditor?.adopted ?: CloudBackupConfig(),
    )
    val cloudConfig = cloudConfigState.value
    val editor = navigationEditor ?: remember { CloudBackupEditorState(cloudConfig) }
    var onboardingDeviceBackups by rememberSaveable { mutableStateOf(false) }
    val openDeviceBackups: () -> Unit = onOpenDeviceBackups ?: { onboardingDeviceBackups = true }

    // 表单草稿:与"上次采纳的持久值"没有差异时跟随持久值刷新。
    // 无条件 remember(cloudConfig) 覆盖草稿会让后台写入(上传完成写 lastSyncAt、
    // 自动备份开关落盘)顺手把用户正在编辑的端点与密码回滚成已保存值;
    // 而完全不跟随,又会让页面首帧拿到的默认空配置永远盖不掉真实配置。
    var savingDraft by remember { mutableStateOf(false) }
    var adopted by editor::adopted
    var draft by editor::draft
    var passwordEdited by editor::passwordEdited
    LaunchedEffect(cloudConfig) {
        if (!savingDraft && !ux89CloudDraftDirty(draft, adopted, passwordEdited)) {
            draft = cloudConfig
            passwordEdited = false
        }
        adopted = cloudConfig
    }

    // 自动备份间隔(天):滑块的显示值与拖动写入必须是同一份状态。
    // 只读持久值会让拇指在拖动时纹丝不动 —— 落盘发生在松手之后,期间重组又把
    // 显示值拉回旧值,于是滑块看起来"卡住",读数也与手指位置对不上。
    var intervalDays by remember(cloudConfig.autoSyncIntervalHours) {
        mutableStateOf(intervalDaysOf(cloudConfig))
    }

    // 操作进度状态
    var testing by remember { mutableStateOf(false) }
    var testedDraft by remember { mutableStateOf<CloudBackupConfig?>(null) }
    var testResult by remember { mutableStateOf<Boolean?>(null) }
    var showConnection by rememberSaveable { mutableStateOf(false) }
    val operations = backupOperations()
    val operation = operations.active
    val target = cloudConfig.operationConfig()
    val destination = remember(target) { target.destinationId() }
    var openRun by remember { mutableStateOf<Long?>(null) }
    var usesDeviceBackups by remember(target) { mutableStateOf<Boolean?>(null) }
    var changingSchedule by remember { mutableStateOf(false) }
    var confirmedPlainUpload by remember(target, usesDeviceBackups, includeSecrets) { mutableStateOf(false) }
    var plaintextAction by remember(
        target,
        usesDeviceBackups,
        includeSecrets,
        draft.operationConfig(),
        passwordEdited,
        cloudConfig.autoSync,
    ) {
        mutableStateOf<CloudPlaintextAction?>(null)
    }
    var showPasswordEditor by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<String?>(null) }

    var pendingRestore by remember(target) { mutableStateOf<CloudRestoreSelection?>(null) }
    var failedRestore by remember(target) { mutableStateOf<CloudRestoreSelection?>(null) }
    var confirmDeleteFile by remember(target) { mutableStateOf<String?>(null) }

    // 远端备份列表
    var remoteBackups by remember(target) { mutableStateOf<List<RemoteBackup>>(emptyList()) }
    var listLoading by remember(target) { mutableStateOf(false) }
    var listLoadFailed by remember(target) { mutableStateOf(false) }

    // 显式清空已设置的备份密码时,字段本身回到空串(与持久值相同),但 backupPasswordSet
    // 需要跟着复位 —— 这也是一次真实的待保存改动,否则用户清空后看不出还有东西没落盘。
    val clearingPassword = passwordEdited && draft.backupPassword.isEmpty() && cloudConfig.backupPasswordSet
    val draftDirty = ux89CloudDraftDirty(draft, cloudConfig, passwordEdited)
    val manualFile = ux89CloudBackupFile(cloudConfig, usesDeviceBackups, includeSecrets)
    val autoFile = ux89CloudBackupFile(cloudConfig, usesDeviceBackups, includeSecrets = false)
    val draftForSave = draft.ux89CloudDraftForSave(passwordEdited)

    LaunchedEffect(target, onboardingDeviceBackups) {
        usesDeviceBackups = resultOf { backupService.usesDeviceBackups(target) }
            .onError { _, error -> Logger.w("CloudBackupPage", "Device state unavailable", error) }.getOrNull()
    }

    // 配置变化或保存后,自动刷新远端备份列表
    var refresh by remember(target) { mutableStateOf(0) }
    LaunchedEffect(target, refresh, operations.uploadVersion(destination)) {
        if (cloudConfig.isConfigured) {
            listLoading = true
            listLoadFailed = false
            val result = resultOf { cloudBackupService.listBackups(cloudConfig) }
            result.onSuccess { remoteBackups = it }
                .onError { _, _ -> listLoadFailed = true }
            listLoading = false
        } else {
            remoteBackups = emptyList()
            listLoadFailed = false
        }
    }

    // 顶栏「保存」= 唯一落盘入口。密码标志按用户行为确定:
    // 密码非空 → 置 true;显式清空 → 置 false(允许撤销);未触碰 → 保留既有标志
    // (Keystore 失效读回为空时守卫不丢)。
    // 写的是整份配置,但自动备份开关、间隔与上次同步时间由即时操作/后台任务维护,
    // 草稿里这几项可能已经过期 —— 一律透传持久值,否则保存表单会顺手把它们改回去。
    val canOpenDeviceBackups = !testing && !savingDraft && !changingSchedule && operation == null
    val canUseBackupActions = canOpenDeviceBackups && usesDeviceBackups != null && deleting == null
    fun ready(): Boolean {
        val message = when {
            draftDirty -> R.string.device_backup_save_config
            !canUseBackupActions -> R.string.backup_action_busy
            else -> return true
        }
        MuseToast.show(context.getString(message))
        return false
    }
    fun editBackupPassword(value: String) {
        draft = draft.copy(backupPassword = value)
        passwordEdited = true
    }

    fun persistDraft(acceptUnencryptedAuto: Boolean = false) {
        if (savingDraft || changingSchedule || operations.active != null) return
        if (draftForSave != draft.ux89CloudDraftForSave(passwordEdited)) {
            MuseToast.show(context.getString(R.string.ux89_cloud_config_changed))
            return
        }
        if (passwordEdited && draft.backupPassword.isNotEmpty() && draft.backupPassword.isBlank()) {
            MuseToast.show(context.getString(R.string.ux89_cloud_password_whitespace))
            return
        }
        if (!acceptUnencryptedAuto && ux89CloudSaveNeedsAutoConsent(cloudConfig, draftForSave, usesDeviceBackups)) {
            plaintextAction = CloudPlaintextAction.SAVE_WITH_AUTO
            return
        }
        val submitted = draft
        val submittedPasswordEdit = passwordEdited
        val finalDraft = draftForSave.copy(
            autoSync = cloudConfig.autoSync,
            autoSyncIntervalHours = cloudConfig.autoSyncIntervalHours,
            lastSyncAt = cloudConfig.lastSyncAt,
        )
        savingDraft = true
        scope.launch {
            try {
                resultOf {
                    val current = settings.cloudBackupConfigFlow.first()
                    check(
                        current.operationConfig() == target && current.autoSync == cloudConfig.autoSync &&
                            draft == submitted && passwordEdited == submittedPasswordEdit,
                    )
                    settings.saveCloudBackupConfig(finalDraft)
                }.onSuccess {
                    adopted = finalDraft
                    if (draft == submitted && passwordEdited == submittedPasswordEdit) {
                        draft = finalDraft
                        passwordEdited = false
                        MuseToast.show(context.getString(R.string.cloud_backup_config_saved))
                    }
                }.onError { _, _ ->
                    MuseToast.show(context.getString(R.string.cloud_backup_config_save_failed))
                }
            } finally {
                savingDraft = false
            }
        }
    }

    var uploadScopeVisible by remember(target) { mutableStateOf(false) }
    var pendingCloudScope by remember(target) { mutableStateOf(emptySet<SelectiveBackupCategory>()) }

    fun startCloudUpload(
        acceptUnencrypted: Boolean = false,
        categories: Set<SelectiveBackupCategory> = emptySet(),
    ) {
        if (draftDirty) {
            MuseToast.show(context.getString(R.string.device_backup_save_config))
            return
        }
        val message = when (manualFile) {
            Ux89CloudBackupFile.NOT_CONFIGURED -> R.string.settings_backup_configure_first
            Ux89CloudBackupFile.PASSWORD_UNAVAILABLE -> R.string.settings_backup_password_unavailable
            Ux89CloudBackupFile.CREDENTIALS_REQUIRE_PASSWORD -> R.string.cloud_backup_provider_secrets_require_password
            Ux89CloudBackupFile.MODE_UNAVAILABLE -> R.string.ux89_cloud_mode_unavailable
            Ux89CloudBackupFile.DEVICE_ENCRYPTED,
            Ux89CloudBackupFile.ENCRYPTED,
            Ux89CloudBackupFile.UNENCRYPTED,
            -> null
        }
        if (message != null) {
            MuseToast.show(context.getString(message))
            return
        }
        if (!ready()) return
        if (manualFile == Ux89CloudBackupFile.DEVICE_ENCRYPTED) {
            openDeviceBackups()
            return
        }
        if (manualFile == Ux89CloudBackupFile.UNENCRYPTED && !confirmedPlainUpload && !acceptUnencrypted) {
            pendingCloudScope = categories
            plaintextAction = CloudPlaintextAction.UPLOAD
            return
        }
        if (operations.active != null || savingDraft || changingSchedule) return
        openRun = operations.start(BackupAction.CLOUD_BACKUP, destination) {
            try {
                val current = resultOf {
                    val saved = settings.cloudBackupConfigFlow.first()
                    if (saved.operationConfig() != target ||
                        ux89CloudBackupFile(saved, backupService.usesDeviceBackups(saved), includeSecrets) != manualFile ||
                        ux89CloudDraftDirty(draft, saved, passwordEdited)
                    ) {
                        null
                    } else {
                        saved
                    }
                }.onError { _, _ -> Logger.w("CloudBackupPage", "Could not check saved upload configuration") }.getOrNull()
                val outcome = uploadIfVerified(current, includeSecrets) { verifiedTarget, selectedSecrets ->
                    if (categories.isEmpty()) {
                        backupService.exportToCloud(includeSecrets = selectedSecrets, expected = verifiedTarget)
                    } else {
                        resultOf { backupService.exportSelectiveCloudArchive(verifiedTarget, categories) }
                            .onError { _, error -> Logger.w("CloudBackupPage", "Scoped cloud backup failed", error) }
                            .getOrNull() ?: BackupService.CloudBackupOutcome.WRITE_FAILED
                    }
                }
                if (current == null || outcome == null) {
                    receipt = context.getString(R.string.ux89_cloud_config_changed)
                    return@start
                }
                val outcomeText = when (outcome) {
                    BackupService.CloudBackupOutcome.SUCCESS -> R.string.ux89_cloud_uploaded_verified
                    BackupService.CloudBackupOutcome.VERIFY_FAILED -> R.string.ux89_cloud_upload_unverified
                    BackupService.CloudBackupOutcome.PASSWORD_UNAVAILABLE ->
                        if (includeSecrets && !current.backupPasswordSet) {
                            R.string.cloud_backup_provider_secrets_require_password
                        } else {
                            R.string.settings_backup_password_unavailable
                        }
                    BackupService.CloudBackupOutcome.NOT_CONFIGURED -> R.string.settings_backup_configure_first
                    BackupService.CloudBackupOutcome.WRITE_FAILED,
                    BackupService.CloudBackupOutcome.DEVICE_CONFIRMATION_PENDING,
                    -> R.string.cloud_backup_backup_failed
                }
                val verified = outcome == BackupService.CloudBackupOutcome.SUCCESS
                confirmedPlainUpload = verified && manualFile == Ux89CloudBackupFile.UNENCRYPTED
                if (verified) operations.uploadVerified(id)
                receipt = context.getString(outcomeText)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w("CloudBackupPage", "Upload failed: " + error.javaClass.simpleName)
                receipt = context.getString(R.string.cloud_backup_backup_failed)
            }
        }
    }

    fun updateAutoBackup(enabled: Boolean, acceptUnencrypted: Boolean = false) {
        if (enabled == cloudConfig.autoSync || changingSchedule || savingDraft || operations.active != null) return
        if (enabled) {
            if (!cloudConfig.isConfigured) {
                MuseToast.show(context.getString(R.string.settings_backup_configure_first))
                return
            }
            if (!ready()) return
            if (autoFile == Ux89CloudBackupFile.PASSWORD_UNAVAILABLE) {
                MuseToast.show(context.getString(R.string.settings_backup_password_unavailable))
                showPasswordEditor = true
                return
            }
            if (autoFile == Ux89CloudBackupFile.UNENCRYPTED && !acceptUnencrypted) {
                plaintextAction = CloudPlaintextAction.ENABLE_AUTO
                return
            }
        }
        changingSchedule = true
        scope.launch {
            try {
                resultOf {
                    val current = settings.cloudBackupConfigFlow.first()
                    val sameMode = !enabled ||
                        ux89CloudBackupFile(current, backupService.usesDeviceBackups(current), includeSecrets = false) == autoFile
                    if (current.operationConfig() != target || !sameMode ||
                        (enabled && ux89CloudDraftDirty(draft, current, passwordEdited))
                    ) {
                        MuseToast.show(context.getString(R.string.ux89_cloud_config_changed))
                    } else {
                        settings.updateCloudSchedule(current, enabled = enabled)
                    }
                }.onError { _, _ -> MuseToast.show(localizedResources.getString(R.string.cloud_backup_config_save_failed)) }
            } finally {
                changingSchedule = false
            }
        }
    }

    if (onboardingDeviceBackups) {
        DeviceBackupAccessPage(backupService, includeSecrets, onBack = { onboardingDeviceBackups = false })
        return
    }

    val displayedTest = testResult?.takeIf { testedDraft == draft }
    val testFeedback = rememberSettingsFeedback(displayedTest)
    val connectionEditor: @Composable () -> Unit = {
        val setupTitle: (@Composable () -> Unit)? = if (cloudConfig.isConfigured) {
            null
        } else {
            { Text(stringResource(R.string.cloud_backup_section_config)) }
        }
        CardGroup(title = setupTitle) {
            if (cloudConfig.isConfigured) {
                navigationItem(
                    key = "cloud_connection_editor",
                    title = stringResource(R.string.cloud_backup_section_config),
                    icon = MuseIcons.server,
                    expanded = showConnection,
                    subtitle = cloudBackupTargetLabel(cloudConfig),
                    titleMaxLines = Int.MAX_VALUE,
                    onClick = { showConnection = !showConnection },
                )
            }
            if (showConnection || !cloudConfig.isConfigured) {
                // 启用开关(切换 type 在 none / 之前类型之间)
                switchItem(
                    key = "cloud_backup_enable",
                    title = stringResource(R.string.cloud_backup_enable),
                    subtitle = when (draft.type) {
                        "s3" -> stringResource(R.string.cloud_backup_type_s3)
                        "webdav" -> stringResource(R.string.cloud_backup_type_webdav)
                        else -> stringResource(R.string.cloud_backup_type_none)
                    },
                    checked = draft.type != "none",
                    onCheckedChange = { enabled ->
                        // 启用时回退到之前用过的类型(默认 webdav);禁用时置 none 但保留字段
                        draft = draft.copy(
                            type = if (enabled) {
                                if (draft.s3Endpoint.isNotBlank() || draft.s3Bucket.isNotBlank()) "s3" else "webdav"
                            } else {
                                "none"
                            },
                        )
                    },
                    leadingContent = {
                        Icon(
                            imageVector = MuseIcons.cloud,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                )
                // 类型选择(只在启用时显示)
                if (draft.type != "none") {
                    content(key = "cloud_backup_type") {
                        CloudTypePicker(
                            value = draft.type,
                            onValueChange = { draft = draft.copy(type = it) },
                        )
                    }
                    // 按类型显示字段表单。两种类型共用同一个 content 块:
                    // 各占一个条目时,切换类型会在卡片里留下一条多余的分隔线。
                    // 走到这里 type 必然是 webdav 或 s3(外层已排除 none)。
                    content(key = "cloud_backup_fields") {
                        if (draft.type == "webdav") {
                            WebDavFields(draft = draft, onDraftChange = { draft = it })
                        } else {
                            S3Fields(draft = draft, onDraftChange = { draft = it })
                        }
                    }
                    // 加密密码(通用)
                    content(key = "cloud_backup_encrypt_password") {
                        EncryptionPasswordField(
                            password = draft.backupPassword,
                            onPasswordChange = ::editBackupPassword,
                            status = when {
                                clearingPassword -> stringResource(R.string.ux89_cloud_password_pending_clear)
                                draft.backupPassword != cloudConfig.backupPassword ->
                                    stringResource(R.string.ux89_cloud_password_pending_save)
                                cloudConfig.backupPassword.isNotBlank() ->
                                    stringResource(R.string.ux89_cloud_password_saved)
                                cloudConfig.backupPasswordSet ->
                                    stringResource(R.string.settings_backup_password_unavailable)
                                else -> null
                            },
                        )
                    }
                }
                // 测试连接:并入配置卡片,loading 期间忽略点击,避免并发探测同一份配置。
                actionItem(
                    key = "cloud_backup_test",
                    title = stringResource(R.string.cloud_backup_test_connection),
                    onClick = testConnection@{
                        // 配置不全时给出提示而不是静默无反应:禁用的行既点不动也不说明原因。
                        testedDraft = draft
                        testResult = null
                        if (!draft.isConfigured) {
                            testResult = false
                            return@testConnection
                        }
                        testing = true
                        scope.launch {
                            val tested = draft
                            val ok = try {
                                resultOf { withContext(Dispatchers.IO) { cloudBackupService.testConnection(tested) } }.getOrNull() == true
                            } finally {
                                testing = false
                            }
                            if (draft != tested) return@launch
                            testResult = ok
                        }
                    },
                    enabled = !testing,
                    loading = testing,
                    titleMaxLines = Int.MAX_VALUE,
                )
                if (displayedTest != null) {
                    content(key = "cloud_backup_test_result") {
                        val color = if (displayedTest) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error
                        Text(
                            stringResource(if (displayedTest) R.string.cloud_backup_test_success else R.string.cloud_backup_test_failed),
                            modifier = Modifier.settingsFeedback(testFeedback, color).padding(MusePaddings.cardInner)
                                .semantics { liveRegion = LiveRegionMode.Polite },
                            style = MaterialTheme.typography.bodyMedium,
                            color = color,
                        )
                    }
                }
            }
        }
    }

    SettingsFormScaffold(
        title = stringResource(R.string.cloud_backup_page_title),
        dirty = draftDirty,
        saving = savingDraft,
        saveEnabled = !changingSchedule && operation == null,
        onSave = { persistDraft() },
        onDismiss = onBack,
    ) {
        if (!cloudConfig.isConfigured) {
            item(key = "cloud_backup_config_group") { connectionEditor() }
        }

        // ── 2. 操作分组 ──
        item(key = "cloud_backup_actions_group") {
            CardGroup(title = { Text(stringResource(R.string.cloud_backup_section_actions)) }) {
                backupOperationStatus(operation?.phaseText(destination), operations.lastCloud?.resultText(destination)) {
                    openRun = operation?.id
                }
                content(key = "cloud_backup_upload_plan") {
                    CloudBackupUploadPlan(cloudConfig, manualFile, draftDirty, includeSecrets)
                }
                if (cloudConfig.lastSyncAt > 0L) {
                    content(key = "cloud_backup_last_sync") {
                        val locale = androidx.compose.ui.platform.LocalConfiguration.current.primaryLocale()
                        val formatted = remember(cloudConfig.lastSyncAt, locale) {
                            java.text.DateFormat.getDateTimeInstance(
                                java.text.DateFormat.MEDIUM,
                                java.text.DateFormat.SHORT,
                                locale,
                            ).format(Date(cloudConfig.lastSyncAt))
                        }
                        Text(
                            stringResource(R.string.ui106_safety_last_sync, formatted),
                            modifier = Modifier.padding(MusePaddings.cardInner),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                if (manualFile == Ux89CloudBackupFile.PASSWORD_UNAVAILABLE ||
                    manualFile == Ux89CloudBackupFile.CREDENTIALS_REQUIRE_PASSWORD
                ) {
                    actionItem(
                        key = "cloud_backup_setup_password",
                        title = stringResource(R.string.ux89_cloud_set_password),
                        onClick = { showPasswordEditor = true },
                        enabled = canOpenDeviceBackups,
                    )
                }
                item(
                    key = "cloud_backup_now",
                    onClick = if (operation != null) {
                        null
                    } else {
                        {
                            if (manualFile == Ux89CloudBackupFile.ENCRYPTED || manualFile == Ux89CloudBackupFile.UNENCRYPTED) {
                                if (ready()) uploadScopeVisible = true
                            } else {
                                startCloudUpload()
                            }
                        }
                    },
                    leadingContent = {
                        Icon(
                            imageVector = MuseIcons.cloudUpload,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                    headlineContent = { Text(stringResource(R.string.cloud_backup_backup_now)) },
                )
                item(
                    key = "cloud_backup_restore_latest",
                    onClick = restoreLatest@{
                        if (!cloudConfig.isConfigured) {
                            MuseToast.show(localizedResources.getString(R.string.settings_backup_configure_first))
                            return@restoreLatest
                        }
                        if (!ready()) return@restoreLatest
                        if (usesDeviceBackups == true) {
                            openDeviceBackups()
                            return@restoreLatest
                        }
                        // U-4: 覆盖式恢复,先弹确认框,确认后再在 onConfirm 里执行实际恢复
                        pendingRestore = CloudRestoreSelection(fileName = null)
                    },
                    leadingContent = {
                        Icon(
                            imageVector = MuseIcons.cloudDownload,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                    headlineContent = { Text(stringResource(R.string.cloud_backup_restore_latest)) },
                    supportingContent = {
                        Text(
                            if (cloudConfig.isConfigured) {
                                stringResource(R.string.settings_backup_restore_subtitle_configured)
                            } else {
                                stringResource(R.string.settings_backup_upload_subtitle_unconfigured)
                            },
                        )
                    },
                )
                navigationItem(
                    key = "cloud_backup_devices",
                    title = stringResource(R.string.device_backup_title),
                    icon = MuseIcons.shield,
                    titleMaxLines = Int.MAX_VALUE,
                    enabled = canOpenDeviceBackups,
                    onClick = {
                        when {
                            !cloudConfig.isConfigured -> MuseToast.show(
                                localizedResources.getString(R.string.settings_backup_configure_first),
                            )
                            draftDirty -> MuseToast.show(localizedResources.getString(R.string.device_backup_save_config))
                            else -> openDeviceBackups()
                        }
                    },
                )
            }
        }

        // ── 3. 远端备份列表 ──
        item(key = "cloud_backup_remote_group") {
            CardGroup(title = { Text(stringResource(R.string.cloud_backup_section_remote)) }) {
                item(
                    key = "cloud_backup_refresh",
                    onClick = refreshList@{
                        if (listLoading) return@refreshList
                        if (!cloudConfig.isConfigured) {
                            MuseToast.show(localizedResources.getString(R.string.settings_backup_configure_first))
                            return@refreshList
                        }
                        if (draftDirty) {
                            MuseToast.show(localizedResources.getString(R.string.device_backup_save_config))
                        } else {
                            refresh++
                        }
                    },
                    leadingContent = {
                        Icon(
                            imageVector = MuseIcons.refresh,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                    headlineContent = { Text(stringResource(R.string.cloud_backup_refresh_list)) },
                )
                when {
                    !cloudConfig.isConfigured -> content(key = "cloud_backup_list_unconfigured") {
                        CloudListNotice(stringResource(R.string.settings_backup_status_unconfigured))
                    }
                    listLoading -> content(key = "cloud_backup_list_loading") {
                        CloudListLoading()
                    }
                    listLoadFailed -> content(key = "cloud_backup_list_failed") {
                        MuseErrorStateBox(
                            message = stringResource(R.string.cloud_backup_list_load_failed),
                            onRetry = { refresh++ },
                        )
                    }
                    remoteBackups.isEmpty() -> content(key = "cloud_backup_list_empty") {
                        CloudListNotice(stringResource(R.string.cloud_backup_list_empty))
                    }
                    else -> remoteBackups.forEach { backup ->
                        content(key = "cloud_backup_file_${backup.fileName}") {
                            RemoteBackupRow(
                                backup = backup,
                                // 上传 / 恢复 / 删除互斥:任一进行中都不接受另一项操作,
                                // 否则同一份归档会被并发改写或删除。
                                actionsEnabled = canUseBackupActions && !draftDirty,
                                onDelete = { confirmDeleteFile = backup.fileName },
                                onRestore = { pendingRestore = CloudRestoreSelection(backup.fileName) },
                                isDeleting = deleting == backup.fileName,
                            )
                        }
                    }
                }
            }
        }

        if (cloudConfig.isConfigured) {
            item(key = "cloud_backup_config_group") { connectionEditor() }
        }

        // ── 4. 自动备份 ──
        item(key = "cloud_backup_auto_group") {
            CardGroup(title = { Text(stringResource(R.string.cloud_backup_section_auto)) }) {
                if (cloudConfig.isConfigured && (
                        includeSecrets ||
                            cloudConfig.autoSync || autoFile == Ux89CloudBackupFile.PASSWORD_UNAVAILABLE
                        )
                ) {
                    content(key = "cloud_backup_auto_plan") {
                        CloudBackupUploadPlan(cloudConfig, autoFile, showNoCredentials = includeSecrets)
                    }
                }
                switchItem(
                    key = "cloud_backup_auto_enable",
                    title = stringResource(R.string.cloud_backup_auto_enable),
                    checked = cloudConfig.autoSync,
                    enabled = !changingSchedule && !savingDraft && operation == null,
                    onCheckedChange = { updateAutoBackup(it) },
                    leadingContent = {
                        Icon(
                            imageVector = MuseIcons.calendarTime,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                )
                if (cloudConfig.autoSync) {
                    // 1..30 共 30 个取值,steps = 30-2 = 28。
                    // 单位走资源:硬编码"天"会让英文界面出现"3 天"这种半中半英的读数。
                    // 松手才落盘:拖动中每帧写 DataStore 会持续触发配置流重组,
                    // 拖动手感与滑块位置都会一起抖。
                    content(key = "auto_sync_interval") {
                        SettingsSliderRow(
                            icon = MuseIcons.clock,
                            title = stringResource(R.string.cloud_backup_interval_label),
                            value = intervalDays,
                            valueRange = IntervalDaysRange,
                            steps = INTERVAL_STEPS,
                            valueText = pluralStringResource(
                                R.plurals.cloud_backup_interval_days,
                                intervalDays.roundToInt(),
                                intervalDays.roundToInt(),
                            ),
                            onValueChange = { intervalDays = it },
                            onValueChangeFinished = {
                                val days = intervalDays.roundToInt().coerceIn(MIN_INTERVAL_DAYS, MAX_INTERVAL_DAYS)
                                val hours = days * DAY_HOURS
                                if (hours != cloudConfig.autoSyncIntervalHours) {
                                    scope.launch {
                                        resultOf { settings.updateCloudSchedule(cloudConfig, hours = hours) }
                                            .onError { _, _ ->
                                                intervalDays = intervalDaysOf(cloudConfig)
                                                MuseToast.show(localizedResources.getString(R.string.cloud_backup_config_save_failed))
                                            }
                                    }
                                }
                            },
                        )
                    }
                    // v1.134 P2-3: 短间隔警示 — 间隔 ≤ 2 天时提示流量/电量代价(仅提示,不拦截)。
                    if (intervalDays.roundToInt() <= SHORT_INTERVAL_WARNING_DAYS) {
                        content(key = "auto_sync_interval_hint") {
                            Text(
                                text = stringResource(R.string.cloud_backup_interval_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.tertiary,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(MusePaddings.cardInner),
                            )
                        }
                    }
                }
            }
        }
    }

    if (uploadScopeVisible) {
        BackupExportScopeDialog(
            service = backupService,
            includeSecrets = includeSecrets,
            localFile = false,
            onDismiss = { uploadScopeVisible = false },
            onConfirm = { request ->
                uploadScopeVisible = false
                startCloudUpload(categories = request.categories)
            },
        )
    }

    plaintextAction?.let { action ->
        CloudPlaintextConfirmation(
            action = action,
            config = if (action == CloudPlaintextAction.SAVE_WITH_AUTO) draftForSave else cloudConfig,
            onCancel = { plaintextAction = null },
            onSetPassword = {
                plaintextAction = null
                showPasswordEditor = true
            },
            onConfirm = {
                plaintextAction = null
                when (action) {
                    CloudPlaintextAction.UPLOAD -> startCloudUpload(acceptUnencrypted = true, categories = pendingCloudScope)
                    CloudPlaintextAction.ENABLE_AUTO -> updateAutoBackup(enabled = true, acceptUnencrypted = true)
                    CloudPlaintextAction.SAVE_WITH_AUTO -> persistDraft(acceptUnencryptedAuto = true)
                }
            },
        )
    }
    if (showPasswordEditor) {
        CloudBackupPasswordEditor(
            onDismiss = { showPasswordEditor = false },
            onApply = {
                editBackupPassword(it)
                showPasswordEditor = false
            },
        )
    }

    // 操作进度对话框(测试连接不弹窗,只显示按钮内 spinner)
    if (operation != null && openRun == operation.id) {
        BackupRunDialog(operation, operations, destination) { openRun = null }
    }

    val pendingDeleteFile = confirmDeleteFile
    if (pendingDeleteFile != null) {
        ConfirmDeleteDialog(
            title = stringResource(R.string.common_delete),
            itemName = pendingDeleteFile,
            consequence = stringResource(R.string.cloud_backup_delete_consequence),
            onConfirm = {
                confirmDeleteFile = null
                if (ready()) {
                    deleting = pendingDeleteFile
                    scope.launch {
                        val ok = try {
                            resultOf {
                                backupService.deleteCloudArchive(target, pendingDeleteFile)
                            }.getOrNull() == true
                        } finally {
                            deleting = null
                        }
                        MuseToast.show(
                            localizedResources.getString(
                                if (ok) {
                                    R.string.cloud_backup_delete_success
                                } else {
                                    R.string.cloud_backup_delete_failed
                                },
                            ),
                        )
                        if (ok) refresh++
                    }
                }
            },
            onDismiss = { confirmDeleteFile = null },
        )
    }

    pendingRestore?.let { selection ->
        CloudRestorePreviewDialog(
            fileName = selection.fileName,
            target = target,
            backupService = backupService,
            onDismiss = { pendingRestore = null },
            onRestore = { prepared, choice ->
                pendingRestore = null
                openRun = operations.start(BackupAction.CLOUD_RESTORE, destination, prepared) {
                    resultOf {
                        check(settings.cloudBackupConfigFlow.first().operationConfig() == target)
                        beginTransfer()
                        backupService.importPrepared(context.applicationContext, prepared, choice)
                    }
                        .onSuccess { (sessions, messages) ->
                            receipt = if (choice.selective != null) {
                                scopedBackupReceipt(localizedResources, backupService.lastImportSummary)
                            } else {
                                localizedResources.getString(R.string.cloud_backup_restore_success, sessions, messages)
                            }
                        }
                        .onError { _, error ->
                            Logger.w("CloudBackupPage", "Cloud backup restore failed", error)
                            if (error is io.zer0.muse.backup.BackupRestoreChanged) {
                                MuseToast.show(localizedResources.getString(R.string.ui107_backup_restore_changed))
                            }
                            receipt = localizedResources.getString(
                                if (error is io.zer0.muse.backup.BackupRestoreChanged) R.string.ui107_backup_restore_changed
                                else R.string.cloud_backup_restore_failed_title,
                            )
                            failedRestore = selection
                        }
                }
            },
        )
    }

    failedRestore?.let { selection ->
        MuseDialog(
            onDismissRequest = { failedRestore = null },
            title = stringResource(R.string.cloud_backup_restore_failed_title),
            content = { Text(stringResource(R.string.cloud_backup_restore_failed_desc)) },
            confirmText = stringResource(R.string.common_retry),
            onConfirm = {
                failedRestore = null
                pendingRestore = selection
            },
            onDismiss = { failedRestore = null },
        )
    }
}

private data class CloudRestoreSelection(val fileName: String?)

/** 自动备份间隔下限(天)。 */
private const val MIN_INTERVAL_DAYS = 1

/** 自动备份间隔上限(天)。 */
private const val MAX_INTERVAL_DAYS = 30

/** 一天的小时数 —— 滑块的"天"读数要落盘成 [CloudBackupConfig.autoSyncIntervalHours]。 */
private const val DAY_HOURS = 24

/** 间隔档位:1..30 天共 30 个取值,Material steps 语义下中间停点 = 30-2。 */
private const val INTERVAL_STEPS = MAX_INTERVAL_DAYS - 2

/** 低于等于该天数时给出流量 / 电量警示。 */
private const val SHORT_INTERVAL_WARNING_DAYS = 2

/** 滑块的取值区间(天)。 */
private val IntervalDaysRange = MIN_INTERVAL_DAYS.toFloat()..MAX_INTERVAL_DAYS.toFloat()

/**
 * 把持久化的间隔小时数换算成滑块的天数读数。
 *
 * 必须取整到"天"这一档:滑块只有 1..30 的整档停点,而历史配置可能存成 36 小时
 * 这类非整天值 —— 不取整就会出现"拇指停在第 1 档、右侧却读作 2 天"的自相矛盾。
 */
private fun intervalDaysOf(config: CloudBackupConfig): Float = (config.autoSyncIntervalHours / DAY_HOURS.toFloat())
    .roundToInt()
    .coerceIn(MIN_INTERVAL_DAYS, MAX_INTERVAL_DAYS)
    .toFloat()

/**
 * 云存储类型选择(WebDAV / S3 兼容存储)。
 */
@Composable
private fun CloudTypePicker(value: String, onValueChange: (String) -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(MusePaddings.cardInner),
    ) {
        MuseDropdown(
            value = value,
            onValueChange = onValueChange,
            label = stringResource(R.string.cloud_backup_type_label),
            options = listOf(
                "webdav" to stringResource(R.string.cloud_backup_type_webdav),
                "s3" to stringResource(R.string.cloud_backup_type_s3),
            ),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * 远端备份列表的空态 / 未配置提示。
 */
@Composable
private fun CloudListNotice(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(MusePaddings.cardInner),
    )
}

/**
 * 远端备份列表的加载态(转圈 + 文字,居中)。
 */
@Composable
private fun CloudListLoading() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(MusePaddings.cardInner),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        MuseSpinner(size = MuseIconSizes.iconMedium)
        Spacer(Modifier.width(MusePaddings.contentGap))
        // 取剩余宽度 + 限行:行内文字在大字号下不逐字换行,居中对齐保持原视觉。
        Text(
            text = stringResource(R.string.cloud_backup_list_loading),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * WebDAV 字段表单(URL / 用户名 / 密码 / 远程目录)。
 *
 * 外层是单层 [Column](只加一份卡片内边距):字段直接铺在卡片里,
 * 不再套一层带内边距的列表行,避免双重缩进。
 */
@Composable
private fun WebDavFields(draft: CloudBackupConfig, onDraftChange: (CloudBackupConfig) -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(MusePaddings.cardInner),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
    ) {
        MuseTextField(
            value = draft.webdavUrl,
            onValueChange = { onDraftChange(draft.copy(webdavUrl = it)) },
            label = { Text(stringResource(R.string.settings_backup_webdav_url)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        MuseTextField(
            value = draft.webdavUsername,
            onValueChange = { onDraftChange(draft.copy(webdavUsername = it)) },
            label = { Text(stringResource(R.string.settings_backup_username)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        // 密码走统一的密钥输入组件:掩码 + 眼睛按钮由组件自己持有,不再由页面传显隐开关。
        MuseSecretTextField(
            value = draft.webdavPassword,
            onValueChange = { onDraftChange(draft.copy(webdavPassword = it)) },
            label = stringResource(R.string.settings_backup_password),
            modifier = Modifier.fillMaxWidth(),
        )
        MuseTextField(
            value = draft.webdavPath,
            onValueChange = { onDraftChange(draft.copy(webdavPath = it)) },
            label = { Text(stringResource(R.string.settings_backup_remote_dir)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * S3 字段表单(Endpoint / Region / Bucket / AccessKey / SecretKey / KeyPrefix)。
 */
@Composable
private fun S3Fields(draft: CloudBackupConfig, onDraftChange: (CloudBackupConfig) -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(MusePaddings.cardInner),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
    ) {
        MuseTextField(
            value = draft.s3Endpoint,
            onValueChange = { onDraftChange(draft.copy(s3Endpoint = it)) },
            label = { Text(stringResource(R.string.settings_backup_endpoint)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        MuseTextField(
            value = draft.s3Region,
            onValueChange = { onDraftChange(draft.copy(s3Region = it)) },
            label = { Text(stringResource(R.string.settings_backup_region)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        MuseTextField(
            value = draft.s3Bucket,
            onValueChange = { onDraftChange(draft.copy(s3Bucket = it)) },
            label = { Text(stringResource(R.string.settings_backup_bucket)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        // AccessKey 是账号标识,可读无妨;SecretKey 才是凭据,必须掩码。
        MuseTextField(
            value = draft.s3AccessKey,
            onValueChange = { onDraftChange(draft.copy(s3AccessKey = it)) },
            label = { Text(stringResource(R.string.settings_backup_access_key)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        MuseSecretTextField(
            value = draft.s3SecretKey,
            onValueChange = { onDraftChange(draft.copy(s3SecretKey = it)) },
            label = stringResource(R.string.settings_backup_secret_key),
            modifier = Modifier.fillMaxWidth(),
        )
        MuseTextField(
            value = draft.s3KeyPrefix,
            onValueChange = { onDraftChange(draft.copy(s3KeyPrefix = it)) },
            label = { Text(stringResource(R.string.settings_backup_key_prefix)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
        )
    }
}

@Composable
private fun EncryptionPasswordField(password: String, onPasswordChange: (String) -> Unit, status: String?) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
    ) {
        MuseSecretTextField(
            value = password,
            onValueChange = onPasswordChange,
            label = stringResource(R.string.settings_backup_encrypt_password),
            modifier = Modifier.fillMaxWidth(),
        )
        if (status != null) CloudBackupPlanText(status)
    }
}

private enum class CloudPlaintextAction { UPLOAD, ENABLE_AUTO, SAVE_WITH_AUTO }

@Composable
private fun CloudPlaintextConfirmation(
    action: CloudPlaintextAction,
    config: CloudBackupConfig,
    onCancel: () -> Unit,
    onSetPassword: () -> Unit,
    onConfirm: () -> Unit,
) {
    val title = when (action) {
        CloudPlaintextAction.UPLOAD -> R.string.ux89_cloud_confirm_upload_title
        CloudPlaintextAction.ENABLE_AUTO, CloudPlaintextAction.SAVE_WITH_AUTO -> R.string.ux89_cloud_confirm_auto_title
    }
    val confirm = when (action) {
        CloudPlaintextAction.UPLOAD -> R.string.ux89_cloud_confirm_upload
        CloudPlaintextAction.ENABLE_AUTO -> R.string.ux89_cloud_confirm_auto
        CloudPlaintextAction.SAVE_WITH_AUTO -> R.string.ux89_cloud_confirm_save
    }
    MuseDialog(
        onDismissRequest = onCancel,
        title = stringResource(title),
        confirmText = stringResource(confirm),
        onConfirm = onConfirm,
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                if (action == CloudPlaintextAction.SAVE_WITH_AUTO) {
                    Text(stringResource(R.string.ux89_cloud_confirm_save_auto, cloudBackupTargetLabel(config), UX89_CLOUD_LATEST_COPY))
                } else {
                    Text(cloudBackupPlanText(config, Ux89CloudBackupFile.UNENCRYPTED))
                }
                MuseCapsuleButton(
                    text = stringResource(R.string.ux89_cloud_set_password),
                    onClick = onSetPassword,
                    variant = IosCapsuleButtonVariant.Text,
                )
            }
        },
    )
}

@Composable
private fun CloudBackupPasswordEditor(onDismiss: () -> Unit, onApply: (String) -> Unit) {
    var password by remember { mutableStateOf("") }
    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.ux89_cloud_set_password),
        confirmText = stringResource(R.string.ux89_cloud_password_apply),
        confirmEnabled = password.isNotBlank(),
        onConfirm = { onApply(password) },
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                MuseSecretTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = stringResource(R.string.settings_backup_encrypt_password),
                    modifier = Modifier.fillMaxWidth(),
                )
                CloudBackupPlanText(stringResource(R.string.ux89_cloud_password_pending_save))
            }
        },
    )
}

@Composable
private fun CloudBackupUploadPlan(
    config: CloudBackupConfig,
    file: Ux89CloudBackupFile,
    draftDirty: Boolean = false,
    includeSecrets: Boolean = false,
    showNoCredentials: Boolean = false,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
    ) {
        CloudBackupPlanText(cloudBackupPlanText(config, file))
        if (draftDirty) {
            CloudBackupPlanText(
                stringResource(
                    if (config.isConfigured) R.string.ux89_cloud_using_saved else R.string.device_backup_save_config,
                ),
            )
        }
        if (includeSecrets && (file == Ux89CloudBackupFile.ENCRYPTED || file == Ux89CloudBackupFile.DEVICE_ENCRYPTED)) {
            CloudBackupPlanText(stringResource(R.string.settings_backup_include_secrets))
        }
        if (showNoCredentials) CloudBackupPlanText(stringResource(R.string.ux89_cloud_auto_no_credentials))
    }
}

@Composable
private fun cloudBackupTargetLabel(config: CloudBackupConfig): String {
    val service = when (config.type) {
        "webdav" -> R.string.cloud_backup_type_webdav
        "s3" -> R.string.cloud_backup_type_s3
        else -> R.string.cloud_backup_type_none
    }
    return config.ux89CloudTargetLabel(stringResource(service))
}

@Composable
private fun cloudBackupPlanText(config: CloudBackupConfig, file: Ux89CloudBackupFile): String {
    val service = cloudBackupTargetLabel(config)
    return when (file) {
        Ux89CloudBackupFile.NOT_CONFIGURED -> stringResource(R.string.settings_backup_upload_subtitle_unconfigured)
        Ux89CloudBackupFile.MODE_UNAVAILABLE -> stringResource(R.string.ux89_cloud_mode_for_target, service)
        Ux89CloudBackupFile.DEVICE_ENCRYPTED -> stringResource(R.string.ux89_cloud_device_plan, service)
        Ux89CloudBackupFile.PASSWORD_UNAVAILABLE ->
            stringResource(R.string.ux89_cloud_blocked_plan, service, stringResource(R.string.settings_backup_password_unavailable))
        Ux89CloudBackupFile.CREDENTIALS_REQUIRE_PASSWORD ->
            stringResource(
                R.string.ux89_cloud_blocked_plan,
                service,
                stringResource(R.string.cloud_backup_provider_secrets_require_password),
            )
        Ux89CloudBackupFile.ENCRYPTED, Ux89CloudBackupFile.UNENCRYPTED -> stringResource(
            R.string.ux89_cloud_standard_plan,
            service,
            stringResource(
                if (file == Ux89CloudBackupFile.ENCRYPTED) {
                    R.string.ux89_cloud_file_encrypted
                } else {
                    R.string.ux89_cloud_file_unencrypted
                },
            ),
            UX89_CLOUD_LATEST_COPY,
        )
    }
}

@Composable
private fun CloudBackupPlanText(text: String) {
    Text(text = text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/**
 * 单条远端备份行 — 文件名 + 时间 + 大小 + 恢复 / 删除按钮。
 *
 * @param actionsEnabled 为 false 时两个动作都不可点(另一项操作正在进行)。
 */
@Composable
private fun RemoteBackupRow(
    backup: RemoteBackup,
    actionsEnabled: Boolean,
    onRestore: () -> Unit,
    onDelete: () -> Unit,
    isDeleting: Boolean,
) {
    val fmt = remember { SimpleDateFormat(MuseDateFormats.DATE_TIME_FULL, Locale.getDefault()) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(MusePaddings.cardInner),
    ) {
        Text(
            text = if ("-selected-" in backup.fileName) {
                stringResource(R.string.ui107_backup_cloud_selected)
            } else {
                backup.fileName
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            // 远端文件名由时间戳拼成,可能很长;限两行并省略,避免单行撑高整张卡片。
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(MusePaddings.tightGap))
        Text(
            text = buildString {
                if (backup.lastModified > 0) {
                    append(fmt.format(Date(backup.lastModified)))
                }
                if (backup.size > 0) {
                    if (isNotEmpty()) append(" · ")
                    append(formatSize(backup.size))
                }
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(MusePaddings.contentGap))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 图标按钮必须自带描述:否则无障碍只剩一个"按钮",读不出是恢复还是删除。
            MuseTactileButton(
                icon = MuseIcons.cloudDownload,
                onClick = onRestore,
                contentDescription = stringResource(R.string.cloud_backup_restore_this),
                enabled = actionsEnabled,
            )
            Spacer(Modifier.width(MusePaddings.contentGap))
            if (isDeleting) {
                io.zer0.muse.ui.common.state.MuseSpinner(size = MuseIconSizes.iconMedium)
            } else {
                MuseTactileButton(
                    icon = MuseIcons.trash,
                    onClick = onDelete,
                    contentDescription = stringResource(R.string.common_delete),
                    enabled = actionsEnabled,
                )
            }
        }
    }
}

/** 把字节数格式化为 KB/MB/GB。 */
private fun formatSize(bytes: Long): String = FileSizeFormatter.format(bytes)

internal suspend fun BackupRun.uploadIfVerified(
    current: CloudBackupConfig?,
    includeSecrets: Boolean,
    transfer: suspend (CloudBackupConfig, Boolean) -> BackupService.CloudBackupOutcome,
): BackupService.CloudBackupOutcome? {
    if (current == null) return null
    beginTransfer()
    return transfer(current, includeSecrets)
}
