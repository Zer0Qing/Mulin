package io.zer0.muse.ui.common.chat

import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.repeatOnLifecycle
import io.zer0.muse.R
import io.zer0.muse.transformer.InternalMarkupSanitizer
import io.zer0.muse.ui.common.animation.MuseInkGlyph
import io.zer0.muse.ui.common.animation.MuseThinkingGlyphSize
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors
import io.zer0.muse.ui.theme.readableTextColor
import io.zer0.muse.ui.theme.tiny
import kotlinx.coroutines.delay

@Composable
fun MuseThinkingPanel(
    reasoning: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    translucentBackground: Boolean,
    modifier: Modifier = Modifier,
    isThinkingActive: Boolean = false,
    reasoningStartedAtMs: Long? = null,
    reasoningDurationMs: Long? = null,
    processOpsCount: Int = 0,
    cacheKey: String? = null,
    expansion: ReplyProcessExpansion? = null,
    onExpansionChange: ((ReplyProcessExpansion) -> Unit)? = null,
) {
    val text = remember(reasoning) { InternalMarkupSanitizer.stripForDisplay(reasoning).trim() }
    if (text.isEmpty()) return
    val elapsed = rememberReplyElapsed(isThinkingActive, reasoningStartedAtMs, reasoningDurationMs)
    val entry = ReplyProcessEntry.Reasoning(ReplyReasoningSegment(cacheKey.orEmpty(), text, elapsed, isThinkingActive))
    ReplyProcessPanel(
        process = ReplyProcess(entries = listOf(entry)),
        expanded = expanded,
        onToggle = onToggle,
        translucentBackground = translucentBackground,
        modifier = modifier,
        extraCount = processOpsCount,
        expansion = expansion,
        onExpansionChange = onExpansionChange,
        stateKey = cacheKey,
    )
}

@Composable
internal fun rememberReplyElapsed(active: Boolean, elapsedOriginMs: Long?, frozenMs: Long?): Long? {
    var elapsed by remember(active, elapsedOriginMs) {
        mutableStateOf(measuredReplyElapsed(elapsedOriginMs, SystemClock.elapsedRealtime()))
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(active, elapsedOriginMs, lifecycle) {
        if (!active) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val current = measuredReplyElapsed(elapsedOriginMs, SystemClock.elapsedRealtime()) ?: break
                elapsed = current
                delay(1_000L - current % 1_000L)
            }
        }
    }
    return if (active && elapsedOriginMs != null) elapsed else frozenMs?.takeIf { it >= 0 }
}

@Composable
internal fun replyDurationLabel(ms: Long): String = if (ms < 1_000L) {
    stringResource(R.string.chat_reasoning_under_second)
} else {
    stringResource(R.string.chat_reasoning_elapsed, ms / 1_000L)
}

/**
 * 思考结束后允许选择正文，活动分段保留原地更新。
 */
@Composable
private fun ReplyReasoningBody(entry: ReplyProcessEntry, colors: MoodCardColors) {
    when (entry) {
        is ReplyProcessEntry.Reasoning -> {
            val segment = entry.segment
            SelectableMessageBody(enabled = !segment.active) {
                ReplyBackdropText(segment.text, MaterialTheme.typography.bodySmall, colors.foreground, colors.contentBackdrop, Modifier.testTag(ReplyProcessTags.REASONING_BODY))
            }
        }

        is ReplyProcessEntry.Operation -> Unit
    }
}

@Composable
private fun ProcessSummaryGlyph(active: Boolean, needsAttention: Boolean, colors: MoodCardColors) {
    val tint = when {
        active -> MaterialTheme.accentColors.accent
        needsAttention -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val inset = if (colors.contentBackdrop.isSpecified) {
        Modifier.background(colors.contentBackdrop, CircleShape).padding(MuseSpacing.xxs)
    } else {
        Modifier
    }
    // 只跟踪活动摘要。列表预留的离屏项和被裁掉的图标都不启动循环。
    val track = active && !MuseMotion.isReducedMotion() &&
        LocalLifecycleOwner.current.lifecycle.currentStateAsState().value.isAtLeast(Lifecycle.State.RESUMED)
    var visible by remember(track) { mutableStateOf(false) }
    val visibility = if (track) {
        Modifier.onGloballyPositioned { visible = !it.boundsInWindow().isEmpty }
    } else {
        Modifier
    }
    MuseInkGlyph(
        modifier = inset.size(MuseThinkingGlyphSize).testTag(ReplyProcessTags.GLYPH).then(visibility),
        color = readableTextColor(tint, colors.textSurface),
        animate = track && visible,
    )
}

@Composable
private fun ProcessPulseDot() {
    val color = MaterialTheme.accentColors.accent
    val dotSize = 7.dp
    if (!MuseMotion.isReducedMotion()) {
        val transition = rememberInfiniteTransition(label = "process-dot")
        val pulse by transition.animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = MuseAnimation.LOOP_NORMAL_MS),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "process-dot-alpha",
        )
        Box(
            modifier = Modifier
                .size(dotSize)
                .graphicsLayer { alpha = pulse }
                .background(color, CircleShape),
        )
    } else {
        Box(modifier = Modifier.size(dotSize).background(color, CircleShape))
    }
}

private fun replyOperationKindIcon(kind: ReplyOperationKind): ImageVector = when (kind) {
    ReplyOperationKind.READ -> MuseIcons.file
    ReplyOperationKind.WRITE -> MuseIcons.edit
    ReplyOperationKind.COMMAND, ReplyOperationKind.SUBMIT_COMMAND -> MuseIcons.terminal
    ReplyOperationKind.SEARCH -> MuseIcons.search
    ReplyOperationKind.WEB -> MuseIcons.globe
    ReplyOperationKind.IMAGE -> MuseIcons.image
    ReplyOperationKind.DELEGATE -> MuseIcons.atom
    ReplyOperationKind.OTHER -> MuseIcons.wrench
}

@Composable
internal fun ReplyProcessPanel(
    process: ReplyProcess,
    expanded: Boolean,
    onToggle: () -> Unit,
    translucentBackground: Boolean,
    modifier: Modifier = Modifier,
    extraCount: Int = 0,
    selfDescribingOperations: Set<String> = emptySet(),
    operationDetails: @Composable (ReplyOperation, ReplyOperationDisclosure) -> Boolean = { _, _ -> false },
    nativeDetails: @Composable () -> Unit = {},
    expansion: ReplyProcessExpansion? = null,
    onExpansionChange: ((ReplyProcessExpansion) -> Unit)? = null,
    stateKey: String? = null,
    defaultExpandedOperationIds: Set<String> = emptySet(),
) {
    if (process.entries.isEmpty()) return
    val internalExpansion = rememberReplyProcessExpansionState(if (expansion == null) stateKey else null)
    val currentExpansion = expansion ?: internalExpansion.expansion
    val updateExpansion: (ReplyProcessExpansion) -> Unit = onExpansionChange ?: internalExpansion::update

    val blocks = remember(process.entries) { groupReplyProcessEntries(process.entries) }
    val operations = process.operations
    val segments = remember(process.entries) {
        process.entries.mapNotNull { (it as? ReplyProcessEntry.Reasoning)?.segment }
    }
    val thinking = segments.any { it.active }
    val current = featuredReplyOperation(operations, thinking)
    val needsAttention = current?.status?.needsAttention == true
    val active = operations.any { it.status.isOpen } || thinking
    val roundElapsed = rememberReplyElapsed(process.roundActive, process.roundElapsedOriginMs, process.roundDurationMs)
    val summary = summarizeReplyProcess(process, extraCount = extraCount, roundElapsedMs = roundElapsed)
    val errorColor = MaterialTheme.colorScheme.error

    val thinkingCountLabel = if (summary.thinkingCount > 0) {
        stringResource(R.string.chat_process_summary_thinking, summary.thinkingCount)
    } else {
        null
    }
    val operationCountLabel = if (summary.operationCount > 0) {
        pluralStringResource(R.plurals.chat_process_ops, summary.operationCount, summary.operationCount)
    } else {
        null
    }
    val failedLabel = if (summary.failedCount > 0) {
        stringResource(R.string.chat_process_failed_items, summary.failedCount)
    } else {
        null
    }
    val countParts = listOfNotNull(thinkingCountLabel, operationCountLabel)
    val activeText = when {
        current == null -> stringResource(if (thinking) R.string.chat_thinking_active else R.string.ux91_traceui_thinking)
        current.status == ReplyOperationStatus.RUNNING -> stringResource(
            R.string.chat_process_active_step,
            stringResource(current.kind.activeLabel),
            activeOperationStepIndex(operations, current),
        )
        else -> stringResource(
            R.string.ux91_traceui_action_status,
            stringResource(current.kind.label),
            stringResource(current.status.label),
        )
    }
    val idleText: AnnotatedString = remember(countParts, failedLabel, errorColor) {
        buildAnnotatedString {
            val head = countParts.joinToString(" · ")
            if (head.isNotEmpty()) append(head)
            if (failedLabel != null) {
                if (head.isNotEmpty()) append(" · ")
                withStyle(SpanStyle(color = errorColor, fontWeight = FontWeight.SemiBold)) { append(failedLabel) }
            }
        }
    }
    val fallbackActionText = if (!active && idleText.isBlank() && current != null) {
        stringResource(
            R.string.ux91_traceui_action_status,
            stringResource(current.kind.label),
            stringResource(current.status.label),
        )
    } else {
        null
    }
    val headlineText: AnnotatedString = when {
        thinking && current == null && LocalChatThinkingInHeader.current -> idleText
        active -> AnnotatedString(activeText)
        fallbackActionText != null -> AnnotatedString(fallbackActionText)
        idleText.isBlank() -> AnnotatedString(stringResource(R.string.ux91_traceui_operation))
        else -> idleText
    }
    val durationLabel = summary.durationMs?.let { replyDurationLabel(it) }
    val disclosureState = stringResource(if (expanded) R.string.ux91_traceui_expanded else R.string.ux91_traceui_collapsed)
    val stateLabel = buildList {
        add(headlineText.text)
        if (failedLabel != null && !headlineText.text.contains(failedLabel)) add(failedLabel)
        add(disclosureState)
    }.joinToString(" · ")
    val headlineColor = if (active && current != null) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val metaColor = MaterialTheme.colorScheme.onSurfaceVariant

    ReplyDisclosureCard(
        translucentBackground = translucentBackground,
        modifier = modifier,
        style = ReplyDisclosureSurfaceStyle.GHOST,
    ) { colors ->
        Column(modifier = Modifier.fillMaxWidth()) {
            ReplyDisclosureSummaryHeader(
                summary = headlineText,
                expanded = expanded,
                actionLabel = stringResource(if (expanded) R.string.ux91_traceui_collapse else R.string.ux91_traceui_expand),
                onToggle = onToggle,
                leading = {
                    ProcessSummaryGlyph(
                        active = active || process.roundActive,
                        needsAttention = summary.failedCount > 0 || needsAttention,
                        colors = colors,
                    )
                },
                meta = durationLabel,
                stateLabel = stateLabel,
                primary = headlineColor,
                secondary = metaColor,
                contentBackdrop = colors.contentBackdrop,
                modifier = Modifier.testTag(ReplyProcessTags.HEADER),
            )
            AnimatedVisibility(expanded, enter = MuseMotion.expandFadeEnter(), exit = MuseMotion.expandFadeExit()) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    ReplyProcessTimeline(
                        blocks = blocks,
                        expansion = currentExpansion,
                        updateExpansion = updateExpansion,
                        selfDescribingOperations = selfDescribingOperations,
                        operationDetails = operationDetails,
                        defaultExpandedOperationIds = defaultExpandedOperationIds,
                        colors = colors,
                    )
                    if (process.toolSpanMs != null) {
                        ReplyBackdropText(
                            stringResource(R.string.ux91_traceui_tool_span, replyDurationLabel(process.toolSpanMs)),
                            MaterialTheme.typography.labelSmall,
                            MaterialTheme.colorScheme.onSurfaceVariant,
                            colors.contentBackdrop,
                            modifier = Modifier.padding(start = MuseSpacing.mdTight, top = MuseSpacing.xxs),
                        )
                    }
                    nativeDetails()
                }
            }
        }
    }
}

@Composable
private fun ReplyProcessTimeline(
    blocks: List<ReplyTimelineBlock>,
    expansion: ReplyProcessExpansion,
    updateExpansion: (ReplyProcessExpansion) -> Unit,
    selfDescribingOperations: Set<String>,
    operationDetails: @Composable (ReplyOperation, ReplyOperationDisclosure) -> Boolean,
    defaultExpandedOperationIds: Set<String>,
    colors: MoodCardColors,
) {
    val railColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = MuseAlpha.divider)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = MuseSpacing.xs, top = MuseSpacing.xxs, bottom = MuseSpacing.xs)
            .drawBehind {
                val stroke = MuseBorderWidth.medium.toPx()
                val x = stroke / 2f
                drawLine(color = railColor, start = Offset(x, 0f), end = Offset(x, size.height), strokeWidth = stroke)
            }
            .padding(start = MuseSpacing.mdTight, end = MuseSpacing.xxs)
            .testTag(ReplyProcessTags.TIMELINE),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
    ) {
        blocks.forEach { block ->
            when (block) {
                is ReplyTimelineBlock.ReasoningBlock -> key("reasoning-block", block.key) {
                    val segment = block.segment
                    val defaultExpanded = segment.active
                    val blockExpanded = expansion.isReasoningExpanded(segment.id, defaultExpanded)
                    ReasoningTimelineItem(
                        segment = segment,
                        expanded = blockExpanded,
                        onToggle = {
                            updateExpansion(expansion.setReasoningExpanded(segment.id, !blockExpanded, defaultExpanded))
                        },
                        colors = colors,
                    )
                }

                is ReplyTimelineBlock.OperationGroup -> key("operation-group", block.key) {
                    val readingStep = block.operations.any { it.id in expansion.expandedOperationIds }
                    val groupExpanded = expansion.isGroupExpanded(block.key, readingStep)
                    OperationGroupTimelineItem(
                        block = block,
                        expanded = groupExpanded,
                        onToggle = { updateExpansion(expansion.toggleGroup(block.key, readingStep)) },
                        expansion = expansion,
                        updateExpansion = updateExpansion,
                        selfDescribingOperations = selfDescribingOperations,
                        operationDetails = operationDetails,
                        defaultExpandedOperationIds = defaultExpandedOperationIds,
                        colors = colors,
                    )
                }

                is ReplyTimelineBlock.OperationRow -> key("operation-row", block.key) {
                    val operation = block.operation
                    val defaultExpanded = operation.id in defaultExpandedOperationIds
                    val rowExpanded = expansion.isOperationExpanded(operation.id, defaultExpanded)
                    OperationSlot(
                        operation = operation,
                        expanded = rowExpanded,
                        defaultExpanded = defaultExpanded,
                        expansion = expansion,
                        updateExpansion = updateExpansion,
                        operationDetails = operationDetails,
                        colors = colors,
                    )
                }
            }
        }
    }
}

@Composable
private fun ReasoningTimelineItem(
    segment: ReplyReasoningSegment,
    expanded: Boolean,
    onToggle: () -> Unit,
    colors: MoodCardColors,
) {
    val label = stringResource(
        if (segment.active && !LocalChatThinkingInHeader.current) R.string.chat_thinking_active else R.string.ux91_traceui_thinking,
    )
    val duration = segment.durationMs?.let { replyDurationLabel(it) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val accent = MaterialTheme.accentColors.accent
    val actionLabel = stringResource(if (expanded) R.string.action_collapse else R.string.common_expand)
    val expandedState = stringResource(if (expanded) R.string.ux91_traceui_expanded else R.string.ux91_traceui_collapsed)
    val stateLabel = stringResource(R.string.ux91_traceui_action_status, label, expandedState)
    val preview = remember(segment.text) { segment.text.lineSequence().firstOrNull()?.trim().orEmpty() }
    val chevronRotation by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        animationSpec = MuseMotion.tween(MuseAnimation.FAST_NORMAL_MS),
        label = "process-thought-chevron",
    )
    Column(
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = MuseIconSizes.touchTarget)
                .clip(MuseShapes.small)
                .clickable(role = Role.Button, onClickLabel = actionLabel, onClick = onToggle)
                .semantics { stateDescription = stateLabel }
                .testTag(ReplyProcessTags.reasoning(segment.id)),
            contentAlignment = Alignment.CenterStart,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = MuseIconSizes.controlTouch)
                    .padding(horizontal = MuseSpacing.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.smTight),
            ) {
                Icon(
                    imageVector = MuseIcons.chevronRight,
                    contentDescription = null,
                    modifier = Modifier
                        .size(MuseIconSizes.iconTiny)
                        .rotate(chevronRotation),
                    tint = muted,
                )
                if (segment.active) ProcessPulseDot()
                ReplyBackdropText(
                    text = label,
                    style = MaterialTheme.typography.labelMedium.copy(fontStyle = FontStyle.Italic),
                    color = if (segment.active) accent else muted,
                    backdrop = colors.contentBackdrop,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = if (expanded || preview.isBlank()) Modifier.weight(1f, fill = false) else Modifier,
                )
                if (!expanded && preview.isNotBlank()) {
                    Text(
                        text = preview,
                        style = MaterialTheme.typography.labelSmall,
                        color = muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (duration != null) {
                    Text(
                        text = duration,
                        style = MaterialTheme.typography.labelSmall,
                        color = muted,
                        maxLines = 1,
                    )
                }
            }
        }
        AnimatedVisibility(expanded, enter = MuseMotion.expandFadeEnter(), exit = MuseMotion.expandFadeExit()) {
            val bodyLine = MaterialTheme.colorScheme.outlineVariant.copy(alpha = MuseAlpha.divider)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = MuseSpacing.sm, end = MuseSpacing.xs, bottom = MuseSpacing.sm)
                    .drawBehind {
                        val stroke = MuseBorderWidth.thick.toPx()
                        val x = stroke / 2f
                        drawLine(color = bodyLine, start = Offset(x, 0f), end = Offset(x, size.height), strokeWidth = stroke)
                    }
                    .padding(start = MuseSpacing.mdTight, top = MuseSpacing.xs, bottom = MuseSpacing.xs),
            ) {
                ReplyReasoningBody(ReplyProcessEntry.Reasoning(segment), colors)
            }
        }
    }
}

@Composable
private fun OperationGroupTimelineItem(
    block: ReplyTimelineBlock.OperationGroup,
    expanded: Boolean,
    onToggle: () -> Unit,
    expansion: ReplyProcessExpansion,
    updateExpansion: (ReplyProcessExpansion) -> Unit,
    selfDescribingOperations: Set<String>,
    operationDetails: @Composable (ReplyOperation, ReplyOperationDisclosure) -> Boolean,
    defaultExpandedOperationIds: Set<String>,
    colors: MoodCardColors,
) {
    val label = stringResource(block.kind.label)
    val countLabel = stringResource(R.string.chat_process_group_count, block.operations.size)
    val duration = operationGroupDurationMs(block.operations)?.let { replyDurationLabel(it) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val actionLabel = stringResource(if (expanded) R.string.action_collapse else R.string.common_expand)
    val expandedState = stringResource(if (expanded) R.string.ux91_traceui_expanded else R.string.ux91_traceui_collapsed)
    val stateLabel = listOf(label, countLabel, expandedState).joinToString(" · ")
    val chevronRotation by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        animationSpec = MuseMotion.tween(MuseAnimation.FAST_NORMAL_MS),
        label = "process-group-chevron",
    )
    Column(
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = MuseIconSizes.touchTarget)
                .clip(MuseShapes.small)
                .clickable(role = Role.Button, onClickLabel = actionLabel, onClick = onToggle)
                .semantics { stateDescription = stateLabel }
                .testTag(ReplyProcessTags.group(block.key)),
            contentAlignment = Alignment.CenterStart,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = MuseIconSizes.controlTouch)
                    .padding(horizontal = MuseSpacing.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.smTight),
            ) {
                Icon(
                    imageVector = MuseIcons.chevronRight,
                    contentDescription = null,
                    modifier = Modifier
                        .size(MuseIconSizes.iconTiny)
                        .rotate(chevronRotation),
                    tint = muted,
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = countLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = muted,
                    maxLines = 1,
                    modifier = Modifier
                        .background(MaterialTheme.colorScheme.surfaceVariant, MuseShapes.tiny)
                        .padding(horizontal = MuseSpacing.smTight, vertical = MuseSpacing.xxs),
                )
                Spacer(Modifier.weight(1f))
                if (duration != null) {
                    Text(
                        text = duration,
                        style = MaterialTheme.typography.labelSmall,
                        color = muted,
                        maxLines = 1,
                    )
                }
            }
        }
        AnimatedVisibility(expanded, enter = MuseMotion.expandFadeEnter(), exit = MuseMotion.expandFadeExit()) {
            val childLine = MaterialTheme.colorScheme.outlineVariant.copy(alpha = MuseAlpha.divider)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = MuseSpacing.mdTight, end = MuseSpacing.xxs, bottom = MuseSpacing.xxs)
                    .drawBehind {
                        val stroke = MuseBorderWidth.hairline.toPx()
                        val x = stroke / 2f
                        drawLine(color = childLine, start = Offset(x, 0f), end = Offset(x, size.height), strokeWidth = stroke)
                    }
                    .padding(start = MuseSpacing.smTight),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
            ) {
                block.operations.forEach { operation ->
                    key("group-item", operation.id) {
                        val defaultExpanded = operation.id in defaultExpandedOperationIds
                        val opExpanded = expansion.isOperationExpanded(operation.id, defaultExpanded)
                        OperationSlot(
                            operation = operation,
                            expanded = opExpanded,
                            defaultExpanded = defaultExpanded,
                            expansion = expansion,
                            updateExpansion = updateExpansion,
                            operationDetails = operationDetails,
                            colors = colors,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OperationSlot(
    operation: ReplyOperation,
    expanded: Boolean,
    defaultExpanded: Boolean,
    expansion: ReplyProcessExpansion,
    updateExpansion: (ReplyProcessExpansion) -> Unit,
    operationDetails: @Composable (ReplyOperation, ReplyOperationDisclosure) -> Boolean,
    colors: MoodCardColors,
) {
    val disclosure = ReplyOperationDisclosure(
        expanded = expanded,
        onExpandedChange = { next -> updateExpansion(expansion.setOperationExpanded(operation.id, next, defaultExpanded)) },
    )
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(ReplyProcessTags.operation(operation.id)),
    ) {
        val rendered = operationDetails(operation, disclosure)
        if (!rendered) {
            BuiltinOperationRow(operation = operation, colors = colors)
        }
    }
}

@Composable
private fun BuiltinOperationRow(operation: ReplyOperation, colors: MoodCardColors) {
    val failed = operation.status.needsAttention || operation.status.countsAsFailed
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val errorColor = MaterialTheme.colorScheme.error
    val label = stringResource(operation.kind.label)
    val status = stringResource(operation.status.label)
    val duration = operation.durationMs?.let { replyDurationLabel(it) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MuseIconSizes.controlTouch)
            .padding(horizontal = MuseSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.smTight),
    ) {
        Icon(
            imageVector = replyOperationKindIcon(operation.kind),
            contentDescription = null,
            modifier = Modifier.size(MuseIconSizes.iconTiny),
            tint = if (failed) errorColor else muted,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (failed) errorColor else colors.foreground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.weight(1f))
        if (duration != null) {
            Text(text = duration, style = MaterialTheme.typography.labelSmall, color = muted, maxLines = 1)
        }
        Text(
            text = status,
            style = MaterialTheme.typography.labelSmall,
            color = if (failed) errorColor else MaterialTheme.accentColors.accent,
            maxLines = 1,
        )
    }
}
