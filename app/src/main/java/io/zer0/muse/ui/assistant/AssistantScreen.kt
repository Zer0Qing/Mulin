package io.zer0.muse.ui.assistant

import android.view.ViewConfiguration
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.Result
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.ui.settings.SettingsSearchFocus
import io.zer0.muse.ui.settings.rememberSearchListContent
import io.zer0.muse.ui.settings.settingsSearchTarget
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantCardExporter
import io.zer0.muse.data.assistant.AssistantCardImportBridge
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.assistant.CharacterCardImporter
import io.zer0.muse.data.assistant.CharacterCardPreview
import io.zer0.muse.data.assistant.PersonaDiff
import io.zer0.muse.data.assistant.PersonaFieldChange
import io.zer0.muse.data.assistant.RoleExportPolicy
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.common.animation.museSharedElement
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseActionSheetRow
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseRadioIndicator
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTwoPageTabs
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.AssistantAvatar
import io.zer0.muse.ui.common.museAnimateItem
import io.zer0.muse.ui.common.navigation.MuseCompactTitleHeader
import io.zer0.muse.ui.common.settings.ConfirmDeleteDialog
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.common.surface.museSafeTopInsetPadding
import io.zer0.muse.ui.theme.MuseAvatarSize
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.titleSmallStrong
import io.zer0.muse.util.launchSafely
import java.io.File
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

@Composable
fun AssistantScreen(
    onBack: () -> Unit,
    onOpenDetail: (String) -> Unit,
    viewModel: ChatViewModel = koinInject(),
    resourcesSection: (@Composable () -> Unit)? = null,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val repo: AssistantRepository = koinInject()
    val configBundles = rememberAssistantConfigBundleActions()
    val settings: SettingsRepository = koinInject()
    val defaultAssistantId by settings.defaultAssistantIdFlow.collectAsStateWithLifecycle(initialValue = null)
    // 前端修复 (持久化-2): Boolean 弹窗态改 rememberSaveable
    var showDefaultAssistantPicker by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // 前端修复 (持久化-2): AssistantEntity 无法直接 saveable,改为存 id(String) 再查找
    var actionSheetAssistantId by rememberSaveable { mutableStateOf<String?>(null) }
    var disableTargetId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteTargetId by rememberSaveable { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    var exportTargetId by rememberSaveable { mutableStateOf<String?>(null) }
    // 导出前先看身份、技能、图片、记忆各多少，默认不带私人内容。
    var exportPreviewTarget by remember { mutableStateOf<AssistantEntity?>(null) }
    // v2.x: 待确认导入的角色卡(解析完成,用户确认后才写入)
    var pendingImportCard by remember { mutableStateOf<AssistantCardExporter.ParsedCard?>(null) }
    var pendingSillyTavernPreview by remember { mutableStateOf<CharacterCardPreview?>(null) }

    // 前端修复 (持久化-2): 由保存的 id 反查实体(列表来自 ViewModel state,进程重建后仍可恢复;
    // id 找不到时反查为 null,弹窗自然不显示,安全降级)
    val actionSheetAssistant = actionSheetAssistantId?.let { id -> state.assistants.find { it.id == id } }
    val deleteTarget = deleteTargetId?.let { id -> state.assistants.find { it.id == id } }

    // i18n: 预提取字符串资源
    val screenTitle = stringResource(R.string.ui106_assistant_management)
    val importCardCd = stringResource(R.string.assistant_import_card_cd)
    val importPreviewTitle = stringResource(R.string.assistant_import_preview_title)
    val importPreviewConfirm = stringResource(R.string.assistant_import_preview_confirm)
    val unnamedText = stringResource(R.string.assistant_unnamed)
    val currentText = stringResource(R.string.assistant_current)
    val moreCd = stringResource(R.string.assistant_more_cd)
    val newActionText = stringResource(R.string.assistant_new_action)
    val moveUpText = stringResource(R.string.assistant_move_up)
    val moveDownText = stringResource(R.string.assistant_move_down)
    val cloneText = stringResource(R.string.assistant_clone)
    val exportCardText = stringResource(R.string.assistant_export_card)
    val deleteText = stringResource(R.string.common_delete)
    val deleteDialogTitle = stringResource(R.string.assistant_delete_title)
    val importSillyTavernText = stringResource(R.string.assistant_import_sillytavern)
    val toastSillyTavernImported = stringResource(R.string.assistant_toast_sillytavern_imported)
    val defaultAssistantTitle = stringResource(R.string.assistant_default_title)
    val defaultAssistantPickerTitle = stringResource(R.string.assistant_default_picker_title)
    val defaultAssistantHint = stringResource(R.string.assistant_default_hint)
    var showDisabled by rememberSaveable { mutableStateOf(false) }
    val newAssistantName = stringResource(R.string.assistant_new_default_name)
    val createFailed = stringResource(R.string.assistant_create_failed)
    val createActionFocus = remember { FocusRequester() }
    var createActionFocused by remember { mutableStateOf(false) }
    var restoreCreateActionFocus by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    LaunchedEffect(restoreCreateActionFocus, creating) {
        if (restoreCreateActionFocus && !creating) {
            createActionFocus.requestFocus()
            restoreCreateActionFocus = false
        }
    }
    var createdAssistantId by rememberSaveable { mutableStateOf<String?>(null) }
    var revealCreatedAssistant by rememberSaveable { mutableStateOf(false) }
    val enabledScroll = rememberLazyListState()
    val disabledScroll = rememberLazyListState()
    val shownAssistants = state.assistants.filter { it.enabled != showDisabled }
    val featured = if (showDisabled) {
        null
    } else {
        shownAssistants.firstOrNull { it.id == defaultAssistantId }
            ?: shownAssistants.firstOrNull { it.id == state.currentAssistant?.id }
    }
    val providers by settings.providersFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val globalModel = assistantGlobalModelName(settings, providers)

    // 导出角色卡 launcher(SAF CreateDocument,.muse-assistant 文件)
    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        val id = exportTargetId
        exportTargetId = null
        if (uri != null) {
            scope.launch {
                var name = ""
                val error = io.zer0.muse.util.saveCreatedDocument(context, uri, R.string.workspace_export_failed) {
                    val target = requireNotNull(repo.getById(requireNotNull(id)))
                    name = target.name
                    AssistantCardExporter.export(context, target, uri)
                }
                MuseToast.show(
                    if (error == null) {
                        localizedResources.getString(R.string.assistant_toast_exported, name)
                    } else {
                        localizedResources.getString(error)
                    },
                )
            }
        }
    }

    // 导入角色卡 launcher(SAF OpenDocument) — v2.x: 先解析再弹预览确认,确认后才写入
    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        uri?.let {
            scope.launch {
                runCatching { AssistantCardExporter.parse(context, it) }
                    .onSuccess { parsed ->
                        if (parsed != null) {
                            pendingImportCard = parsed
                        } else {
                            MuseToast.show(localizedResources.getString(R.string.assistant_toast_import_invalid), 3500)
                        }
                    }
                    .onFailure {
                        MuseToast.show(
                            localizedResources.getString(R.string.assistant_toast_import_failed, it.message ?: ""),
                            3500,
                        )
                    }
            }
        }
    }

    // v2.x: 外部点开角色包文件(.muse-assistant)→ 解析并弹预览确认
    val externalCards by AssistantCardImportBridge.pending.collectAsStateWithLifecycle()
    val externalRequest = externalCards.firstOrNull()
    var previewRequest by remember { mutableStateOf<AssistantCardImportBridge.Request?>(null) }
    fun dismissCard() {
        previewRequest?.let(AssistantCardImportBridge::consume)
        previewRequest = null
        pendingImportCard = null
    }
    LaunchedEffect(externalRequest, pendingImportCard == null) {
        val request = externalRequest ?: return@LaunchedEffect
        if (pendingImportCard != null) return@LaunchedEffect
        try {
            val parsed = AssistantCardExporter.parse(context, request.uri)
            if (request !== AssistantCardImportBridge.pending.value.firstOrNull()) return@LaunchedEffect
            if (parsed != null) {
                previewRequest = request
                pendingImportCard = parsed
            } else {
                AssistantCardImportBridge.consume(request)
                MuseToast.show(localizedResources.getString(R.string.assistant_toast_import_invalid), 3500)
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            AssistantCardImportBridge.consume(request)
            MuseToast.show(localizedResources.getString(R.string.assistant_toast_import_failed, failure.message.orEmpty()), 3500)
        }
    }

    // 导入 SillyTavern 角色卡 launcher
    val importSillyTavernLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        uri?.let {
            scope.launch {
                CharacterCardImporter.inspectAuto(context, it)
                    .onSuccess { preview -> pendingSillyTavernPreview = preview }
                    .onFailure {
                        if (it is CancellationException) throw it
                        val message = if (it is CharacterCardImporter.EmptyCard) {
                            R.string.persona_invalid_card
                        } else {
                            Logger.w("AssistantScreen", "无法读取角色卡预览", it)
                            R.string.assistant_character_card_open_failed
                        }
                        MuseToast.show(localizedResources.getString(message), 3500)
                    }
            }
        }
    }

    fun cloneAssistant(assistant: AssistantEntity) {
        val cloneId = "assistant-${java.util.UUID.randomUUID()}-clone"
        scope.launch {
            repo.cloneAssistant(assistant.id, cloneId) { name ->
                localizedResources.getString(R.string.assistant_clone_name, name)
            }
        }
    }

    fun createNewAssistant() {
        if (creating) return
        val wasFocused = createActionFocused
        creating = true
        scope.launch {
            try {
                when (val result = resultOf { repo.createAssistant(newAssistantName) }) {
                    is Result.Success -> {
                        createdAssistantId = result.data
                        revealCreatedAssistant = true
                        showDisabled = false
                        delay(ViewConfiguration.getDoubleTapTimeout().toLong())
                    }
                    is Result.Error -> {
                        Logger.w("AssistantManagement", "Could not create assistant", result.throwable)
                        MuseToast.show(createFailed)
                        restoreCreateActionFocus = wasFocused
                    }
                }
            } finally {
                creating = false
            }
        }
    }

    val currentAssistantId = state.currentAssistant?.id
    val others = shownAssistants.filterNot { it.id == featured?.id }
    val createdIndex = others.indexOfFirst { it.id == createdAssistantId }
    val createdAssistant = others.getOrNull(createdIndex)
    val beforeCreated = if (createdAssistant == null) others else others.take(createdIndex)
    val afterCreated = if (createdAssistant == null) emptyList() else others.drop(createdIndex + 1)
    // 新行有独立的列表索引，长分组也能直接滚到它。
    val revealIndex = if (showDisabled || state.isAssistantsLoading) {
        null
    } else if (createdAssistant != null) {
        (if (featured == null) 0 else 1) + (if (beforeCreated.isEmpty()) 0 else 1)
    } else {
        0.takeIf { featured != null && featured.id == createdAssistantId }
    }
    LaunchedEffect(revealCreatedAssistant, revealIndex) {
        if (revealCreatedAssistant && revealIndex != null) {
            enabledScroll.scrollToItem(revealIndex)
            revealCreatedAssistant = false
        }
    }

    MusePageScaffold(
        topBar = {
            Column {
                MuseCompactTitleHeader(
                    title = screenTitle,
                    onBack = onBack,
                    modifier = Modifier.museSafeTopInsetPadding(),
                    titleMaxLines = 2,
                    actions = {
                        MuseTactileButton(
                            icon = MuseIcons.plus,
                            contentDescription = newActionText,
                            onClick = ::createNewAssistant,
                            enabled = !creating,
                            modifier = Modifier.focusRequester(createActionFocus)
                                .onFocusChanged { createActionFocused = it.isFocused },
                            size = MuseIconSizes.touchTarget,
                        )
                    },
                )
                MuseTwoPageTabs(
                    first = stringResource(R.string.ui106_assistant_enabled),
                    second = stringResource(R.string.settings_preference_disabled_tag),
                    selectedIndex = if (showDisabled) 1 else 0,
                    onSelect = { showDisabled = it == 1 },
                    modifier = Modifier.padding(horizontal = MusePaddings.screen),
                )
            }
        },
        containerColor = MaterialTheme.colorScheme.background,
        enableAutoBackdrop = false,
    ) { innerPadding ->
        val listState = if (showDisabled) disabledScroll else enabledScroll
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .navigationBarsPadding()
                .padding(horizontal = MusePaddings.screen),
            contentPadding = PaddingValues(vertical = MusePaddings.sectionGap),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.sectionGap),
            content = rememberSearchListContent(listState) {
                if (state.isAssistantsLoading) {
                    items(4) { io.zer0.muse.ui.common.surface.AvatarRowSkeleton() }
                } else {
                    if (featured != null) {
                        item(key = "featured:" + featured.id) {
                            Ui106AssistantProfile(
                                assistant = featured,
                                title = featured.name.ifBlank { unnamedText },
                                status = if (featured.id == defaultAssistantId) stringResource(R.string.assistant_default_tag) else currentText,
                                onOpen = { onOpenDetail(featured.id) },
                                onMore = { actionSheetAssistantId = featured.id },
                                moreLabel = moreCd,
                                model = ui106AssistantModelLabel(featured, providers, globalModel),
                            )
                        }
                    }
                    if (beforeCreated.isNotEmpty()) {
                        item(key = "assistant_list") {
                            AssistantListCard(beforeCreated, currentAssistantId, onOpenDetail) {
                                actionSheetAssistantId = it
                            }
                        }
                    }
                    if (createdAssistant != null) {
                        item(key = "created:" + createdAssistant.id) {
                            AssistantListCard(
                                assistants = listOf(createdAssistant),
                                currentAssistantId = currentAssistantId,
                                onOpenDetail = onOpenDetail,
                                modifier = museAnimateItem(),
                            ) { actionSheetAssistantId = it }
                        }
                    }
                    if (afterCreated.isNotEmpty()) {
                        item(key = "assistant_list_after_created") {
                            AssistantListCard(afterCreated, currentAssistantId, onOpenDetail) {
                                actionSheetAssistantId = it
                            }
                        }
                    }
                    if (others.isEmpty() && featured == null) {
                        item(key = "assistant_empty") {
                            CardGroup {
                                item(headlineContent = {
                                    Text(stringResource(if (showDisabled) R.string.ui106_assistant_no_disabled else R.string.ui106_assistant_no_enabled))
                                })
                            }
                        }
                    }
                    item(key = "assistant_management") {
                        CardGroup {
                            item(
                                modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.DefaultAssistant, ready = defaultAssistantId != null),
                                onClick = if (defaultAssistantId == null) null else { { showDefaultAssistantPicker = true } },
                                leadingContent = { Icon(MuseIcons.brain, null, Modifier.size(MuseIconSizes.iconMedium)) },
                                headlineContent = { Text(defaultAssistantTitle) },
                                supportingContent = {
                                    val name = state.assistants.firstOrNull { it.id == defaultAssistantId && it.enabled }
                                        ?.name?.takeIf { it.isNotBlank() }
                                    Text(
                                        if (name == null) stringResource(R.string.settings141_scope_new_tasks)
                                        else stringResource(R.string.settings141_scope_new_tasks_owner, name),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                trailingContent = { ChevronRight() },
                            )
                            item(
                                onClick = configBundles.openImport,
                                leadingContent = { Icon(MuseIcons.download, null, Modifier.size(MuseIconSizes.iconMedium)) },
                                headlineContent = { Text(stringResource(R.string.assistant_bundle_import)) },
                                trailingContent = { ChevronRight() },
                            )
                            item(
                                onClick = { importLauncher.launchSafely(arrayOf("*/*"), context) },
                                leadingContent = { Icon(MuseIcons.download, null, Modifier.size(MuseIconSizes.iconMedium)) },
                                headlineContent = { Text(importCardCd) },
                                trailingContent = { ChevronRight() },
                            )
                            item(
                                onClick = {
                                    resultOf {
                                        importSillyTavernLauncher.launch(arrayOf("image/png", "application/json", "*/*"))
                                    }.onError { _, error ->
                                        Logger.w("AssistantScreen", "无法打开角色卡选择器", error)
                                        MuseToast.show(localizedResources.getString(R.string.assistant_character_card_open_failed), 3500)
                                    }
                                },
                                leadingContent = { Icon(MuseIcons.image, null, Modifier.size(MuseIconSizes.iconMedium)) },
                                headlineContent = { Text(importSillyTavernText) },
                                trailingContent = { ChevronRight() },
                            )
                        }
                    }
                }
                if (resourcesSection != null) item(key = "assistant_resources") { resourcesSection() }
            },
        )
    }

    if (showDefaultAssistantPicker) {
        var savingDefault by remember { mutableStateOf(false) }
        val saveFailed = stringResource(R.string.common_save_failed)
        MuseSelectionSheet(
            title = defaultAssistantPickerTitle,
            onDismissRequest = { if (!savingDefault) showDefaultAssistantPicker = false },
            canDismiss = { !savingDefault },
        ) {
            val enabledAssistants = state.assistants.filter { it.enabled }
            if (enabledAssistants.isEmpty()) {
                Text(defaultAssistantHint, style = MaterialTheme.typography.bodyMedium)
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth().selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    enabledAssistants.forEach { assistant ->
                        val selected = assistant.id == defaultAssistantId
                        val colors = MaterialTheme.colorScheme
                        val shape = MuseShapes.small
                        var focused by remember(assistant.id) { mutableStateOf(false) }
                        MuseListItem(
                            modifier = Modifier
                                .clip(shape)
                                .background(if (selected) colors.surfaceContainer else Color.Transparent)
                                .then(if (focused) Modifier.border(MuseBorderWidth.hairline, colors.onSurface, shape) else Modifier)
                                .onFocusChanged { focused = it.isFocused }
                                .selectable(selected = selected, enabled = !savingDefault, role = Role.RadioButton) {
                                    if (!savingDefault) {
                                        savingDefault = true
                                        scope.launch {
                                            resultOf { repo.selectDefault(assistant.id) }
                                                .onSuccess { showDefaultAssistantPicker = false }
                                                .onError { _, error ->
                                                    Logger.w("AssistantManagement", "Could not set default assistant", error)
                                                    MuseToast.show(saveFailed)
                                                }
                                            savingDefault = false
                                        }
                                    }
                                },
                            minHeight = MusePaddings.touchTarget,
                            settingsRow = true,
                            leadingContent = { AssistantAvatar(assistant = assistant, avatarSize = MuseAvatarSize.inline) },
                            headlineContent = { Text(assistant.name.ifBlank { unnamedText }) },
                            trailingContent = { MuseRadioIndicator(selected = selected) },
                        )
                    }
                }
            }
        }
    }

    // 操作菜单
    actionSheetAssistant?.let { assistant ->
        val currentIndex = state.assistants.indexOf(assistant)
        val canMoveUp = currentIndex > 0
        val canMoveDown = currentIndex >= 0 && currentIndex < state.assistants.size - 1

        // 与任务列表/文件夹/气泡长按同一个件:同一个"行操作菜单"不该有两种弹法、两种动画、两种宽度。
        MuseBottomSheet(
            onDismissRequest = { actionSheetAssistantId = null },
            maxHeightFraction = 0.6f,
        ) {
            Text(
                text = assistant.name.ifBlank { unnamedText },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            // 上移
            if (canMoveUp) {
                MuseActionSheetRow(
                    icon = MuseIcons.arrowUp,
                    text = moveUpText,
                    onClick = {
                        scope.launch {
                            repo.move(assistant.id, -1)
                        }
                        actionSheetAssistantId = null
                    },
                )
            }

            // 下移
            if (canMoveDown) {
                MuseActionSheetRow(
                    icon = MuseIcons.arrowDown,
                    text = moveDownText,
                    onClick = {
                        scope.launch {
                            repo.move(assistant.id, 1)
                        }
                        actionSheetAssistantId = null
                    },
                )
            }

            // 克隆
            MuseActionSheetRow(
                icon = MuseIcons.copy,
                text = cloneText,
                onClick = {
                    cloneAssistant(assistant)
                    actionSheetAssistantId = null
                },
            )

            // U-26: 启用/停用(停用后从候选列表隐藏,不影响既有会话)
            MuseActionSheetRow(
                icon = if (assistant.enabled) MuseIcons.eyeOff else MuseIcons.eye,
                text = stringResource(
                    if (assistant.enabled) R.string.assistant_disable else R.string.common_enable,
                ),
                onClick = {
                    // 隐藏入口前先告知：主动闲聊会停，约定提醒与任务回执仍继续。
                    if (assistant.enabled) disableTargetId = assistant.id
                    else scope.launch { repo.setEnabled(assistant.id, true) }
                    actionSheetAssistantId = null
                },
            )

            // 导出角色卡
            MuseActionSheetRow(
                icon = MuseIcons.upload,
                text = stringResource(R.string.assistant_bundle_export),
                onClick = {
                    actionSheetAssistantId = null
                    configBundles.openExport(assistant)
                },
            )
            MuseActionSheetRow(
                icon = MuseIcons.upload,
                text = exportCardText,
                onClick = {
                    actionSheetAssistantId = null
                    exportPreviewTarget = assistant
                },
            )

            // 当前会话与继任助手的可用性在确认时重新检查。
            MuseActionSheetRow(
                icon = MuseIcons.trash,
                text = deleteText,
                contentColor = MaterialTheme.colorScheme.error,
                onClick = {
                    deleteTargetId = assistant.id
                    actionSheetAssistantId = null
                },
            )
        }
    }

    // 隐藏入口确认：明确告诉用户提醒是否继续。
    disableTargetId?.let { targetId ->
        val target = state.assistants.firstOrNull { it.id == targetId }
        if (target == null) {
            disableTargetId = null
        } else {
            val visibility = io.zer0.muse.proactive.ProactiveDeliveryPolicyEvaluator.evaluateChatEntryVisibility(
                io.zer0.muse.proactive.AssistantProactivePolicy(assistantId = target.id, isAssistantDisabled = true),
            )
            MuseDialog(
                onDismissRequest = { disableTargetId = null },
                title = stringResource(R.string.assistant_disable),
                content = {
                    Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                        Text(
                            text = target.name.ifBlank { unnamedText },
                            style = MaterialTheme.typography.titleSmallStrong,
                        )
                        Text(
                            text = stringResource(
                                if (visibility.proactiveChatContinues) R.string.audit01_hide_entry_chat_continues
                                else R.string.audit01_hide_entry_chat_stops,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            text = stringResource(
                                if (visibility.scheduledRemindersContinue) R.string.audit01_hide_entry_reminders_continue
                                else R.string.audit01_hide_entry_reminders_stop,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            text = stringResource(
                                if (visibility.taskNoticesContinue) R.string.audit01_hide_entry_tasks_continue
                                else R.string.audit01_hide_entry_tasks_stop,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        if (visibility.preservesHistory && !visibility.cancelsRunningTasks) {
                            Text(
                                text = stringResource(R.string.audit01_hide_entry_history_kept),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                confirmText = stringResource(R.string.assistant_disable),
                onConfirm = {
                    disableTargetId = null
                    scope.launch { repo.setEnabled(target.id, false) }
                },
                dismissText = stringResource(R.string.common_cancel),
            )
        }
    }

    // 删除确认对话框
    deleteTarget?.let { target ->
        // 全局记忆只归内置助手所有，切换新聊默认项不会转移归属。
        val ownsGlobalMemory = target.id == AssistantRepository.BUILT_IN_ASSISTANT_ID
        ConfirmDeleteDialog(
            title = deleteDialogTitle,
            itemName = target.name,
            // MEM-04: 点名助手 + 说明后果(其独立记忆库会被删除;已属于它的对话保留但失去绑定)
            consequence = stringResource(
                if (ownsGlobalMemory) {
                    R.string.assistant_delete_consequence_default
                } else {
                    R.string.assistant_delete_consequence
                },
            ),
            onConfirm = {
                viewModel.deleteAssistant(target.id) { message -> MuseToast.show(message) }
                deleteTargetId = null
            },
            onDismiss = { deleteTargetId = null },
        )
    }

    pendingSillyTavernPreview?.let { preview ->
        var saving by remember(preview) { mutableStateOf(false) }
        var saveFailed by remember(preview) { mutableStateOf(false) }
        MuseDialog(
            onDismissRequest = { if (!saving) pendingSillyTavernPreview = null },
            title = stringResource(R.string.assistant_import_preview_title),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                    if (saveFailed) {
                        Text(
                            text = stringResource(R.string.assistant_character_card_save_failed),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    Text(
                        text = preview.entity.name + " · " + preview.source,
                        style = MaterialTheme.typography.titleSmallStrong,
                    )
                    Text(
                        text = stringResource(R.string.assistant_diff_will_create),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = stringResource(R.string.assistant_card_retained, preview.retainedFields.joinToString(", ")),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (preview.skippedFields.isNotEmpty()) {
                        Text(
                            text = stringResource(R.string.assistant_card_skipped, preview.skippedFields.joinToString(", ")),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (preview.avatarBytes != null) {
                        Text(
                            text = stringResource(R.string.assistant_card_avatar),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Text(
                        text = stringResource(R.string.assistant_diff_no_switch),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmText = stringResource(R.string.assistant_import_preview_confirm),
            confirmEnabled = !saving,
            onConfirm = {
                if (!saving) {
                    saving = true
                    saveFailed = false
                    scope.launch {
                        try {
                            resultOf {
                                saveSillyTavernPreview(context.filesDir, repo, preview)
                            }.onSuccess {
                                pendingSillyTavernPreview = null
                                MuseToast.show(toastSillyTavernImported.format(preview.entity.name))
                            }.onError { _, error ->
                                Logger.w("AssistantScreen", "角色卡保存失败", error)
                                saveFailed = true
                            }
                        } finally {
                            saving = false
                        }
                    }
                }
            },
            dismissText = if (saving) null else stringResource(R.string.common_cancel),
        )
    }

    // v2.x: 导入预览确认对话框(解析完成后弹出,确认才写入)
    // E3: 预览内容从「一张名片的样子」换成「将改哪些项」的差分,并明说不会切换助手。
    pendingImportCard?.let { card ->
        var importing by remember(card) { mutableStateOf(false) }
        // 同名助手已存在时,差分是拿它做基准的(用户最关心的就是"会不会覆盖我在用的那份")。
        val sameName = state.assistants.firstOrNull { it.name == card.persona.name }
        val changes: List<PersonaFieldChange> = if (sameName == null) {
            emptyList()
        } else {
            PersonaDiff.changes(sameName, card.persona)
        }
        MuseDialog(
            onDismissRequest = { if (!importing) dismissCard() },
            title = importPreviewTitle,
            content = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    AssistantAvatar(assistant = card.entity, avatarSize = 72.dp)
                    Spacer(Modifier.height(MusePaddings.contentGap))
                    Text(
                        text = card.entity.name.ifBlank { unnamedText },
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(MusePaddings.auxGap))
                    // 差分头部:新建 / 有改动 / 无改动 三种说法各不相同,
                    // 不给一个"看起来都一样"的通用文案。
                    Text(
                        text = if (sameName == null) {
                            localizedResources.getString(R.string.assistant_diff_will_create)
                        } else {
                            localizedResources.getString(R.string.assistant_diff_will_change, changes.size)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (card.legacy) {
                        Spacer(Modifier.height(MusePaddings.auxGap))
                        Text(
                            text = localizedResources.getString(R.string.assistant_diff_legacy_pack),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Spacer(Modifier.height(MusePaddings.auxGap))
                    Text(
                        text = localizedResources.getString(R.string.assistant_diff_no_switch),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    changes.take(8).forEach { change ->
                        Spacer(Modifier.height(MusePaddings.tightGap))
                        Text(
                            text = stringResource(change.labelRes) + ": " + change.from + " → " + change.to,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (changes.size > 8) {
                        Text(
                            text = localizedResources.getString(R.string.assistant_diff_more, changes.size - 8),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmText = importPreviewConfirm,
            onConfirm = {
                pendingImportCard?.takeUnless { importing }?.let { target ->
                    importing = true
                    scope.launch {
                        val result = runCatching { AssistantCardExporter.commitParsed(context, repo, target) }
                        importing = false
                        result.onSuccess {
                            if (pendingImportCard === target) dismissCard()
                            MuseToast.show(localizedResources.getString(R.string.assistant_toast_imported, it.name))
                        }
                            .onFailure {
                                MuseToast.show(
                                    localizedResources.getString(R.string.assistant_toast_import_failed, it.message ?: ""),
                                    3500,
                                )
                            }
                    }
                }
            },
            confirmEnabled = !importing,
            onDismiss = { if (!importing) dismissCard() },
        )
    }

    // 角色卡导出预览：列明身份、技能、图片、记忆各多少；默认不带密钥与私人记忆。
    exportPreviewTarget?.let { target ->
        val preview = remember(target) {
            RoleExportPolicy.preview(target, avatarIncluded = target.hasImageAvatar())
        }
        fun launchExport() {
            exportTargetId = target.id
            val safeName = target.name
                .ifBlank { "assistant" }
                .replace(Regex("[\\\\/:*?\"<>|]"), "_")
            if (!exportLauncher.launchSafely("$safeName.muse-assistant", context)) exportTargetId = null
        }
        MuseDialog(
            onDismissRequest = { exportPreviewTarget = null },
            title = stringResource(R.string.audit13_role_export_preview_title),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                    Text(
                        text = localizedResources.getString(
                            R.string.audit13_role_export_counts,
                            preview.identity,
                            preview.skills,
                            preview.images,
                            preview.memories,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = localizedResources.getString(
                            R.string.audit13_role_export_excluded,
                            preview.excludedSkills,
                            preview.excludedMemories,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = localizedResources.getString(R.string.audit13_role_export_no_secrets),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmText = stringResource(R.string.audit13_role_export_confirm),
            onConfirm = {
                exportPreviewTarget = null
                launchExport()
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { exportPreviewTarget = null },
        )
    }
}

private suspend fun saveSillyTavernPreview(
    filesDir: File,
    repo: AssistantRepository,
    preview: CharacterCardPreview,
) = withContext(Dispatchers.IO) {
    val now = System.currentTimeMillis()
    val id = Uuid.random().toString()
    val avatarBytes = preview.avatarBytes
    val avatar = avatarBytes?.let { File(File(filesDir, "assistant_avatars"), "$id.png") }
    var imported = false
    try {
        if (avatar != null && avatarBytes != null) {
            check(avatar.parentFile?.let { it.isDirectory || it.mkdirs() } == true)
            avatar.writeBytes(avatarBytes)
        }
        repo.upsert(
            preview.entity.copy(
                id = id,
                createdAt = now,
                updatedAt = now,
                avatarImageUrl = avatar?.absolutePath.orEmpty(),
            ),
        )
        imported = true
    } finally {
        if (!imported && avatar?.exists() == true && !avatar.delete()) {
            Logger.w("AssistantScreen", "清理未导入的头像失败")
        }
    }
}

/**
 * "当前"状态指示器:绿色小圆点 + 文字,用于标识当前选中助手。
 */
@Composable
private fun ChevronRight(modifier: Modifier = Modifier, tint: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Icon(
        imageVector = MuseIcons.chevronRight,
        contentDescription = null,
        modifier = modifier.size(MuseIconSizes.iconMedium),
        tint = tint,
    )
}

@Composable
private fun AssistantListCard(
    assistants: List<AssistantEntity>,
    currentAssistantId: String?,
    onOpenDetail: (String) -> Unit,
    modifier: Modifier = Modifier,
    onOpenActions: (String) -> Unit,
) {
    val unnamedText = stringResource(R.string.assistant_unnamed)
    val moreLabel = stringResource(R.string.assistant_more_cd)
    val currentText = stringResource(R.string.assistant_current)
    CardGroup(modifier = modifier) {
        assistants.forEach { assistant ->
            item(
                key = assistant.id,
                onClick = { onOpenDetail(assistant.id) },
                onLongClick = { onOpenActions(assistant.id) },
                leadingContent = {
                    AssistantAvatar(
                        assistant = assistant,
                        avatarSize = MuseAvatarSize.list,
                        modifier = Modifier.museSharedElement("assistant-avatar-" + assistant.id),
                    )
                },
                headlineContent = {
                    Text(assistant.name.ifBlank { unnamedText }, maxLines = 2, overflow = TextOverflow.Ellipsis)
                },
                supportingContent = {
                    val status = currentText.takeIf { assistant.enabled && assistant.id == currentAssistantId }
                    val description = listOfNotNull(status, assistant.summary.takeIf { it.isNotBlank() })
                    if (description.isNotEmpty()) {
                        Text(description.joinToString(" · "), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                },
                trailingContent = {
                    MuseTactileButton(
                        icon = MuseIcons.moreVertical,
                        onClick = { onOpenActions(assistant.id) },
                        contentDescription = moreLabel,
                        size = MuseIconSizes.touchTarget,
                        iconSize = MuseIconSizes.iconMedium,
                    )
                },
            )
        }
    }
}
