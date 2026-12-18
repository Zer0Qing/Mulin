package io.zer0.muse.ui.chat

import io.zer0.muse.knowledge.retrieval.KnowledgeDocumentSelection
import io.zer0.muse.ui.theme.bodyLargeStrong
import io.zer0.muse.ui.theme.bodyMediumStrong
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.key
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.ai.core.UIMessage
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.tools.DelegationContract.DelegationRequest
import io.zer0.muse.tools.ExplicitDelegationTarget
import io.zer0.muse.ui.taskcard.DelegationGoalDialog
import io.zer0.muse.ui.agentbot.AgentChatHistoryDialog
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.data.ShareTemplateConfig
import io.zer0.muse.data.export.ExportFormat as ShareFormat
import io.zer0.muse.data.prompttemplate.PromptTemplate
import io.zer0.muse.ui.artifact.ArtifactPresentationDialog
import io.zer0.muse.ui.artifact.ReplyChecklistDraftDialog
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MusePropertyOptions
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.formatToolDuration
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.taskcard.AgentPlan
import io.zer0.muse.ui.taskcard.PlanCard
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.util.ShareIntentHelper
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch

/** v1.25: 委托给助手 Sheet 的两种触发模式。 */
internal sealed class DelegateSheetMode {
    data object Input : DelegateSheetMode()

    data class Message(val msg: UIMessage) : DelegateSheetMode()
}

/** B2-03: ChatScreen 的 sheet/弹窗状态集中管理。 */
internal class ChatSheetState {
    var showModelSheet by androidx.compose.runtime.mutableStateOf(false)
    var firstModelSetupProviderId by mutableStateOf<String?>(null)
    var showKnowledgeSheet by androidx.compose.runtime.mutableStateOf(false)
    var showPromptTemplateSheet by androidx.compose.runtime.mutableStateOf(false)
    var selectedTemplate by mutableStateOf<ChatTemplateSelection?>(null)
    var showSessionSheet by androidx.compose.runtime.mutableStateOf(false)
    var assistantSwitchOrigin by mutableStateOf<AssistantSwitchOrigin?>(null)
    var showDelegateSheet by androidx.compose.runtime.mutableStateOf<DelegateSheetMode?>(null)
    var delegationGoal by mutableStateOf<DelegationGoalSelection?>(null)
    var messageHandoffSource by androidx.compose.runtime.mutableStateOf<ChatMessageHandoffSource?>(null)
    var showToolCallSheet by androidx.compose.runtime.mutableStateOf(false)
    internal var editingAssistantMessage by mutableStateOf<AssistantMessageEditRequest?>(null)
    internal var editingUserMessage by androidx.compose.runtime.mutableStateOf<UserMessageEditRequest?>(null)
    var sessionExport by mutableStateOf<ChatSessionExportRequest?>(null)
    var asrTipDialogShown by androidx.compose.runtime.mutableStateOf(false)

    fun finishDelegationGoal(selection: DelegationGoalSelection, onConfirmed: () -> Unit = {}) {
        if (delegationGoal !== selection) return
        delegationGoal = null
        onConfirmed()
    }
}

internal data class DelegationGoalSelection(
    val target: ExplicitDelegationTarget,
    val recipient: String,
    val initialGoal: String,
    val quotedMessageId: String?,
    val quotedText: String?,
)

internal data class ChatTemplateSelection(
    val template: PromptTemplate,
    val sessionId: String?,
    val isAgentMode: Boolean,
)

/**
 * B2-03: ChatScreen 的 sheet/弹窗宿主。状态由 [ChatSheetState] 持有,
 * ChatScreen 只负责触发,展示逻辑全部下沉到这里。
 */
@androidx.compose.runtime.Composable
internal fun ChatSheetHost(
    sheetState: ChatSheetState,
    viewModel: ChatViewModel,
    knowledgeDocs: List<io.zer0.muse.data.knowledge.KnowledgeDocEntity>,
    onLaunchSystemSpeech: () -> Unit,
    ioScope: kotlinx.coroutines.CoroutineScope,
    onOpenPromptTemplateManager: () -> Unit,
    onConfirmMessageHandoff: suspend (ChatMessageHandoffSource, AssistantEntity) -> Boolean = { _, _ -> false },
) {
    val uiState by viewModel.state.collectAsStateWithLifecycle()
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val context = androidx.compose.ui.platform.LocalContext.current
    val localizedResources = LocalResources.current

    if (sheetState.showModelSheet) {
        ConversationModelPicker(
            viewModel = viewModel,
            state = uiState,
            setupProviderId = sheetState.firstModelSetupProviderId,
            onDismiss = {
                sheetState.firstModelSetupProviderId = null
                sheetState.showModelSheet = false
            },
        )
    }
    // v1.58: Prompt 模板库选择
    if (sheetState.showPromptTemplateSheet) {
        MuseBottomSheet(
            onDismissRequest = { sheetState.showPromptTemplateSheet = false },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MusePaddings.contentGap),
            ) {
                Text(
                    text = stringResource(R.string.chat_prompt_templates_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(MusePaddings.bubbleInner),
                )
                val templates = uiState.promptTemplates
                val categories = templates.map { it.category }.distinct()
                androidx.compose.foundation.lazy.LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp),
                ) {
                    categories.forEach { category ->
                        item(key = "cat_$category") {
                            Text(
                                text = category,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = MusePaddings.screen, vertical = 6.dp),
                            )
                        }
                        items(
                            items = templates.filter { it.category == category },
                            key = { it.id },
                            contentType = { "prompt_template" },
                        ) { template ->
                            Surface(
                                onClick = {
                                    val current = viewModel.snapshot
                                    sheetState.selectedTemplate = ChatTemplateSelection(
                                        template, effectiveChatSessionId(current), current.isAgentMode,
                                    )
                                    sheetState.showPromptTemplateSheet = false
                                },
                                color = MaterialTheme.colorScheme.surface,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = MusePaddings.screen, vertical = 10.dp),
                                ) {
                                    Text(
                                        text = template.name,
                                        style = MaterialTheme.typography.bodyMediumStrong,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = template.content.take(60).replace("\n", " "),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(top = 2.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            MuseCapsuleButton(
                text = stringResource(R.string.prompt_template_manage_entry),
                onClick = {
                    sheetState.showPromptTemplateSheet = false
                    onOpenPromptTemplateManager()
                },
                variant = IosCapsuleButtonVariant.Text,
            )
        }
    }
    sheetState.selectedTemplate?.let { selection ->
        if (selection.isAgentMode == uiState.isAgentMode && selection.sessionId == effectiveChatSessionId(uiState)) {
            PromptTemplateDraftDialog(
                template = selection.template,
                currentInput = uiState.input,
                onApply = { content, replaceInput ->
                    sheetState.selectedTemplate = null
                    if (!viewModel.applyChatDraft(content, selection.sessionId, selection.isAgentMode, replaceInput)) {
                        MuseToast.show(localizedResources.getString(R.string.prompt_template_draft_changed))
                    }
                },
                onDismiss = { sheetState.selectedTemplate = null },
            )
        } else {
            androidx.compose.runtime.LaunchedEffect(selection) { sheetState.selectedTemplate = null }
        }
    }
    // v1.94: 工具调用历史 sheet(InputBar 动态胶囊点击展开)
    if (sheetState.showToolCallSheet) {
        val effectiveSessionId = if (uiState.isAgentMode) uiState.agentSessionId else uiState.currentSessionId
        val plans = remember(uiState.agentPlans, effectiveSessionId) {
            uiState.agentPlans.values
                .filter { it.sessionId == effectiveSessionId && it.steps.isNotEmpty() }
                .sortedByDescending { it.createdAt }
        }
        MuseBottomSheet(
            onDismissRequest = { sheetState.showToolCallSheet = false },
        ) {
            ToolCallHistorySheet(
                records = mergeToolCallRecords(
                    records = uiState.toolCallHistory,
                    messages = messages,
                    sessionId = effectiveSessionId.orEmpty(),
                ),
                plans = plans,
            )
        }
    }
    // v1.95: 系统语音识别首次使用提示(用户确认后调起系统 Intent)
    if (sheetState.asrTipDialogShown) {
        MuseDialog(
            onDismissRequest = { sheetState.asrTipDialogShown = false },
            title = stringResource(R.string.chat_asr_tip_title),
            content = {
                Text(
                    text = stringResource(R.string.chat_asr_tip_message),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmText = stringResource(R.string.chat_asr_tip_confirm),
            onConfirm = {
                sheetState.asrTipDialogShown = false
                onLaunchSystemSpeech()
            },
            onDismiss = { sheetState.asrTipDialogShown = false },
        )
    }
    if (sheetState.showKnowledgeSheet) {
        val assistantId = uiState.currentAssistant?.id
        val sessionId = uiState.currentSessionId
        val agentSessionId = uiState.agentSessionId
        androidx.compose.runtime.key(sessionId, agentSessionId, assistantId, uiState.isAgentMode) {
            io.zer0.muse.ui.knowledge.KnowledgeDocumentPicker(
                assistant = uiState.currentAssistant,
                knowledgeDocs = knowledgeDocs,
                initialIds = KnowledgeDocumentSelection.ids(uiState.input),
                onApply = { documents, removed ->
                    val current = viewModel.state.value
                    if (current.currentSessionId != sessionId || current.agentSessionId != agentSessionId ||
                        current.currentAssistant?.id != assistantId || current.isAgentMode != uiState.isAgentMode
                    ) {
                        false
                    } else {
                        val updated = KnowledgeDocumentSelection.applyToDraft(current.input, documents, removed)
                        if (updated != current.input) viewModel.updateInput(updated)
                        viewModel.state.value.input == updated
                    }
                },
                onDismiss = { sheetState.showKnowledgeSheet = false },
            )
        }
    }
    if (sheetState.showSessionSheet) {
        val close = { sheetState.showSessionSheet = false }
        if (uiState.isAgentMode) {
            AgentChatHistoryDialog(uiState.currentAssistant?.id ?: "default", uiState.agentSessionId, close)
        } else {
            ChatSessionPicker(
                sessions = uiState.sessions,
                folders = uiState.folders,
                currentId = uiState.currentSessionId,
                loading = uiState.isSessionsLoading,
                error = uiState.sessionsError,
                onRetry = viewModel::retryLoadSessions,
                onDismiss = close,
                onOpen = viewModel::openTaskConversation,
            )
        }
    }
    sheetState.assistantSwitchOrigin?.let { origin ->
        ChatAssistantPicker(
            assistants = uiState.assistants,
            currentId = uiState.currentAssistant?.id,
            originChanged = effectiveChatSessionId(uiState) != origin.sessionId || uiState.isAgentMode != origin.isAgentMode ||
                io.zer0.common.ProcessWriteGate.generation != origin.generation,
            onDismiss = { sheetState.assistantSwitchOrigin = null },
            onPick = { assistant ->
                viewModel.applyConversationAssistant(origin, assistant.id).also { applied ->
                    if (applied) {
                        val name = assistant.name.ifBlank { localizedResources.getString(R.string.chat_delegate_unnamed_assistant) }
                        MuseToast.show(localizedResources.getString(R.string.chat_switch_assistant_applied_hint, name))
                    }
                }
            },
        )
    }
    val delegateMode = sheetState.showDelegateSheet
    if (delegateMode != null) {
        val config = uiState.multiAgentConfig
        val assistants = if (config.enabled) uiState.assistants.filter { it.enabled } else emptyList()
        val teams = if (config.enabled) config.teams else emptyList()
        fun choose(target: ExplicitDelegationTarget) {
            val recipient = viewModel.delegationRecipient() ?: return
            val message = (delegateMode as? DelegateSheetMode.Message)?.msg?.let { source ->
                viewModel.delegationMessage(source.id.toString()) ?: run {
                    MuseToast.show(localizedResources.getString(R.string.delegation_source_unavailable))
                    return
                }
            }
            val quotedText = message?.let { io.zer0.muse.transformer.InternalMarkupSanitizer.displayContent(it.content).take(200) }
            if (quotedText != null && quotedText.isBlank()) {
                MuseToast.show(localizedResources.getString(R.string.chat_delegate_no_text))
                return
            }
            sheetState.delegationGoal = DelegationGoalSelection(
                target = target,
                recipient = recipient,
                initialGoal = if (message == null) viewModel.state.value.input else "",
                quotedMessageId = message?.id?.toString(),
                quotedText = quotedText,
            )
            sheetState.showDelegateSheet = null
        }
        MuseDialog(
            onDismissRequest = { sheetState.showDelegateSheet = null },
            title = stringResource(R.string.chat_delegate_title),
            content = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    if (!config.enabled || (assistants.isEmpty() && teams.isEmpty())) {
                        Text(
                            text = stringResource(
                                if (config.enabled) R.string.chat_delegate_empty else R.string.delegation_target_unavailable,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (assistants.isNotEmpty()) {
                        Text(
                            text = stringResource(R.string.chat_delegate_assistants),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val unnamed = stringResource(R.string.chat_delegate_unnamed_assistant)
                        val identities = remember(assistants, unnamed) { assistantChoiceIdentities(assistants, unnamed) }
                        assistants.forEach { assistant ->
                            val name = assistant.name.ifBlank { unnamed }
                            val identity = identities[assistant.id]
                            MuseListItem(
                                headlineContent = {
                                    Text(
                                        name,
                                        maxLines = if (identity != null) 2 else Int.MAX_VALUE,
                                        overflow = if (identity != null) TextOverflow.Ellipsis else TextOverflow.Clip,
                                    )
                                },
                                supportingContent = identity?.let {
                                    { Text(it.label(), maxLines = 1, softWrap = false) }
                                },
                                modifier = Modifier.clickable {
                                    choose(ExplicitDelegationTarget(DelegationRequest.TargetType.ASSISTANT, assistant.id, name))
                                },
                            )
                        }
                    }
                    if (teams.isNotEmpty()) {
                        Text(
                            text = stringResource(R.string.chat_delegate_teams),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = MusePaddings.itemGap),
                        )
                        teams.forEach { team ->
                            val name = team.name.ifBlank { stringResource(R.string.chat_delegate_unnamed_team) }
                            MuseListItem(
                                headlineContent = { Text(name) },
                                supportingContent = team.description.takeIf(String::isNotBlank)?.let { description ->
                                    { Text(description, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                                },
                                modifier = Modifier.clickable {
                                    choose(ExplicitDelegationTarget.team(team, config, name))
                                },
                            )
                        }
                    }
                }
            },
            dismissText = stringResource(R.string.common_close),
        )
    }
    sheetState.delegationGoal?.let { selection ->
        var submitting by remember(selection) { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        DelegationGoalDialog(
            submitting = submitting,
            targetName = selection.target.label,
            initialGoal = selection.initialGoal,
            quotedText = selection.quotedText,
            onSubmit = { goal ->
                if (!submitting && sheetState.delegationGoal === selection) {
                    submitting = true
                    scope.launch {
                        try {
                            val accepted = resultOf {
                                viewModel.sendExplicitDelegation(
                                    selection.recipient,
                                    selection.target,
                                    goal,
                                    selection.quotedMessageId,
                                    selection.quotedText,
                                )
                            }.onError { _, error ->
                                Logger.w("ChatSheets", "无法提交委托", error)
                                MuseToast.show(localizedResources.getString(R.string.common_save_failed))
                            }.getOrNull()
                            if (accepted == true) sheetState.finishDelegationGoal(selection)
                        } finally {
                            submitting = false
                        }
                    }
                }
            },
            onDismiss = { sheetState.finishDelegationGoal(selection) },
        )
    }
    sheetState.messageHandoffSource?.let { source ->
        key(source) {
            ChatAssistantPicker(
                assistants = uiState.assistants,
                currentId = null,
                originChanged = false,
                onDismiss = {
                    if (sheetState.messageHandoffSource === source) sheetState.messageHandoffSource = null
                },
                onPick = { assistant ->
                    if (sheetState.messageHandoffSource !== source) {
                        false
                    } else {
                        val accepted = onConfirmMessageHandoff(source, assistant)
                        if (accepted && sheetState.messageHandoffSource === source) {
                            sheetState.messageHandoffSource = null
                        }
                        accepted
                    }
                },
                title = stringResource(R.string.hana_handoff_picker_title),
                emptyText = stringResource(R.string.hana_handoff_no_assistants),
                showFailure = false,
            )
        }
    }
    sheetState.sessionExport?.let { request ->
        val selection by viewModel.conversationTree.collectAsStateWithLifecycle()
        val dismiss = { if (sheetState.sessionExport === request) sheetState.sessionExport = null }
        if (viewModel.isSessionExportCurrent(request, selection)) {
            val chooserTitle = stringResource(R.string.chat_share_whole_conversation)
            val unavailable = stringResource(R.string.chat_share_session_unavailable)
            val failed = stringResource(R.string.chat_share_session_failed)
            val chooserFailed = stringResource(R.string.tool_share_failed)
            val template by viewModel.sessionShareTemplate.collectAsStateWithLifecycle(initialValue = null)
            val activeTemplate = template
            val latestTemplate by rememberUpdatedState(activeTemplate)
            if (activeTemplate == null) {
                SessionSharePreviewDialog(null, null, failed = false, preparing = false, onDismiss = dismiss)
            } else {
                key(request) {
                    val shareScope = rememberCoroutineScope()
                    var format by remember { mutableStateOf(preferredShareFormat(activeTemplate.format)) }
                    val selectedFormat = format
                    val model = uiState.providers.firstOrNull { it.id == uiState.activeProviderId }
                        ?.models?.firstOrNull { it.id == uiState.selectedModelId }
                    val showReasoning = uiState.chatPreferences.showReasoning
                    var preview by remember(selectedFormat, activeTemplate, model, showReasoning) {
                        mutableStateOf<ChatSessionSharePreview?>(null)
                    }
                    var loadFailed by remember(selectedFormat, activeTemplate, model, showReasoning) { mutableStateOf(false) }
                    var submitting by remember { mutableStateOf(false) }
                    LaunchedEffect(selectedFormat, activeTemplate, model, showReasoning) {
                        resultOf { viewModel.previewSessionShare(request, selectedFormat, activeTemplate) }
                            .onSuccess {
                                preview = it
                                loadFailed = it == null
                            }.onError { _, cause ->
                                Logger.w("ChatShare", "Could not preview chat: " + cause?.javaClass?.simpleName)
                                loadFailed = true
                            }
                    }
                    val displayedPreview = preview
                    val latestPreview by rememberUpdatedState(displayedPreview)
                    SessionSharePreviewDialog(
                        format = selectedFormat,
                        preview = displayedPreview,
                        failed = loadFailed,
                        preparing = submitting,
                        onDismiss = dismiss,
                        onFormatSelected = { format = it },
                        onConfirm = confirm@{
                            val approved = displayedPreview ?: return@confirm
                            if (submitting || sheetState.sessionExport !== request || latestPreview !== approved || format != approved.format ||
                                latestTemplate != approved.template || !viewModel.isSessionSharePreviewCurrent(approved)
                            ) {
                                return@confirm
                            }
                            submitting = true
                            shareScope.launch {
                                try {
                                    var chooserAttempted = false
                                    resultOf {
                                        viewModel.prepareSessionShare(context, approved) { intent ->
                                            if (sheetState.sessionExport !== request || latestPreview !== approved ||
                                                format != approved.format || latestTemplate != approved.template
                                            ) {
                                                false
                                            } else {
                                                chooserAttempted = true
                                                ShareIntentHelper.tryStartChooser(context, intent, chooserTitle)
                                            }
                                        }
                                    }.onSuccess { handedOff ->
                                        if (sheetState.sessionExport === request) {
                                            when {
                                                handedOff -> dismiss()
                                                chooserAttempted -> MuseToast.show(chooserFailed)
                                                else -> {
                                                    MuseToast.show(unavailable)
                                                    if (latestPreview === approved) dismiss()
                                                }
                                            }
                                        }
                                    }.onError { _, cause ->
                                        if (sheetState.sessionExport === request) {
                                            Logger.w("ChatShare", "Could not export chat: " + cause?.javaClass?.simpleName)
                                            MuseToast.show(failed)
                                        }
                                    }
                                } finally {
                                    submitting = false
                                }
                            }
                        },
                    )
                }
            }
        } else {
            LaunchedEffect(request) { dismiss() }
        }
    }
    // 编辑用户消息：独立弹窗编辑，不占用主输入栏
    sheetState.editingUserMessage?.let { request ->
        val dismiss = { if (sheetState.editingUserMessage === request) sheetState.editingUserMessage = null }
        if (viewModel.isUserMessageEditCurrent(request)) {
            key(request.source.id, request.switchToken, request.storageGeneration) {
                ChatMessageEditDialog(
                    initialText = request.initialText,
                    quote = request.quote,
                    confirmText = stringResource(R.string.action_send),
                    canSave = { request.editedContent(it) != null },
                    onSave = { viewModel.applyUserEdit(request, it) },
                    onDismiss = dismiss,
                )
            }
        } else {
            LaunchedEffect(request) { dismiss() }
        }
    }
    sheetState.editingAssistantMessage?.let { request ->
        val dismiss = { if (sheetState.editingAssistantMessage === request) sheetState.editingAssistantMessage = null }
        if (viewModel.isAssistantMessageEditCurrent(request)) {
            key(request.source.id, request.switchToken, request.storageGeneration) {
                ChatMessageEditDialog(
                    initialText = request.initialText,
                    confirmText = stringResource(R.string.common_save),
                    canSave = { request.editedContent(it) != null },
                    onSave = { viewModel.applyAssistantEdit(request, it) },
                    onDismiss = dismiss,
                )
            }
        } else {
            LaunchedEffect(request) { dismiss() }
        }
    }

    // v1.49: Vosk 模型下载弹窗已移除(离线识别能力随之移除)

    val checklistDraft by viewModel.replyChecklistDraft.collectAsStateWithLifecycle()
    checklistDraft?.let { draft ->
        if (viewModel.isReplyChecklistContextCurrent(draft)) {
            key(draft.source.id, draft.switchToken, draft.generation) {
                ReplyChecklistDraftDialog(
                    initialItems = draft.items,
                    onDismiss = { viewModel.dismissReplyChecklist(draft) },
                    onSave = { title, items -> viewModel.confirmReplyChecklist(draft, title, items) },
                )
            }
        } else {
            LaunchedEffect(draft) { viewModel.dismissReplyChecklist(draft) }
        }
    }

    val presentationDraft by viewModel.replyPresentationDraft.collectAsStateWithLifecycle()
    presentationDraft?.let { draft ->
        if (viewModel.isReplyPresentationContextCurrent(draft)) {
            key(draft.preview.id, draft.switchToken, draft.generation) {
                ArtifactPresentationDialog(
                    artifact = draft.preview,
                    onDismiss = { viewModel.dismissReplyPresentation(draft) },
                    onOpenSource = {
                        if (viewModel.isReplyPresentationContextCurrent(draft)) {
                            viewModel.dismissReplyPresentation(draft)
                            viewModel.locateChatMessage(draft.source.id)
                        }
                    },
                    onCreate = { deck -> viewModel.confirmReplyPresentation(draft, deck) },
                )
            }
        } else {
            LaunchedEffect(draft) { viewModel.dismissReplyPresentation(draft) }
        }
    }

    val replySourcePreview by viewModel.replySourcePreview.collectAsStateWithLifecycle()
    replySourcePreview?.let { preview ->
        if (viewModel.isReplySourcePreviewCurrent(preview)) {
            MuseDialog(
                title = stringResource(R.string.quote_source_title),
                onDismissRequest = { viewModel.dismissReplySourcePreview(preview) },
                dismissText = stringResource(R.string.common_close),
                confirmText = stringResource(R.string.chat_message_context_open),
                onConfirm = { viewModel.openReplySourceContext(preview) },
                content = { Text(preview.body.ifBlank { stringResource(R.string.quote_no_text) }) },
            )
        } else {
            LaunchedEffect(preview) { viewModel.dismissReplySourcePreview(preview) }
        }
    }

    // v1.43: 产物卡片查看弹窗
    // v2.0.1: 分流逻辑抽到 ArtifactOpenHost（聊天页与产物中心共用）
    io.zer0.muse.ui.artifact.ArtifactOpenHost(
        artifact = uiState.selectedArtifact,
        onDismiss = { viewModel.dismissArtifactViewer() },
        onOpenArtifactSource = { sessionId, messageId ->
            if (effectiveChatSessionId(viewModel.snapshot) == sessionId &&
                viewModel.snapshot.selectedArtifact?.id == uiState.selectedArtifact?.id
            ) {
                viewModel.dismissArtifactViewer()
                viewModel.locateChatMessage(messageId)
            }
        },
        onUseChecklistDraft = { markdown ->
            val artifact = uiState.selectedArtifact
            artifact != null && viewModel.snapshot.selectedArtifact?.id == artifact.id &&
                viewModel.applyChatDraft(markdown, artifact.sessionId, uiState.isAgentMode, replaceInput = null)
        },
        checklistDraftLabel = if (uiState.input.isBlank()) R.string.artifact_checklist_use_draft else R.string.prompt_template_draft_append,
    )
}

private const val MAX_VISIBLE_TOOL_TRACE_RECORDS = 50

/**
 * v1.94: 工具调用历史面板(底部 sheet 内容)。
 *
 * 展示当前会话期间所有工具调用记录(工具名 / 参数 / 结果 / 成功与否),
 * 由 InputBar 动态胶囊点击触发。历史面板本身使用 LazyColumn，展开详情也只
 * 组合最近的有限记录，避免复杂任务把整个 UI 一次性撑成巨型 Column。
 */
@Composable
private fun SessionSharePreviewDialog(
    format: ShareFormat?,
    preview: ChatSessionSharePreview?,
    failed: Boolean,
    preparing: Boolean,
    onDismiss: () -> Unit,
    onFormatSelected: (ShareFormat) -> Unit = {},
    onConfirm: () -> Unit = {},
) {
    val formats = listOf(ShareFormat.MARKDOWN, ShareFormat.HTML, ShareFormat.PDF, ShareFormat.PLAIN_TEXT)
    val labels = listOf("Markdown", "HTML", "PDF", stringResource(R.string.settings_security_format_plain_text))
    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.chat_share_whole_conversation),
        content = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                if (format != null) {
                    MusePropertyOptions(
                        title = stringResource(R.string.ux89_share_format),
                        options = labels,
                        selectedIndex = formats.indexOf(format),
                        onSelect = { onFormatSelected(formats[it]) },
                    )
                }
                if (preview != null) {
                    Text(stringResource(R.string.ux89_share_session, preview.sessionTitle), style = MaterialTheme.typography.bodyMedium)
                    if (preview.exportTitle != preview.sessionTitle) {
                        Text(
                            stringResource(R.string.ux89_share_export_title, preview.exportTitle),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    val included = stringResource(R.string.ux89_share_included)
                    val omitted = stringResource(R.string.ux89_share_omitted)
                    SharePreviewItem(
                        stringResource(R.string.ux89_share_model),
                        preview.modelName ?: omitted,
                    )
                    SharePreviewItem(stringResource(R.string.chat_mood_label), if (preview.includesMood) included else omitted)
                    SharePreviewItem(
                        stringResource(R.string.ux89_share_reasoning),
                        if (preview.includesReasoning) included else omitted,
                    )
                    SharePreviewItem(
                        stringResource(R.string.ux89_share_timestamp),
                        if (preview.includesTimestamp) included else omitted,
                    )
                    SharePreviewItem(
                        stringResource(R.string.ux89_share_token_estimate),
                        if (preview.includesTokenCount) included else omitted,
                    )
                    Text(
                        stringResource(R.string.ux89_share_attachments, preview.attachmentCount),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (preview.inlineImageCount > 0 || preview.imageLinkCount > 0) {
                        Text(
                            stringResource(R.string.ux89_share_images, preview.inlineImageCount, preview.imageLinkCount),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    Text(stringResource(R.string.ux89_share_target), style = MaterialTheme.typography.bodyMedium)
                }
                if (failed || preview == null || preparing) {
                    Text(
                        stringResource(
                            when {
                                failed -> R.string.ux89_share_preview_failed
                                preparing -> R.string.ux89_share_preparing
                                else -> R.string.ux89_share_loading
                            },
                        ),
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        },
        confirmText = stringResource(R.string.ux89_share_continue),
        confirmEnabled = preview != null && !preparing,
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}

@Composable
private fun SharePreviewItem(label: String, content: String) {
    Text(stringResource(R.string.ux89_share_item, label, content), style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun ChatMessageEditDialog(
    initialText: String,
    confirmText: String,
    canSave: (String) -> Boolean,
    onSave: suspend (String) -> Boolean,
    onDismiss: () -> Unit,
    quote: String? = null,
) {
    var draft by rememberSaveable { mutableStateOf(initialText) }
    var saving by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    MuseDialog(
        title = stringResource(R.string.edit_message_title),
        onDismissRequest = { if (!saving) onDismiss() },
        content = {
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                if (quote != null) {
                    Text(
                        text = quote,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                MuseTextField(
                    value = draft,
                    onValueChange = {
                        draft = it
                        saveFailed = false
                    },
                    enabled = !saving,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.edit_message_content_label)) },
                    supportingText = if (saveFailed) {
                        { Text(stringResource(R.string.common_save_failed)) }
                    } else {
                        null
                    },
                    isError = saveFailed,
                    minLines = 4,
                    maxLines = 10,
                )
            }
        },
        confirmText = confirmText,
        confirmEnabled = !saving && canSave(draft),
        onConfirm = {
            if (!saving) {
                saving = true
                saveFailed = false
                scope.launch {
                    val applied = onSave(draft)
                    saving = false
                    if (applied) onDismiss() else saveFailed = true
                }
            }
        },
        dismissText = stringResource(R.string.common_cancel).takeUnless { saving },
    )
}

@Composable
private fun ToolCallHistorySheet(records: List<ToolCallRecord>, plans: List<AgentPlan>, modifier: Modifier = Modifier) {
    val summaries = summarizeToolTrace(records)
    // v2.0.1: 任务谱系 — 按轮次（turnId）聚合的步骤链（composable 上下文里预计算）
    val runs = remember(records) { groupToolRecordsIntoRuns(records) }

    LazyColumn(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(max = 480.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            bottom = MusePaddings.contentGap,
        ),
    ) {
        items(
            items = plans,
            key = { plan -> "tool_plan_${plan.id}_${plan.createdAt}_${plan.messageId.orEmpty()}" },
            contentType = { "tool_plan" },
        ) { plan ->
            PlanCard(plan, modifier = Modifier.padding(bottom = MusePaddings.contentGap))
        }

        // v2.0.1: 任务谱系 — 先于按工具的聚合视图
        if (runs.isNotEmpty()) {
            item(key = "tool_runs_title") {
                Text(
                    text = stringResource(R.string.chat_tool_runs_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                Spacer(Modifier.height(MusePaddings.contentGap))
            }
            itemsIndexed(
                items = runs,
                key = { idx, run -> "tool_run_${run.firstOrNull()?.turnId?.takeIf { it.isNotEmpty() } ?: idx}" },
                contentType = { _, _ -> "tool_run_trace" },
            ) { idx, run ->
                ToolRunTraceItem(index = idx + 1, records = run)
                Spacer(Modifier.height(MusePaddings.labelVerticalGap))
            }
        }

        if (summaries.isNotEmpty()) {
            item(key = "tool_history_title", contentType = "section_title") {
                Text(
                    text = stringResource(R.string.chat_tool_calls_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                Spacer(Modifier.height(MusePaddings.contentGap))
            }
            items(
                items = summaries,
                key = { summary -> "tool_summary_${summary.toolName}" },
                contentType = { "tool_summary" },
            ) { summary ->
                ToolTraceSummaryItem(summary)
                if (summary != summaries.last()) {
                    MuseDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                        thickness = 0.5.dp,
                    )
                }
            }
        }

        if (plans.isEmpty() && records.isEmpty()) {
            item(key = "tool_history_empty") {
                // Phase 2: 空态统一走 MuseEmptyState(图标 + 文案),替代原裸 Text
                MuseEmptyState(
                    title = stringResource(R.string.chat_tool_calls_empty),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/**
 * v2.0.1: 任务谱系分组 — 按 turnId 聚合同一轮的工具调用（turnId 缺失时退化为 10 分钟时间窗）。
 */
private fun groupToolRecordsIntoRuns(records: List<ToolCallRecord>): List<List<ToolCallRecord>> {
    if (records.isEmpty()) return emptyList()
    val sorted = records.sortedBy { it.startedAt ?: it.timestamp }
    val runs = ArrayList<MutableList<ToolCallRecord>>()
    for (record in sorted) {
        val lastRun = runs.lastOrNull()
        val lastRecord = lastRun?.lastOrNull()
        val recordStart = record.startedAt ?: record.timestamp
        val lastEnd = lastRecord?.let { it.finishedAt ?: it.timestamp } ?: 0L
        val sameTurn = lastRecord != null && record.turnId.isNotEmpty() &&
            record.turnId == lastRecord.turnId
        val closeInTime = lastRecord != null && record.turnId.isEmpty() &&
            lastRecord.turnId.isEmpty() && recordStart - lastEnd <= 10 * 60 * 1000L
        if (lastRun != null && (sameTurn || closeInTime)) {
            lastRun.add(record)
        } else {
            runs.add(mutableListOf(record))
        }
    }
    return runs
}

/**
 * v2.0.1: 任务谱系条目 — 一轮任务的步骤链（折叠预览 + 展开逐条详情）。
 */
@Composable
private fun ToolRunTraceItem(index: Int, records: List<ToolCallRecord>) {
    var expanded by rememberSaveable(index, records.size) { mutableStateOf(records.size <= 3) }
    val successCount = records.count { it.isSuccess }
    val failedCount = records.size - successCount
    val firstMs = records.firstOrNull()?.let { it.startedAt ?: it.timestamp }
    val timeText = firstMs?.let {
        java.text.SimpleDateFormat(MuseDateFormats.TIME_SHORT, java.util.Locale.getDefault()).format(java.util.Date(it))
    }
    val accent = if (failedCount > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary

    Surface(
        shape = MuseShapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = if (failedCount > 0) MuseIcons.alertCircle else MuseIcons.circleCheck,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(MusePaddings.screen),
                )
                Spacer(Modifier.width(MusePaddings.contentGap))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.chat_tool_run_item_title, index),
                        style = MaterialTheme.typography.bodyLargeStrong,
                    )
                    Text(
                        text = buildString {
                            if (timeText != null) append("$timeText · ")
                            append(stringResource(R.string.chat_tool_run_steps, records.size))
                            if (failedCount > 0) {
                                append(" · ")
                                append(stringResource(R.string.task_card_summary_failed, failedCount))
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (failedCount > 0) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(
                    imageVector = if (expanded) MuseIcons.chevronUp else MuseIcons.chevronDown,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(MusePaddings.screen),
                )
            }
            if (expanded) {
                Column(modifier = Modifier.padding(start = MusePaddings.screen, top = MusePaddings.tightGap)) {
                    records.forEachIndexed { i, record ->
                        ToolCallRecordItem(i + 1, record)
                        if (i < records.lastIndex) {
                            MuseDivider(
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                                thickness = 0.5.dp,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 按工具名展示任务级摘要；展开后仍渲染该组的全部原始记录。
 */
@Composable
private fun ToolTraceSummaryItem(summary: ToolTraceSummary) {
    var expanded by rememberSaveable(
        summary.toolName,
        summary.totalCount,
        summary.failureCount,
        summary.runningCount,
    ) { mutableStateOf(summary.shouldExpandByDefault) }
    val isRunning = summary.runningCount > 0
    val hasFailure = summary.failureCount > 0
    val accent = when {
        isRunning -> MaterialTheme.colorScheme.primary
        hasFailure -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.primary
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = MusePaddings.contentGap),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isRunning) {
                MuseSpinner(
                    size = MusePaddings.screen,
                    color = accent,
                )
            } else {
                Icon(
                    imageVector = if (hasFailure) MuseIcons.alertCircle else MuseIcons.circleCheck,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(MusePaddings.screen),
                )
            }
            Spacer(Modifier.width(MusePaddings.contentGap))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = io.zer0.muse.ui.chat.ToolCallVisuals.labelFor(summary.toolName, LocalResources.current),
                    style = MaterialTheme.typography.bodyLargeStrong,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (summary.runningCount > 0) {
                        stringResource(
                            R.string.chat_tool_stats_running,
                            summary.successCount,
                            summary.failureCount,
                            summary.totalCount,
                            summary.runningCount,
                        )
                    } else {
                        stringResource(
                            R.string.chat_tool_stats,
                            summary.successCount,
                            summary.failureCount,
                            summary.totalCount,
                        )
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (hasFailure) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val latestSummaryText = toolTraceRecordSummary(summary.latestRecord, LocalResources.current)
                Text(
                    text = if (latestSummaryText.isEmpty()) {
                        stringResource(R.string.chat_tool_latest_empty)
                    } else {
                        stringResource(R.string.chat_tool_latest, latestSummaryText)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                imageVector = if (expanded) MuseIcons.chevronUp else MuseIcons.chevronDown,
                contentDescription = if (expanded) {
                    stringResource(R.string.action_collapse)
                } else {
                    stringResource(R.string.common_expand)
                },
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(MusePaddings.screen),
            )
        }
        if (expanded) {
            val visibleRecords = summary.records.takeLast(MAX_VISIBLE_TOOL_TRACE_RECORDS)
            Column(modifier = Modifier.padding(start = MusePaddings.screen)) {
                if (visibleRecords.size < summary.records.size) {
                    Text(
                        text = stringResource(
                            R.string.chat_tool_hidden_records,
                            summary.records.size - visibleRecords.size,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = MusePaddings.tightGap),
                    )
                }
                visibleRecords.forEachIndexed { index, record ->
                    ToolCallRecordItem(
                        summary.records.size - visibleRecords.size + index + 1,
                        record,
                    )
                    if (index < visibleRecords.lastIndex) {
                        MuseDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                            thickness = 0.5.dp,
                        )
                    }
                }
            }
        }
    }
}

/**
 * v1.94: 单条工具调用记录展示。
 */
@Composable
private fun ToolCallRecordItem(index: Int, record: ToolCallRecord) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = MusePaddings.contentGap),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "#$index ${record.toolName}",
                style = MaterialTheme.typography.bodyLargeStrong,
            )
            Spacer(Modifier.width(MusePaddings.contentGap))
            Icon(
                imageVector = if (record.isSuccess) MuseIcons.circleCheck else MuseIcons.alertCircle,
                contentDescription = null,
                tint = if (record.isSuccess) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                modifier = Modifier.size(MusePaddings.screen),
            )
            // Terminal state and duration come from the record's execution identity fields.
            record.finishedAt?.let { finished ->
                val started = record.startedAt
                if (started != null && finished >= started) {
                    Spacer(Modifier.width(MusePaddings.contentGap))
                    Text(
                        text = formatToolDuration(finished - started),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (!record.status.isBlank() && record.status != "SUCCESS") {
                Spacer(Modifier.width(MusePaddings.contentGap))
                Text(
                    text = record.status,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        if (record.arguments.isNotBlank()) {
            Text(
                text = stringResource(R.string.chat_tool_call_arguments, record.arguments.take(200)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (record.result.isNotBlank()) {
            Text(
                text = stringResource(R.string.chat_tool_call_result, record.result.take(300)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
