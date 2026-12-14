package io.zer0.muse.ui.taskcard

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.tools.DelegationChainTracker
import io.zer0.muse.tools.DelegationOrigin
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.AssistantAvatar
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.tiny
import org.koin.compose.koinInject

/**
 * v1.201: 委派链路卡片。
 *
 * 可视化展示一次主助手 → 子助手 → 子子助手 的委派链路,
 * 含节点状态(RUNNING/COMPLETED/FAILED/TIMEOUT/CANCELLED/PAUSED)、
 * 失败原因下钻、子节点树形结构与点击查看详情。
 *
 * @param roots 顶级委派节点列表(parentRequestId == null)
 * @param modifier 外部修饰
 */
@Composable
fun DelegationChainCard(
    roots: List<DelegationChainTracker.ChainNode>,
    modifier: Modifier = Modifier,
    onCancelMember: ((String, DelegationOrigin) -> Boolean)? = null,
) {
    val assistantRepository: AssistantRepository = koinInject()
    val assistants by assistantRepository.observeAll.collectAsStateWithLifecycle(initialValue = emptyList())
    val assistantById = remember(assistants) { assistants.associateBy { it.id } }
    // 空链路:显示提示文案,不渲染卡片容器(避免空卡噪声)
    if (roots.isEmpty()) {
        Surface(
            modifier = modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            shape = MuseShapes.extraLarge,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Text(
                text = stringResource(R.string.delegation_no_chain),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(MusePaddings.cardInner),
            )
        }
        return
    }

    val totalCount = remember(roots) { countNodes(roots) }

    ExecutionCardSurface(modifier = modifier.padding(vertical = 4.dp)) {
        ExecutionCardHeader(
            icon = MuseIcons.hierarchy,
            title = stringResource(R.string.delegation_chain_title),
            trailing = {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = MuseShapes.tiny,
                ) {
                    Text(
                        text = stringResource(R.string.delegation_node_count, totalCount),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            },
        )
        MuseDivider(startIndent = 0.dp, color = MaterialTheme.colorScheme.outlineVariant)

        // ── 链路根节点列表 ──
        roots.forEach { node ->
            key(node.requestId) {
                val origin = node.origin
                val cancel = if (node.targetType == "team" && origin != null && onCancelMember != null) {
                    { requestId: String -> onCancelMember(requestId, origin) }
                } else {
                    null
                }
                ChainNodeView(node = node, depth = 0, assistantById = assistantById, onCancelMember = cancel)
            }
        }
    }
}

/**
 * 单个链路节点渲染:状态圆点 → 目标徽章 → 任务摘要 → 耗时,
 * 失败节点额外展示错误消息预览;PAUSED 节点展示"等待确认";
 * 有 subNodes 时用 Box 缩进 + Canvas 竖线递归渲染。
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ChainNodeView(
    node: DelegationChainTracker.ChainNode,
    depth: Int,
    assistantById: Map<String, io.zer0.muse.data.assistant.AssistantEntity>,
    onCancelMember: ((String) -> Boolean)? = null,
) {
    var showDetail by remember { mutableStateOf(false) }
    var expanded by remember(node.requestId) { mutableStateOf(true) }
    val indent = (depth * 24).dp

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = indent),
    ) {
        Row(
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            modifier = Modifier
                .fillMaxWidth()
                .clickable { showDetail = true }
                .padding(vertical = 4.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.tinyGap),
            ) {
                androidx.compose.foundation.layout.FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                    verticalArrangement = Arrangement.spacedBy(MusePaddings.tinyGap),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusDot(status = node.status)
                    val assistant = node.targetId.let { assistantById[it] }
                    if (assistant != null) {
                        AssistantAvatar(assistant = assistant, avatarSize = 24.dp)
                    } else {
                        Icon(
                            imageVector = MuseIcons.hierarchy,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    TargetBadge(targetType = node.targetType, targetName = node.targetName)
                    val isErrorStatus = node.status in setOf(
                        DelegationNodeStatus.FAILED,
                        DelegationNodeStatus.TIMEOUT,
                        DelegationNodeStatus.APPROVAL_FAILED,
                    )
                    Text(
                        text = formatNodeDuration(node),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isErrorStatus) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (node.task.isNotBlank()) {
                    Text(
                        text = node.task.take(80),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth().padding(start = 20.dp),
                    )
                }
            }

            // B8-04: 子节点折叠/展开
            if (node.subNodes.isNotEmpty()) {
                MuseTactileButton(
                    icon = if (expanded) MuseIcons.chevronDown else MuseIcons.chevronRight,
                    onClick = { expanded = !expanded },
                    contentDescription = if (expanded) stringResource(R.string.action_collapse) else stringResource(R.string.common_expand),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    size = 48.dp,
                    iconSize = 18.dp,
                )
            }
        }

        val secondaryStatus = when (node.status) {
            DelegationNodeStatus.FAILED -> Pair(
                MuseIcons.alertCircle,
                node.errorMessage?.takeIf {
                    it.isNotBlank()
                } ?: stringResource(R.string.delegation_reply_failed),
            )
            DelegationNodeStatus.APPROVAL_FAILED -> Pair(
                MuseIcons.alertTriangle,
                node.errorMessage?.takeIf {
                    it.isNotBlank()
                } ?: stringResource(R.string.delegation_reply_approval_failed),
            )
            DelegationNodeStatus.TIMEOUT -> Pair(
                MuseIcons.clock,
                node.errorMessage?.takeIf {
                    it.isNotBlank()
                } ?: stringResource(R.string.delegation_reply_timed_out),
            )
            DelegationNodeStatus.AWAITING_APPROVAL -> Pair(MuseIcons.shield, stringResource(R.string.delegation_reply_awaiting))
            DelegationNodeStatus.PAUSED -> Pair(MuseIcons.pause, stringResource(R.string.delegation_status_paused))
            DelegationNodeStatus.REJECTED -> Pair(
                MuseIcons.x,
                node.errorMessage?.takeIf {
                    it.isNotBlank()
                } ?: stringResource(R.string.delegation_reply_rejected),
            )
            DelegationNodeStatus.POLICY_BLOCKED -> Pair(
                MuseIcons.lock,
                node.errorMessage?.takeIf {
                    it.isNotBlank()
                } ?: stringResource(R.string.delegation_reply_blocked),
            )
            DelegationNodeStatus.CANCELLED -> Pair(MuseIcons.pause, stringResource(R.string.delegation_reply_cancelled))
            DelegationNodeStatus.RUNNING, DelegationNodeStatus.COMPLETED -> null
        }
        if (secondaryStatus != null) {
            val (statusIcon, statusText) = secondaryStatus
            val tint = when (node.status) {
                DelegationNodeStatus.FAILED, DelegationNodeStatus.APPROVAL_FAILED, DelegationNodeStatus.TIMEOUT -> MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, top = 2.dp, bottom = 2.dp),
            ) {
                Icon(
                    imageVector = statusIcon,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(12.dp),
                )
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelSmall,
                    color = tint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // 子节点:Box 缩进 + Canvas 画竖线 + 递归渲染
        if (node.subNodes.isNotEmpty() && expanded) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min)
                    .padding(top = 4.dp),
            ) {
                Box(
                    modifier = Modifier
                        .width(24.dp)
                        .fillMaxHeight(),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    val lineColor = MaterialTheme.colorScheme.outlineVariant
                    Canvas(
                        modifier = Modifier
                            .fillMaxHeight()
                            .width(2.dp),
                    ) {
                        drawLine(
                            color = lineColor,
                            start = Offset(size.width / 2f, 0f),
                            end = Offset(size.width / 2f, size.height),
                            strokeWidth = 2f,
                        )
                    }
                }
                Spacer(Modifier.width(MusePaddings.contentGap))
                Column(
                    verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                    modifier = Modifier.weight(1f),
                ) {
                    node.subNodes.forEach { sub ->
                        key(sub.requestId) {
                            ChainNodeView(
                                node = sub,
                                depth = depth + 1,
                                assistantById = assistantById,
                                onCancelMember = onCancelMember.takeIf { depth == 0 },
                            )
                        }
                    }
                }
            }
        }
    }

    // 详情弹窗(点击节点触发)
    if (showDetail) {
        val stopFailed = stringResource(R.string.agent_task_stop_failed)
        val stopMember = onCancelMember?.takeIf {
            depth == 1 && node.targetType == "assistant" && node.status == DelegationNodeStatus.RUNNING && node.finishedAt == null
        }
        NodeDetailDialog(
            node = node,
            onDismiss = { showDetail = false },
            onStopMember = stopMember?.let { stop ->
                {
                    if (stop(node.requestId)) showDetail = false else MuseToast.show(stopFailed)
                }
            },
        )
    }
}

/** 状态圆点:RUNNING 用脉冲动画,其余为实心圆。 */
@Composable
private fun StatusDot(status: DelegationNodeStatus) {
    val color = when (status) {
        DelegationNodeStatus.RUNNING -> MaterialTheme.colorScheme.primary
        DelegationNodeStatus.COMPLETED -> MaterialTheme.colorScheme.primary
        DelegationNodeStatus.FAILED -> MaterialTheme.colorScheme.error
        DelegationNodeStatus.TIMEOUT -> MaterialTheme.colorScheme.tertiary
        DelegationNodeStatus.CANCELLED -> MaterialTheme.colorScheme.outline
        DelegationNodeStatus.PAUSED, DelegationNodeStatus.AWAITING_APPROVAL -> MaterialTheme.colorScheme.secondary
        DelegationNodeStatus.REJECTED, DelegationNodeStatus.POLICY_BLOCKED -> MaterialTheme.colorScheme.outline
        DelegationNodeStatus.APPROVAL_FAILED -> MaterialTheme.colorScheme.error
    }

    if (status == DelegationNodeStatus.RUNNING) {
        // 脉冲动画:alpha 0.3f → 1f 来回
        val alpha = if (MuseMotion.isReducedMotion()) {
            0.65f
        } else {
            val transition = rememberInfiniteTransition(label = "delegationPulse")
            val animatedAlpha by transition.animateFloat(
                initialValue = 0.3f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = MuseMotion.tween(MuseAnimation.LOOP_SLOW_MS),
                    repeatMode = RepeatMode.Reverse,
                ),
                label = "delegationPulseAlpha",
            )
            animatedAlpha
        }
        Box(
            modifier = Modifier
                .size(12.dp)
                .clip(CircleShape)
                .background(color = color.copy(alpha = alpha)),
        )
    } else {
        Box(
            modifier = Modifier
                .size(12.dp)
                .clip(CircleShape)
                .background(color = color),
        )
    }
}

/** 目标徽章:展示 targetType + targetName,类似文件树里的文件夹标签。 */
@Composable
private fun TargetBadge(targetType: String, targetName: String) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(percent = 50),
    ) {
        Text(
            text = targetName.ifBlank { targetType },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .widthIn(max = 120.dp)
                .padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

/** 节点详情弹窗:展示完整任务 / 结果 / 错误 / 耗时。 */
@Composable
private fun NodeDetailDialog(node: DelegationChainTracker.ChainNode, onDismiss: () -> Unit, onStopMember: (() -> Unit)?) {
    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.delegation_chain_title),
        confirmText = stringResource(if (onStopMember == null) R.string.common_confirm else R.string.delegation_stop_member),
        onConfirm = onStopMember ?: onDismiss,
        dismissText = if (onStopMember == null) null else stringResource(R.string.common_cancel),
        destructive = onStopMember != null,
        content = {
            // v1.0.7 修复崩溃:MuseDialog 的 content 区已自带 verticalScroll,嵌套会崩溃
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            ) {
                DetailRow(
                    label = stringResource(R.string.delegation_target_label),
                    value = node.targetName,
                )
                DetailRow(
                    label = stringResource(R.string.delegation_task_label),
                    value = node.task,
                )
                DetailRow(
                    label = stringResource(R.string.delegation_duration_label),
                    value = formatNodeDuration(node),
                )
                node.actualModel?.let { model ->
                    Text(
                        text = stringResource(R.string.delegation_reply_actual_model, model),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                node.resultPreview?.let { preview ->
                    DetailRow(
                        label = stringResource(R.string.delegation_result_label),
                        value = preview,
                    )
                }
                node.errorMessage?.let { err ->
                    DetailRow(
                        label = stringResource(R.string.delegation_error_label),
                        value = err,
                        isError = true,
                    )
                }
            }
        },
    )
}

/** 详情弹窗内的"标签:值"行。 */
@Composable
private fun DetailRow(label: String, value: String, isError: Boolean = false) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.Medium,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = if (isError) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurface
            },
        )
    }
}

/** 统计节点总数(含子节点)。 */
private fun countNodes(roots: List<DelegationChainTracker.ChainNode>): Int {
    return roots.sumOf { 1 + countNodes(it.subNodes) }
}

/**
 * 格式化节点耗时。
 * - RUNNING → "执行中..."
 * - 已完成 → "1.2s" / "2m 30s" / "150ms"
 *
 * 作为 @Composable 才能调用 [stringResource] 拉取"执行中..."文案。
 */
@Composable
private fun formatNodeDuration(node: DelegationChainTracker.ChainNode): String {
    val finished = node.finishedAt
    if (finished != null && node.status in setOf(DelegationNodeStatus.COMPLETED, DelegationNodeStatus.FAILED)) {
        val ms = (finished - node.startedAt).coerceAtLeast(0L)
        return when {
            ms < 1000 -> "${ms}ms"
            ms < 60_000 -> "${ms / 1000.0}s"
            else -> {
                val min = ms / 60_000
                val sec = (ms % 60_000) / 1000
                "${min}m ${sec}s"
            }
        }
    }
    return when (node.status) {
        DelegationNodeStatus.RUNNING -> stringResource(R.string.delegation_status_running)
        DelegationNodeStatus.AWAITING_APPROVAL -> stringResource(R.string.delegation_reply_awaiting)
        DelegationNodeStatus.PAUSED -> stringResource(R.string.delegation_status_paused)
        DelegationNodeStatus.COMPLETED -> stringResource(R.string.common_done)
        DelegationNodeStatus.FAILED -> stringResource(R.string.delegation_reply_failed)
        DelegationNodeStatus.TIMEOUT -> stringResource(R.string.delegation_reply_timed_out)
        DelegationNodeStatus.CANCELLED -> stringResource(R.string.delegation_reply_cancelled)
        DelegationNodeStatus.REJECTED -> stringResource(R.string.delegation_reply_rejected)
        DelegationNodeStatus.POLICY_BLOCKED -> stringResource(R.string.delegation_reply_blocked)
        DelegationNodeStatus.APPROVAL_FAILED -> stringResource(R.string.delegation_reply_approval_failed)
    }
}
