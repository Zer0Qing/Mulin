package io.zer0.muse.ui.chat

import io.zer0.muse.knowledge.retrieval.KnowledgeDocumentSelection
import io.zer0.muse.ui.theme.bodyLargeStrong
import io.zer0.muse.ui.theme.bodyMediumStrong
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.key
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.ai.core.UIMessage
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.tools.DelegationContract.DelegationRequest
import io.zer0.muse.tools.ExplicitDelegationTarget
import io.zer0.muse.ui.taskcard.DelegationGoalDialog
import io.zer0.muse.ui.agentbot.AgentChatHistoryDialog
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.data.prompttemplate.PromptTemplate
import io.zer0.muse.ui.artifact.ArtifactPresentationDialog
import io.zer0.muse.ui.artifact.ReplyChecklistDraftDialog
import io.zer0.muse.ui.assistant.ModelSwitchSheet
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.formatToolDuration
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.taskcard.AgentPlan
import io.zer0.muse.ui.taskcard.AgentPlanStepStatus
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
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
    var showKnowledgeSheet by androidx.compose.runtime.mutableStateOf(false)
    var showPromptTemplateSheet by androidx.compose.runtime.mutableStateOf(false)
    var selectedTemplate by mutableStateOf<ChatTemplateSelection?>(null)
    var showSessionSheet by androidx.compose.runtime.mutableStateOf(false)
    var assistantSwitchOrigin by mutableStateOf<AssistantSwitchOrigin?>(null)
    var showDelegateSheet by androidx.compose.runtime.mutableStateOf<DelegateSheetMode?>(null)
    var delegationGoal by mutableStateOf<DelegationGoalSelection?>(null)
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
) {
    val uiState by viewModel.state.collectAsStateWithLifecycle()
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val context = androidx.compose.ui.platform.LocalContext.current
    val localizedResources = LocalResources.current

    // 阶段 5: 模型切换底部面板
    if (sheetState.showModelSheet) {
        val selection = viewModel.modelPickerSelection(uiState)
        var browsingProviderId by rememberSaveable(effectiveChatSessionId(uiState)) { mutableStateOf<String?>(null) }
        ModelSwitchSheet(
            providers = uiState.providers,
            activeProviderId = browsingProviderId ?: selection.current?.providerId ?: uiState.activeProviderId,
            selectedModelId = selection.current?.modelId,
            onPickProvider = { browsingProviderId = it },
            onPickModel = viewModel::setSelectedModel,
            chatSelection = selection,
            onPickExactModel = viewModel::setSessionModel,
            onRefreshModels = viewModel::refreshModels,
            isFetchingModels = uiState.isFetchingModels,
            fetchModelsError = uiState.fetchModelsError,
            onDismiss = { sheetState.showModelSheet = false },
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
    // v1.97: 合并展示任务待办 + 工具调用历史,可滑动查看
    if (sheetState.showToolCallSheet) {
        val latestPlan = uiState.agentPlans.values.maxByOrNull { it.createdAt }
        val effectiveSessionId = if (uiState.isAgentMode) uiState.agentSessionId else uiState.currentSessionId
        MuseBottomSheet(
            onDismissRequest = { sheetState.showToolCallSheet = false },
        ) {
            ToolCallHistorySheet(
                records = mergeToolCallRecords(
                    records = uiState.toolCallHistory,
                    messages = messages,
                    sessionId = effectiveSessionId.orEmpty(),
                ),
                agentPlan = latestPlan,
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
        io.zer0.muse.ui.knowledge.KnowledgeDocumentPicker(
            assistant = uiState.currentAssistant,
            knowledgeDocs = knowledgeDocs,
            onPick = { document ->
                val mention = KnowledgeDocumentSelection.label(document) + " "
                val current = viewModel.state.value.input
                viewModel.updateInput(if (current.isBlank()) mention else "$current\n$mention")
                sheetState.showKnowledgeSheet = false
            },
            onDismiss = { sheetState.showKnowledgeSheet = false },
        )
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
            val recipient = viewModel.composerRecipient() ?: return
            val message = (delegateMode as? DelegateSheetMode.Message)?.msg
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
                        assistants.forEach { assistant ->
                            val name = assistant.name.ifBlank { stringResource(R.string.chat_delegate_unnamed_assistant) }
                            MuseListItem(
                                headlineContent = { Text(name) },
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
        DelegationGoalDialog(
            targetName = selection.target.label,
            initialGoal = selection.initialGoal,
            quotedText = selection.quotedText,
            onSubmit = { goal ->
                sheetState.finishDelegationGoal(selection) {
                    viewModel.sendExplicitDelegation(
                        selection.recipient, selection.target, goal, selection.quotedMessageId, selection.quotedText,
                    )
                }
            },
            onDismiss = { sheetState.finishDelegationGoal(selection) },
        )
    }
    sheetState.sessionExport?.let { request ->
        if (viewModel.isSessionExportCurrent(request)) {
            val fallbackTitle = stringResource(R.string.chat_new_session)
            val chooserTitle = stringResource(R.string.chat_share_whole_conversation)
            val unavailable = stringResource(R.string.chat_share_session_unavailable)
            val failed = stringResource(R.string.chat_share_session_failed)
            ExportFormatPickerDialog(
                sessionTitle = io.zer0.muse.data.session.displaySessionTitle(request.title, fallbackTitle),
                onDismiss = { sheetState.sessionExport = null },
                onFormatSelected = select@{ format ->
                    if (sheetState.sessionExport !== request) return@select
                    sheetState.sessionExport = null
                    ioScope.launch {
                        resultOf { viewModel.prepareSessionShare(context, request, format) }
                            .onSuccess { intent ->
                                if (intent != null && viewModel.isSessionExportCurrent(request)) {
                                    io.zer0.muse.util.ShareIntentHelper.startChooserSafely(context, intent, chooserTitle)
                                } else {
                                    MuseToast.show(unavailable)
                                }
                            }.onError { _, cause ->
                                Logger.w("ChatShare", "Could not export chat: " + cause?.javaClass?.simpleName)
                                MuseToast.show(failed)
                            }
                    }
                },
            )
        } else {
            LaunchedEffect(request) { if (sheetState.sessionExport === request) sheetState.sessionExport = null }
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
                    } else null,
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
private fun ToolCallHistorySheet(records: List<ToolCallRecord>, agentPlan: AgentPlan? = null, modifier: Modifier = Modifier) {
    val plan = agentPlan
    val summaries = summarizeToolTrace(records)
    // v2.0.1: 任务谱系 — 按轮次（turnId）聚合的步骤链（composable 上下文里预计算）
    val runs = remember(records) { groupToolRecordsIntoRuns(records) }
    val hasPlan = plan != null && plan.steps.isNotEmpty()

    LazyColumn(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(max = 480.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            bottom = MusePaddings.contentGap,
        ),
    ) {
        if (hasPlan) {
            item(key = "tool_plan_title") {
                Text(
                    text = stringResource(R.string.chat_task_todo_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                Spacer(Modifier.height(MusePaddings.contentGap))
            }
            items(
                items = plan.steps,
                key = { step -> "tool_plan_${step.id}" },
                contentType = { "tool_plan_step" },
            ) { step ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = MusePaddings.labelVerticalGap),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val statusColor = when (step.status) {
                        AgentPlanStepStatus.DONE -> MaterialTheme.colorScheme.primary
                        AgentPlanStepStatus.FAILED -> MaterialTheme.colorScheme.error
                        AgentPlanStepStatus.IN_PROGRESS -> MaterialTheme.colorScheme.primary
                        AgentPlanStepStatus.SKIPPED -> MaterialTheme.colorScheme.outline
                        AgentPlanStepStatus.PENDING -> MaterialTheme.colorScheme.outline
                        // Phase 3: 新增终态 — 超时按失败色显示,取消用弱化色
                        AgentPlanStepStatus.TIMED_OUT -> MaterialTheme.colorScheme.error
                        AgentPlanStepStatus.CANCELLED -> MaterialTheme.colorScheme.outline
                    }
                    when (step.status) {
                        AgentPlanStepStatus.DONE -> Icon(
                            MuseIcons.circleCheck,
                            null,
                            tint = statusColor,
                            modifier = Modifier.size(MusePaddings.screen),
                        )
                        AgentPlanStepStatus.FAILED -> Icon(
                            MuseIcons.alertCircle,
                            null,
                            tint = statusColor,
                            modifier = Modifier.size(MusePaddings.screen),
                        )
                        else -> Box(
                            modifier = Modifier
                                .size(MusePaddings.contentGap)
                                .clip(CircleShape)
                                .background(statusColor),
                        )
                    }
                    Spacer(Modifier.width(MusePaddings.contentGap))
                    Text(
                        text = step.title,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (step.status == AgentPlanStepStatus.PENDING ||
                            step.status == AgentPlanStepStatus.SKIPPED
                        ) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = stringResource(step.status.labelRes),
                        style = MaterialTheme.typography.labelSmall,
                        color = statusColor,
                    )
                }
            }
            item(key = "tool_plan_divider") {
                Spacer(Modifier.height(MusePaddings.screen))
                MuseDivider(
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                    thickness = 0.5.dp,
                )
            }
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

        if (!hasPlan && records.isEmpty()) {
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
