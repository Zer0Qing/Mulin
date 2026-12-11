package io.zer0.muse.ui.groupchat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.groupchat.groupDiscussionMinimumMembers
import io.zer0.muse.data.groupchat.groupSpeakingMemberIds
import io.zer0.muse.ui.chat.SmartImage
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseChip
import io.zer0.muse.ui.common.form.MuseSlider
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.bodyMediumStrong
import io.zer0.muse.ui.theme.semiLarge

/**
 * v2.6.7: 待发送附件预览行。
 *
 * 之前 `pendingFileAttachments` 只参与 canSend 判断，界面完全不渲染 ——
 * 用户选了附件看不到，也删不掉（removePendingFileAttachment 零调用）。
 * 这里给一个可横向滚动的文件名 + 删除按钮行。
 */
@Composable
fun PendingAttachmentsRow(attachments: List<FileAttachment>, onRemove: ((Int) -> Unit)?, modifier: Modifier = Modifier) {
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(horizontal = 2.dp),
    ) {
        itemsIndexed(attachments, key = { index, file -> "${file.name}_$index" }) { index, file ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .clip(MuseShapes.semiLarge)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            ) {
                if (file.knowledgeDocumentId != null) {
                    Icon(MuseIcons.book, contentDescription = null, modifier = Modifier.size(MuseIconSizes.iconSmall))
                }
                Text(
                    text = file.name,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 140.dp),
                )
                if (onRemove != null) {
                    io.zer0.muse.ui.common.media.AttachmentRemoveButton(
                        contentDescription = stringResource(R.string.common_delete),
                        onClick = { onRemove(index) },
                        modifier = Modifier.size(MuseIconSizes.iconSmall),
                    )
                }
            }
        }
    }
}

/**
 * 待发送图片预览行 — 可点击右上角删除。
 */
@Composable
fun PendingImagesRow(images: List<String>, onRemove: ((String) -> Unit)?, modifier: Modifier = Modifier) {
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(horizontal = 2.dp),
    ) {
        itemsIndexed(images, key = { idx, image -> "$idx:${image.hashCode()}" }) { _, image ->
            Box(modifier = Modifier.size(64.dp)) {
                SmartImage(
                    model = image,
                    contentDescription = stringResource(R.string.groupchat_pending_image),
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(MuseShapes.semiLarge),
                )
                if (onRemove != null) {
                    io.zer0.muse.ui.common.media.AttachmentRemoveButton(
                        contentDescription = stringResource(R.string.common_delete),
                        onClick = { onRemove(image) },
                        modifier = Modifier.align(Alignment.TopEnd),
                    )
                }
            }
        }
    }
}

/**
 * 成员列表对话框。
 */
@Composable
internal fun MembersDialog(
    memberIds: List<String>,
    assistantsById: Map<String, AssistantEntity>,
    observerIds: Set<String>,
    hostId: String?,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
) {
    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.groupchat_members_title, memberIds.size),
        content = {
            if (memberIds.isEmpty()) {
                Text(
                    text = stringResource(R.string.groupchat_no_members),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                ) {
                    memberIds.forEach { id ->
                        val assistant = assistantsById[id]
                        Column {
                            Text(
                                text = assistant?.name ?: stringResource(R.string.groupchat_member_missing),
                                style = MaterialTheme.typography.bodyMediumStrong,
                            )
                            if (assistant != null) {
                                Text(
                                    text = stringResource(
                                        when {
                                            !assistant.enabled || !assistant.allowGroupChat -> R.string.groupchat_member_unavailable
                                            id in observerIds -> R.string.groupchat_member_observer
                                            id == hostId -> R.string.groupchat_member_host
                                            else -> R.string.groupchat_member_speaker
                                        },
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmText = stringResource(R.string.groupchat_edit_members),
        onConfirm = onEdit,
        dismissText = stringResource(R.string.common_close),
    )
}

/**
 * v1.97: 编辑群聊对话框 — 改名 + 改成员。
 *
 * 按 [CreateGroupChatDialog] 的样式,预填当前群聊名与已选成员,
 * 保存时调用 [GroupChatViewModel.updateChat]。
 *
 * @param initialName 当前群聊名(预填)
 * @param assistants 全部助手列表(成员候选)
 * @param initialMemberIds 当前成员 id 列表(预选)
 * @param onDismiss 关闭回调
 * @param onConfirm 确认回调(newName, newMemberIds)
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EditGroupChatDialog(
    // v1.0.74 fix (前端审计 6.3): 稳定 key — 用 chatId 而非 initialMemberIds,
    // 否则群聊元数据 Flow 刷新时 key 变化重置用户编辑中的成员/模式选择。
    dialogKey: String,
    initialName: String,
    assistants: List<AssistantEntity>,
    initialMemberIds: List<String>,
    initialDiscussionMode: String = "round_robin",
    initialAutoMaxRounds: Int = 5,
    initialHostId: String? = null,
    initialReplyLengthMode: String = "standard",
    initialObserverIds: List<String> = emptyList(),
    onDismiss: () -> Unit,
    onConfirm: suspend (
        newName: String,
        newMemberIds: List<String>,
        newDiscussionMode: String,
        newAutoMaxRounds: Int,
        newHostId: String?,
        newReplyLengthMode: String,
        newObserverIds: List<String>,
    ) -> Boolean,
) {
    // v1.97: 用 rememberSaveable 持久化编辑中的状态,旋转屏不丢
    // v1.0.74 fix (前端审计 6.3): key 统一用 dialogKey(chatId),避免元数据刷新重置编辑
    var name by rememberSaveable(dialogKey) { mutableStateOf(initialName) }
    var selectedMemberIds by rememberSaveable(dialogKey) {
        mutableStateOf(initialMemberIds.toSet())
    }
    var showErrors by rememberSaveable(dialogKey) { mutableStateOf(false) }
    // v2.x: 讨论模式状态
    var discussionMode by rememberSaveable(dialogKey) { mutableStateOf(initialDiscussionMode) }
    var autoMaxRounds by rememberSaveable(dialogKey) { mutableStateOf(initialAutoMaxRounds) }
    var hostId by rememberSaveable(dialogKey) {
        mutableStateOf(if (initialDiscussionMode == "host") initialHostId.orEmpty() else "")
    }
    // v2.x: 发言长度档位状态(brief/standard/detailed)
    var replyLengthMode by rememberSaveable(dialogKey) { mutableStateOf(initialReplyLengthMode) }
    // v2.x: 观察者成员(不参与默认轮转发言)
    var observerIds by rememberSaveable(dialogKey) { mutableStateOf(initialObserverIds.toSet()) }

    val maxNameLength = 30
    val nameError = showErrors && name.isBlank()
    val eligibleIds = assistants.filter { it.enabled && it.allowGroupChat }.mapTo(mutableSetOf()) { it.id }
    val assistantIds = assistants.mapTo(mutableSetOf()) { it.id }
    val missingIds = (initialMemberIds + selectedMemberIds).distinct().filterNot { it in assistantIds }
    val candidates = assistants.filter {
        it.id in eligibleIds || it.id in initialMemberIds || it.id in selectedMemberIds
    }
    val memberIds = selectedMemberIds.toList()
    val activeObservers = observerIds.filter { it in memberIds }
    val speakerIds = groupSpeakingMemberIds(memberIds.filter { it in eligibleIds }, activeObservers)
    val minimumSpeakers = groupDiscussionMinimumMembers(discussionMode)
    val configuredHost = when {
        discussionMode == "host" -> hostId.takeIf(String::isNotBlank)
        discussionMode == initialDiscussionMode -> initialHostId
        else -> null
    }
    val discussionChanged = memberIds != initialMemberIds.distinct() ||
        activeObservers.toSet() != initialObserverIds.toSet() ||
        discussionMode != initialDiscussionMode || configuredHost != initialHostId
    val hasUnavailableAddition = memberIds.any { it !in initialMemberIds && it !in eligibleIds }
    val memberError = discussionChanged && speakerIds.size < minimumSpeakers
    val hostError = discussionChanged && discussionMode == "host" && configuredHost !in speakerIds

    // 讨论模式列表
    val modeOptions = listOf(
        "round_robin" to R.string.groupchat_mode_round_robin,
        "auto" to R.string.groupchat_mode_auto,
        "debate" to R.string.groupchat_mode_debate,
        "host" to R.string.groupchat_mode_host,
    )
    val modeDescMap = mapOf(
        "round_robin" to R.string.groupchat_mode_round_robin_desc,
        "auto" to R.string.groupchat_mode_auto_desc,
        "debate" to R.string.groupchat_mode_debate_desc,
        "host" to R.string.groupchat_mode_host_desc,
    )

    GroupChatManagementDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.groupchat_edit_title),
        confirmText = stringResource(R.string.common_save),
        onSubmit = {
            val trimmedName = name.trim()
            if (trimmedName.isBlank() || hasUnavailableAddition || memberError || hostError) {
                showErrors = true
                GroupChatFormResult.INVALID
            } else if (onConfirm(
                    trimmedName, memberIds, discussionMode, autoMaxRounds,
                    configuredHost, replyLengthMode, activeObservers,
                )
            ) {
                GroupChatFormResult.SAVED
            } else {
                GroupChatFormResult.FAILED
            }
        },
        content = { saving ->
            // 群聊名输入框
            MuseTextField(
                value = name,
                enabled = !saving,
                onValueChange = { newName ->
                    showErrors = false
                    name = newName.take(maxNameLength)
                },
                label = { Text(stringResource(R.string.groupchat_edit_name_hint)) },
                singleLine = true,
                isError = nameError,
                supportingText = if (nameError) {
                    { Text(stringResource(R.string.groupchat_name_required), color = MaterialTheme.colorScheme.error) }
                } else {
                    { Text("${name.length}/$maxNameLength") }
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(16.dp))

            // 成员选择
            Text(
                text = stringResource(R.string.groupchat_select_members),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            if (candidates.isEmpty() && missingIds.isEmpty()) {
                Text(
                    text = stringResource(R.string.groupchat_no_assistants),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (missingIds.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.groupchat_missing_member_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                )
                Column(modifier = Modifier.fillMaxWidth()) {
                    missingIds.forEach { id ->
                        val selected = id in selectedMemberIds
                        MuseChip(
                            enabled = !saving,
                            selected = selected,
                            onClick = {
                                showErrors = false
                                selectedMemberIds = if (selected) selectedMemberIds - id else selectedMemberIds + id
                            },
                            label = stringResource(R.string.groupchat_member_missing),
                        )
                    }
                }
            }
            if (candidates.isNotEmpty()) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                    verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                ) {
                    candidates.forEach { assistant ->
                        val selected = assistant.id in selectedMemberIds
                        MuseChip(
                            enabled = !saving,
                            selected = selected,
                            onClick = {
                                showErrors = false
                                selectedMemberIds = if (selected) {
                                    selectedMemberIds - assistant.id
                                } else {
                                    selectedMemberIds + assistant.id
                                }
                            },
                            label = if (assistant.id in eligibleIds) {
                                assistant.name
                            } else {
                                stringResource(R.string.groupchat_member_unavailable_name, assistant.name)
                            },
                        )
                    }
                }
            }
            // v2.x: 观察者成员 — 从已选成员中指定,不参与默认轮转发言
            val selectedAssistants = assistants.filter { it.id in selectedMemberIds && it.id in eligibleIds }
            if (selectedAssistants.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                Text(
                    text = stringResource(R.string.groupchat_observers),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                    verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                ) {
                    selectedAssistants.forEach { assistant ->
                        val isObserver = assistant.id in observerIds
                        MuseChip(
                            enabled = !saving,
                            selected = isObserver,
                            onClick = {
                                observerIds = if (isObserver) {
                                    observerIds - assistant.id
                                } else {
                                    observerIds + assistant.id
                                }
                            },
                            label = assistant.name,
                        )
                    }
                }
            }
            if (memberError || hasUnavailableAddition) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(
                        when {
                            hasUnavailableAddition -> R.string.groupchat_remove_unavailable_selection
                            minimumSpeakers > 1 -> R.string.groupchat_need_two_speakers
                            memberIds.isNotEmpty() -> R.string.groupchat_need_speaker
                            else -> R.string.groupchat_edit_member_required
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Spacer(Modifier.height(8.dp))
            Text(
                text = pluralStringResource(R.plurals.groupchat_selected_members, memberIds.size, memberIds.size),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier.fillMaxWidth(),
            )

            // ── v2.x: 讨论模式选择 ──
            Spacer(Modifier.height(20.dp))
            Text(
                text = stringResource(R.string.groupchat_mode_title),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
            ) {
                modeOptions.forEach { (mode, labelRes) ->
                    MuseChip(
                        enabled = !saving,
                        selected = discussionMode == mode,
                        onClick = { discussionMode = mode },
                        label = stringResource(labelRes),
                    )
                }
            }
            // 当前模式描述
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(modeDescMap[discussionMode] ?: R.string.groupchat_mode_round_robin_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            )

            if (discussionMode == "host") {
                Spacer(Modifier.height(MusePaddings.itemGap))
                Text(
                    text = stringResource(R.string.groupchat_mode_select_host),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(MusePaddings.contentGap))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                    verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                ) {
                    assistants.filter { it.id in speakerIds }.forEach { assistant ->
                        MuseChip(
                            enabled = !saving,
                            selected = configuredHost == assistant.id,
                            onClick = { hostId = assistant.id },
                            label = assistant.name,
                            modifier = Modifier.testTag("group-discussion-host-${assistant.id}"),
                        )
                    }
                }
                if (hostError && !memberError) {
                    Text(
                        text = stringResource(R.string.groupchat_host_required),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            // ── v2.x: 发言长度档位(简短/标准/详尽) ──
            Spacer(Modifier.height(20.dp))
            Text(
                text = stringResource(R.string.groupchat_length_title),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
            ) {
                listOf(
                    "brief" to R.string.groupchat_length_brief,
                    "standard" to R.string.groupchat_length_standard,
                    "detailed" to R.string.groupchat_length_detailed,
                ).forEach { (lengthMode, labelRes) ->
                    MuseChip(
                        enabled = !saving,
                        selected = replyLengthMode == lengthMode,
                        onClick = { replyLengthMode = lengthMode },
                        label = stringResource(labelRes),
                    )
                }
            }

            // Auto 模式:最大轮数滑块
            if (discussionMode == "auto") {
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.groupchat_mode_auto_rounds),
                        style = MaterialTheme.typography.bodyMedium,
                        // LAYOUT-01: 设置项名称取剩余宽度 + 限行,右侧只保留档位数值,
                        // 防止放大字号/窄窗口下名称被数值挤成一列。
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "$autoMaxRounds",
                        style = MaterialTheme.typography.bodyMediumStrong,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        // LAYOUT-01: 数值列限 1 行。
                        maxLines = 1,
                    )
                }
                MuseSlider(
                    value = autoMaxRounds.toFloat(),
                    onValueChange = { if (!saving) autoMaxRounds = it.toInt().coerceIn(1, 20) },
                    valueRange = 1f..20f,
                    steps = 18,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

        },
    )
}
