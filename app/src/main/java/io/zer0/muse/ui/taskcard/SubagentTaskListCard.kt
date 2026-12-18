package io.zer0.muse.ui.taskcard

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.subagent.SubagentSessionStore
import io.zer0.muse.data.subagent.SubagentThreadStore
import io.zer0.muse.tools.DeferredResultStore
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.AssistantAvatar
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.tiny
import org.koin.compose.koinInject

/**
 * v1.202: 后台子 Agent 任务列表卡片。
 *
 * 展示当前会话中活跃的后台子 agent 线程 + 待处理(PENDING)任务,
 * 让用户感知非阻塞委派的进行中工作,并提供取消入口。
 *
 * 数据来源:
 *  - [activeThreads]: SubagentThreadStore 中状态为 ACTIVE 的线程(每个线程对应一个可续接的子 agent 会话)
 *  - [pendingTasks]: DeferredResultStore 中状态为 PENDING 的任务(尚未 resolve/fail/abort)
 *
 * 两者通常一一对应(注册线程时同时 defer 一个任务),但分别展示以应对解耦场景
 * (例如线程已结束但任务结果未消费,或任务已 abort 但线程未关闭)。
 *
 * UI 行为:
 *  - 默认折叠(避免占用过多视觉空间),点击标题行展开/折叠
 *  - 每个任务一行:状态图标(转圈=运行中 / ✓=完成 / ✗=失败)+ label/taskSummary + 取消按钮
 *  - 空列表(无线程且无待处理任务)时不渲染卡片容器(返回空)
 *
 * @param activeThreads 活跃子 agent 线程列表
 * @param pendingTasks 待处理(PENDING)的延迟任务列表
 * @param onCancel 取消任务的回调,参数为 taskId
 * @param modifier 外部修饰
 */
@Composable
fun SubagentTaskListCard(
    activeThreads: List<SubagentThreadStore.ThreadEntry>,
    pendingTasks: List<DeferredResultStore.DeferredTask>,
    onCancel: (taskId: String) -> Unit,
    onCloseThread: (threadId: String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    // 空列表时不渲染(避免无意义的空卡片噪声)
    if (activeThreads.isEmpty() && pendingTasks.isEmpty()) return

    val session = pendingTasks.firstOrNull()?.parentSessionId ?: activeThreads.firstOrNull()?.parentSessionId
    var expanded by remember(session) { mutableStateOf(false) }
    var selectedThread by remember(session) { mutableStateOf<Pair<String, String>?>(null) }
    val totalCount = io.zer0.muse.ui.chat.SubagentActivity(activeThreads, pendingTasks).count

    ExecutionCardSurface(modifier = modifier.padding(vertical = 4.dp)) {
        SubagentCardHeader(
            activeThreads = activeThreads,
            pendingTasks = pendingTasks,
            totalCount = totalCount,
            expanded = expanded,
            onToggle = { expanded = !expanded },
        )

        AnimatedVisibility(
            visible = expanded,
            enter = MuseMotion.expandFadeEnter(),
            exit = MuseMotion.expandFadeExit(),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                MuseDivider(startIndent = 0.dp, color = MaterialTheme.colorScheme.outlineVariant)

                // 渲染待处理任务(PENDING) —— 这些是尚未完成的延迟任务,显示进度 + 取消按钮
                pendingTasks.forEach { task ->
                    SubagentTaskRow(
                        label = if (task.terminal != null) stringResource(R.string.terminal_title) else task.label,
                        summary = task.terminal?.let {
                            stringResource(R.string.terminal_wait_pending, it.jobId.takeLast(8))
                        } ?: task.taskSummary,
                        waitingForExit = task.terminal != null,
                        status = task.status,
                        taskId = task.taskId,
                        assistantId = activeThreads.firstOrNull { it.threadId == task.threadId }?.assistantId,
                        onCancel = onCancel,
                        onClick = task.threadId?.let { threadId ->
                            { selectedThread = threadId to (activeThreads.firstOrNull { it.threadId == threadId }?.assistantId ?: "") }
                        },
                    )
                }

                // 渲染活跃线程中没有对应 PENDING 任务的(理论上少见,兜底展示)
                OrphanThreadRows(
                    activeThreads = activeThreads,
                    pendingTasks = pendingTasks,
                    onSelect = { thread -> selectedThread = thread.threadId to thread.assistantId },
                    onCloseThread = onCloseThread,
                )
                // 注:此前的 "pendingTasks 与 activeThreads 均为空" 空态分支已被移除 —
                // 函数开头两列表均为空时直接 return,该分支恒不可达(死代码)。
            }
        }
    }

    selectedThread?.takeIf { (threadId, _) ->
        !session.isNullOrBlank() && (
            pendingTasks.any { it.threadId == threadId && it.parentSessionId == session } ||
                activeThreads.any { it.threadId == threadId && it.parentSessionId == session }
            )
    }?.let { (threadId, assistantId) ->
        SubagentTaskDetailSheet(
            parentSessionId = session.orEmpty(),
            threadId = threadId,
            assistantId = assistantId,
            onDismiss = { selectedThread = null },
        )
    }
}

@Composable
internal fun SubagentTaskDetailSheet(threadId: String, assistantId: String, parentSessionId: String, onDismiss: () -> Unit) {
    val threads: SubagentThreadStore = koinInject()
    val sessionStore: SubagentSessionStore = koinInject()
    val assistantRepository: AssistantRepository = koinInject()
    val assistants by assistantRepository.observeAll.collectAsStateWithLifecycle(initialValue = emptyList())
    val assistant = assistants.firstOrNull { it.id == assistantId }
    var history by remember(parentSessionId, threadId) { mutableStateOf<SubagentSessionStore.History?>(null) }
    val messages = history?.messages.orEmpty()
    val loading = history == null

    LaunchedEffect(parentSessionId, threadId) {
        history = io.zer0.common.resultOf {
            val entry = threads.getThread(threadId)
            check(
                parentSessionId.isNotBlank() && entry != null && entry.parentSessionId == parentSessionId &&
                    (assistantId.isBlank() || entry.assistantId == assistantId),
            )
            sessionStore.loadHistory(threadId, maxContextTokens = 200_000)
        }.onError { _, cause -> io.zer0.common.Logger.w("SubagentHistory", "无法读取子会话", cause) }
            .getOrNull() ?: SubagentSessionStore.History(emptyList(), true)
    }

    io.zer0.muse.ui.common.form.MuseBottomSheet(
        onDismissRequest = onDismiss,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(MusePaddings.cardInner),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MusePaddings.iconPadding)) {
                if (assistant != null) {
                    AssistantAvatar(assistant = assistant, avatarSize = 40.dp)
                } else {
                    Icon(
                        imageVector = MuseIcons.robot,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(36.dp),
                    )
                }
                Column {
                    val assistantName = assistant?.name?.takeIf { it.isNotBlank() }
                    Text(
                        text = assistantName ?: stringResource(R.string.subagent_task_list_title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (assistantName != null) {
                        Text(
                            text = stringResource(R.string.subagent_task_list_title),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = stringResource(R.string.subagent_task_detail_count, messages.size),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            MuseDivider(startIndent = 0.dp, color = MaterialTheme.colorScheme.outlineVariant)
            if (history?.incomplete == true) {
                Text(stringResource(R.string.bot_thread_history_incomplete), color = MaterialTheme.colorScheme.error)
            }
            when {
                loading -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MusePaddings.iconPadding),
                    ) {
                        MuseSpinner(
                            size = 18.dp,
                        )
                        Text(stringResource(R.string.subagent_task_detail_loading), style = MaterialTheme.typography.bodyMedium)
                    }
                }
                messages.isEmpty() && history?.incomplete != true -> {
                    Text(
                        stringResource(R.string.subagent_task_detail_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                else -> {
                    messages.forEach { msg ->
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = MuseShapes.medium,
                            color = if (msg.role == io.zer0.ai.core.MessageRole.USER) {
                                MaterialTheme.colorScheme.surfaceContainer
                            } else {
                                MaterialTheme.colorScheme.surface
                            },
                            border = BorderStroke(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant),
                        ) {
                            Column(
                                modifier = Modifier.padding(MusePaddings.cardInner),
                                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                            ) {
                                Text(
                                    text = if (msg.role == io.zer0.ai.core.MessageRole.USER) {
                                        stringResource(R.string.subagent_task_detail_user)
                                    } else {
                                        stringResource(R.string.subagent_task_detail_assistant)
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontWeight = FontWeight.Medium,
                                )
                                androidx.compose.foundation.text.selection.SelectionContainer {
                                    io.zer0.muse.ui.markdown.MarkdownText(
                                        text = msg.content.ifBlank { "(…)" },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 单个延迟任务行:状态图标 + label/summary + 取消按钮。
 *
 * 状态映射(与 [StatusIcon] 保持一致):
 *  - PENDING → 脉冲圆点(运行中),显示取消按钮
 *  - RESOLVED → ✓ 完成态图标(已完成的任务不再显示运行中动画)
 *  - FAILED → ✗ 红色
 *  - ABORTED → ✗ 灰色(视为已取消,不显示取消按钮)
 */
@Composable
private fun SubagentTaskRow(
    label: String?,
    summary: String,
    status: DeferredResultStore.TaskStatus,
    taskId: String,
    assistantId: String? = null,
    waitingForExit: Boolean = false,
    onCancel: (taskId: String) -> Unit,
    onClick: (() -> Unit)? = null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(vertical = 2.dp),
    ) {
        // 助手头像（可用时）；否则显示状态图标
        if (assistantId != null) {
            val assistantRepository: AssistantRepository = koinInject()
            val assistants by assistantRepository.observeAll.collectAsStateWithLifecycle(initialValue = emptyList())
            val assistant = assistants.firstOrNull { it.id == assistantId }
            if (assistant != null) {
                AssistantAvatar(assistant = assistant, avatarSize = 24.dp)
            } else {
                StatusIcon(status = status)
            }
        } else {
            StatusIcon(status = status)
        }

        // label + summary
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            val displayLabel = label?.takeIf { it.isNotBlank() }
                ?: stringResource(R.string.subagent_task_list_title)
            Text(
                text = displayLabel,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (summary.isNotBlank()) {
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // 取消按钮:仅 PENDING 状态可取消，点击后二次确认防误触。
        val cancelLabel = if (waitingForExit) R.string.material_handoff_stop_waiting else R.string.agent_task_stop
        var confirmCancel by remember(taskId) { mutableStateOf(false) }
        if (status == DeferredResultStore.TaskStatus.PENDING) {
            MuseTactileButton(
                icon = MuseIcons.x,
                onClick = { confirmCancel = true },
                contentDescription = stringResource(cancelLabel),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                size = 48.dp,
                iconSize = 16.dp,
            )
        }
        if (confirmCancel) {
            io.zer0.muse.ui.common.feedback.MuseDialog(
                onDismissRequest = { confirmCancel = false },
                title = stringResource(cancelLabel),
                content = {
                    Text(
                        text = if (waitingForExit) stringResource(R.string.terminal_wait_cancel_note) else {
                            summary.ifBlank { label ?: stringResource(R.string.subagent_task_list_title) }
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                },
                confirmText = stringResource(cancelLabel),
                onConfirm = {
                    confirmCancel = false
                    onCancel(taskId)
                },
                dismissText = stringResource(R.string.common_cancel),
                destructive = true,
            )
        }
    }
}

/**
 * 卡片标题行：助手头像（或机器人图标）+ 标题 + 任务计数 + 展开图标。
 *
 * 单独成函数是为了让主 composable 保持在能一眼读完的长度 ——
 * 这一行里有三段互不相关的取数逻辑，混在外面会盖掉真正的主线。
 */
@Composable
private fun SubagentCardHeader(
    activeThreads: List<SubagentThreadStore.ThreadEntry>,
    pendingTasks: List<DeferredResultStore.DeferredTask>,
    totalCount: Int,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MusePaddings.iconPadding),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle),
    ) {
        val assistantRepository: AssistantRepository = koinInject()
        val allAssistants by
            assistantRepository.observeAll.collectAsStateWithLifecycle(initialValue = emptyList())
        val assistantById = remember(allAssistants) { allAssistants.associateBy { it.id } }
        val firstAssistantId = activeThreads.firstOrNull()?.assistantId
            ?: pendingTasks.firstNotNullOfOrNull { task ->
                activeThreads.firstOrNull { it.threadId == task.threadId }?.assistantId
            }
        val headerAssistant = firstAssistantId?.let { assistantById[it] }
        if (headerAssistant != null) {
            AssistantAvatar(assistant = headerAssistant, avatarSize = 24.dp)
        } else {
            Icon(
                imageVector = MuseIcons.robot,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
        }
        Text(
            text = stringResource(
                if (pendingTasks.any { it.terminal != null }) R.string.ux91_wake_waiting_result else R.string.subagent_task_list_title,
            ),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainer,
            shape = MuseShapes.tiny,
        ) {
            Text(
                text = stringResource(R.string.subagent_task_list_count, totalCount),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
        Icon(
            imageVector = if (expanded) MuseIcons.chevronUp else MuseIcons.chevronDown,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * 渲染「有活跃线程但没有对应待处理任务」的那些行。
 *
 * 这类线程通常已经跑完了但没收尾。以前的实现里它们只有点击回调，
 * 没有任何关闭入口，于是会一直挂在任务卡上 —— 抽出来单独成函数，
 * 顺便让主 composable 回到能读的长度。
 */
@Composable
private fun OrphanThreadRows(
    activeThreads: List<SubagentThreadStore.ThreadEntry>,
    pendingTasks: List<DeferredResultStore.DeferredTask>,
    onSelect: (SubagentThreadStore.ThreadEntry) -> Unit,
    onCloseThread: (threadId: String) -> Unit,
) {
    val coveredThreadIds = pendingTasks.mapNotNull { it.threadId }.toSet()
    activeThreads
        .filter { it.threadId !in coveredThreadIds }
        .forEach { thread ->
            SubagentThreadRow(
                assistantId = thread.assistantId,
                onClick = { onSelect(thread) },
                onClose = { onCloseThread(thread.threadId) },
            )
        }
}

/**
 * 兜底:活跃线程但无对应 PENDING 任务时，只显示线程基本信息。
 * 这种情况理论上少见(任务与线程通常 1:1)，仅作展示兜底。
 */
@Composable
private fun SubagentThreadRow(assistantId: String, onClick: (() -> Unit)? = null, onClose: (() -> Unit)? = null) {
    val assistantRepository: AssistantRepository = koinInject()
    val assistants by assistantRepository.observeAll.collectAsStateWithLifecycle(initialValue = emptyList())
    val assistant = assistants.firstOrNull { it.id == assistantId }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(vertical = 2.dp),
    ) {
        if (assistant != null) {
            AssistantAvatar(assistant = assistant, avatarSize = 24.dp)
        } else {
            MuseSpinner(
                size = 14.dp,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = assistant?.name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.delegation_reply_member_unavailable),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        // 这类行没有对应任务，取消语义不适用 —— 给的是「了结这个线程」。
        // 没有它，跑完但没自动收尾的线程会在卡片里一直挂着。
        if (onClose != null) {
            MuseTactileButton(
                icon = MuseIcons.x,
                onClick = onClose,
                contentDescription = stringResource(R.string.subagent_task_close_cd),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                iconSize = MuseIconSizes.iconSmallTiny,
            )
        }
    }
}

/**
 * 状态图标:
 *  - PENDING → 转圈(运行中)
 *  - RESOLVED → ✓ 绿色(已完成)
 *  - FAILED → ✗ 红色
 *  - ABORTED → ✗ 灰色(已取消)
 */
@Composable
private fun StatusIcon(status: DeferredResultStore.TaskStatus) {
    when (status) {
        DeferredResultStore.TaskStatus.PENDING -> {
            io.zer0.muse.ui.common.animation.MuseInkGlyph(
                modifier = Modifier.size(MuseIconSizes.iconSmall),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        DeferredResultStore.TaskStatus.RESOLVED -> {
            Icon(
                imageVector = MuseIcons.circleCheck,
                contentDescription = stringResource(R.string.common_done),
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(14.dp),
            )
        }
        DeferredResultStore.TaskStatus.FAILED -> {
            Icon(
                imageVector = MuseIcons.alertCircle,
                contentDescription = stringResource(R.string.subagent_task_failed),
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(14.dp),
            )
        }
        DeferredResultStore.TaskStatus.ABORTED -> {
            Icon(
                imageVector = MuseIcons.x,
                contentDescription = stringResource(R.string.common_cancel),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}
