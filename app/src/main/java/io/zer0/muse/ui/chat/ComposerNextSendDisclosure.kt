package io.zer0.muse.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ModelReference
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.semiLarge
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.workspace.WorkspaceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

/** 发送前可能调用的辅助服务；私密附件禁止外发时视觉辅助不进入计划。 */
internal data class ComposerAuxiliaryPlan(
    val visionHelperPlanned: Boolean,
    val visionHelperBlockedByPrivacy: Boolean,
    val webSearchPlanned: Boolean,
    val speechPlanned: Boolean,
)

internal fun resolveComposerAuxiliaryPlan(
    mainSupportsVision: Boolean,
    hasPendingImages: Boolean,
    visionHelperEnabled: Boolean,
    privateAttachmentBlocksAuxiliary: Boolean,
    webSearchEnabled: Boolean,
    speechConfigured: Boolean,
): ComposerAuxiliaryPlan {
    val imageNeedsVisionHelper = hasPendingImages && !mainSupportsVision
    return ComposerAuxiliaryPlan(
        visionHelperPlanned = imageNeedsVisionHelper && visionHelperEnabled && !privateAttachmentBlocksAuxiliary,
        visionHelperBlockedByPrivacy = imageNeedsVisionHelper && privateAttachmentBlocksAuxiliary,
        webSearchPlanned = webSearchEnabled,
        speechPlanned = speechConfigured,
    )
}

/**
 * 主输入框旁的按需目标提示：
 * - 只在首次使用、选择变化（待用模型不同于上次实际回复）、模型/工作区权限缺失或模型归属未知时显示；
 * - 同时给出当前实际模型与下次发送待用模型；
 * - 发送前列出可能调用的辅助服务。
 */
internal fun shouldShowComposerSendTarget(
    nextModel: ModelReference?,
    actual: LastAssistantModelResolution,
    missingModel: Boolean,
    workspaceRevoked: Boolean,
    firstUse: Boolean,
    auxiliaryPending: Boolean = false,
    showDisclosure: Boolean = true,
): Boolean {
    if (!showDisclosure && !missingModel && !workspaceRevoked) return false
    if (firstUse || missingModel || workspaceRevoked || auxiliaryPending) return true
    if (actual is LastAssistantModelResolution.Unknown) return true
    return actual is LastAssistantModelResolution.Resolved && nextModel != null && actual.reference != nextModel
}

@Composable
internal fun ComposerNextSendDisclosure(
    mainSupportsVision: Boolean,
    visionEnabled: Boolean,
    privateSession: Boolean,
    workspaceRevoked: Boolean,
    viewModel: ChatViewModel,
    state: ChatUiState,
    messages: List<UIMessage>,
    onOpenModelPicker: () -> Unit,
    onOpenProviderSettings: () -> Unit,
    onOpenWorkspace: () -> Unit,
    privateAttachmentSelected: Boolean = false,
    showDisclosure: Boolean = true,
) {
    val settings: SettingsRepository = koinInject()
    val visionSelection by settings.visionSelectionFlow.collectAsStateWithLifecycle(initialValue = null)
    val selection = viewModel.modelPickerSelection(state)
    val nextModel = selection.current
    val actual = remember(messages, state.providers) { resolveLastAssistantModelResolution(messages, state.providers) }
    val missingSetup = viewModel.missingFirstChatModelSetup(state)
    val missingModel = missingSetup != null
    val firstUse = messages.none { it.role == MessageRole.ASSISTANT }
    val hasPendingImages = state.pendingImages.isNotEmpty()
    if (!shouldShowComposerSendTarget(
            nextModel, actual, missingModel, workspaceRevoked, firstUse,
            auxiliaryPending = hasPendingImages && !mainSupportsVision,
            showDisclosure = showDisclosure,
        )
    ) return
    val visionModelLabel = visionSelection?.let { (providerId, modelId) ->
        if (providerId.isNullOrBlank() || modelId.isNullOrBlank()) {
            null
        } else {
            val provider = state.providers.firstOrNull { it.id == providerId }
            val model = provider?.models?.firstOrNull { it.id == modelId }
            val modelName = model?.name?.ifBlank { model.id } ?: modelId
            val providerName = provider?.displayName?.ifBlank { provider.id } ?: providerId
            "$modelName（$providerName）"
        }
    }
    val sessionId = effectiveGenerationSessionId(state)
    val allBlocked = remember(sessionId, state.pendingImages) { androidx.compose.runtime.mutableStateOf(false) }
    val auxiliary = resolveComposerAuxiliaryPlan(
        mainSupportsVision = mainSupportsVision,
        hasPendingImages = hasPendingImages,
        visionHelperEnabled = visionEnabled,
        privateAttachmentBlocksAuxiliary = privateSession || privateAttachmentSelected || allBlocked.value,
        webSearchEnabled = state.webSearchEnabled,
        speechConfigured = state.mediaConfig.ttsEngine.isNotBlank() && state.mediaConfig.ttsEngine != "system",
    )
    val nextLabel = modelDisplay(nextModel, state.providers)
    val actualLabel = (actual as? LastAssistantModelResolution.Resolved)?.let { modelDisplay(it.reference, state.providers) }
    Surface(
        shape = MuseShapes.semiLarge,
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth().padding(horizontal = MuseSpacing.sm, vertical = MuseSpacing.xxs),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(start = MuseSpacing.md, end = MuseSpacing.xs, top = MuseSpacing.xs, bottom = MuseSpacing.xs),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
                    if (missingModel) {
                        Text(
                            text = stringResource(R.string.audit11_next_send_missing),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    } else if (nextLabel != null) {
                        Text(
                            text = stringResource(R.string.audit11_model_next_send, nextLabel.first, nextLabel.second),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    when (actual) {
                        is LastAssistantModelResolution.Resolved -> if (actualLabel != null && (missingModel || actual.reference != nextModel)) {
                            Text(
                                text = stringResource(R.string.audit11_composer_actual, actualLabel.first, actualLabel.second),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        is LastAssistantModelResolution.Unknown -> Text(
                            text = stringResource(R.string.audit11_composer_actual_unknown),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        LastAssistantModelResolution.NoReply -> Unit
                    }
                    if (actual is LastAssistantModelResolution.Resolved && nextModel != null &&
                        actual.reference != nextModel
                    ) {
                        Text(
                            text = stringResource(R.string.audit11_composer_pending_differs),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    val auxParts = buildList {
                        when {
                            auxiliary.visionHelperBlockedByPrivacy -> add(stringResource(R.string.audit11_private_attachment_blocks_aux))
                            auxiliary.visionHelperPlanned -> add(
                                stringResource(
                                    R.string.audit11_composer_aux_vision,
                                    visionModelLabel ?: stringResource(R.string.audit11_auth_scope_default),
                                ),
                            )
                            hasPendingImages && !mainSupportsVision -> add(stringResource(R.string.audit11_composer_aux_vision_blocked))
                        }
                        if (auxiliary.webSearchPlanned) add(stringResource(R.string.audit11_composer_aux_search))
                        if (auxiliary.speechPlanned) add(stringResource(R.string.audit11_composer_aux_speech))
                    }
                    if (auxParts.isNotEmpty()) Text(
                        text = stringResource(R.string.audit11_composer_aux_title) + "：" + auxParts.joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (missingModel) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.audit11_composer_fix_model),
                        onClick = {
                            viewModel.cancelUnsubmittedModelSetupSend()
                            onOpenProviderSettings()
                        },
                        variant = IosCapsuleButtonVariant.Text,
                        fillWidth = false,
                        labelMaxLines = 2,
                    )
                } else {
                    MuseCapsuleButton(
                        text = stringResource(R.string.audit11_composer_change_model),
                        onClick = onOpenModelPicker,
                        variant = IosCapsuleButtonVariant.Text,
                        fillWidth = false,
                        labelMaxLines = 2,
                    )
                }
            }
            if (!sessionId.isNullOrBlank() && hasPendingImages && !mainSupportsVision && visionEnabled && !privateSession) {
                AuxiliaryImageChoices(sessionId, state.pendingImages) { allBlocked.value = it }
            }
            if (workspaceRevoked) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.audit11_next_send_workspace_revoked),
                        modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                        maxLines = 3,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    MuseCapsuleButton(
                        text = stringResource(R.string.audit11_composer_fix_workspace),
                        onClick = onOpenWorkspace,
                        variant = IosCapsuleButtonVariant.Text,
                        fillWidth = false,
                        labelMaxLines = 2,
                    )
                }
            }
        }
    }
}

private fun modelDisplay(reference: ModelReference?, providers: List<ProviderConfig>): Pair<String, String>? {
    reference ?: return null
    val provider = providers.firstOrNull { it.id == reference.providerId }
    val model = provider?.models?.firstOrNull { it.id == reference.modelId }
    val modelName = model?.name?.ifBlank { model.id } ?: reference.modelId
    val providerName = provider?.displayName?.ifBlank { provider.id } ?: reference.providerId
    return modelName to providerName
}

@Composable
internal fun rememberDraftFileStates(
    sessionId: String?,
    documents: List<PendingDocument>,
): Map<String, DraftAttachmentAvailability> {
    if (documents.none { !it.workspacePath.isNullOrBlank() }) return emptyMap()
    val workspace: WorkspaceManager = koinInject()
    val states by androidx.compose.runtime.key(sessionId, documents) {
        produceState<Map<String, DraftAttachmentAvailability>>(emptyMap()) {
            value = withContext(Dispatchers.IO) {
                draftAttachmentAvailability(documents) { file ->
                    resultOf { probeDraftAttachment(workspace, file, sessionId.orEmpty()) }
                        .onError { _, error -> Logger.w("Composer", "Could not verify attachment access", error) }
                        .getOrNull() ?: DraftAttachmentProbe(false, false, false, true, false)
                }.associate { (document, status) -> document.workspacePath.orEmpty() to status }
            }
        }
    }
    return states
}
