package io.zer0.muse.ui.common.chat

import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.transformer.InternalMarkupSanitizer
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors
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
    )
}

@Composable
internal fun rememberReplyElapsed(active: Boolean, elapsedOriginMs: Long?, frozenMs: Long?): Long? {
    var elapsed by remember(active, elapsedOriginMs) {
        mutableStateOf(measuredReplyElapsed(elapsedOriginMs, SystemClock.elapsedRealtime()))
    }
    LaunchedEffect(active, elapsedOriginMs) {
        if (!active) return@LaunchedEffect
        while (true) {
            val current = measuredReplyElapsed(elapsedOriginMs, SystemClock.elapsedRealtime()) ?: break
            elapsed = current
            delay(1_000L - current % 1_000L)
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

@Composable
internal fun ReplyProcessPanel(
    process: ReplyProcess,
    expanded: Boolean,
    onToggle: () -> Unit,
    translucentBackground: Boolean,
    modifier: Modifier = Modifier,
    extraCount: Int = 0,
    selfDescribingOperations: Set<String> = emptySet(),
    operationDetails: @Composable (ReplyOperation) -> Unit = {},
    nativeDetails: @Composable () -> Unit = {},
) {
    if (process.entries.isEmpty()) return
    val operations = process.operations
    val segments = process.entries.mapNotNull { (it as? ReplyProcessEntry.Reasoning)?.segment }
    val thinking = segments.any { it.active }
    val current = featuredReplyOperation(operations, thinking)
    val needsAttention = current?.status?.needsAttention == true
    val active = operations.any { it.status.isOpen } || thinking
    val title = when {
        current == null -> stringResource(if (thinking) R.string.chat_thinking_active else R.string.ux91_traceui_thinking)
        current.status == ReplyOperationStatus.RUNNING -> stringResource(current.kind.activeLabel)
        else -> stringResource(
            R.string.ux91_traceui_action_status,
            stringResource(current.kind.label),
            stringResource(current.status.label),
        )
    }
    val operationCount = operations.count { it.countable } + extraCount
    val failedCount = operations.count { it.status == ReplyOperationStatus.FAILED || it.status == ReplyOperationStatus.TIMED_OUT }
    val summaryItems = buildList {
        if (segments.size > 1) add(stringResource(R.string.chat_process_thinking_count, segments.size))
        if (operationCount > 0) add(pluralStringResource(R.plurals.chat_process_ops, operationCount, operationCount))
        if (failedCount > 0) add(stringResource(R.string.chat_process_failed_count, failedCount))
    }
    val roundElapsed = rememberReplyElapsed(process.roundActive, process.roundElapsedOriginMs, process.roundDurationMs)
    val timing = buildList {
        if (segments.isNotEmpty() && segments.all { it.durationMs != null }) {
            val label = replyDurationLabel(segments.sumOf { it.durationMs ?: 0L })
            add(if (current == null) label else stringResource(R.string.ux91_traceui_thinking_time, label))
        }
        if (operations.isNotEmpty() && roundElapsed != null) {
            val label = if (process.roundActive) R.string.ux91_traceui_round_live else R.string.ux91_traceui_round_total
            add(stringResource(label, replyDurationLabel(roundElapsed)))
        } else if (operations.isNotEmpty() && !process.roundActive) {
            add(stringResource(R.string.ux91_traceui_time_unknown))
        }
    }
    val disclosureState = stringResource(
        if (expanded) R.string.ux91_traceui_expanded else R.string.ux91_traceui_collapsed,
    )
    ReplyDisclosureCard(translucentBackground = translucentBackground, modifier = modifier) { colors ->
        Column(modifier = Modifier.fillMaxWidth()) {
            ReplyDisclosureHeader(
                title = title,
                summary = (summaryItems + timing).takeIf { it.isNotEmpty() }?.joinToString(" · "),
                stateLabel = if (active || process.roundActive) {
                    (summaryItems + disclosureState).joinToString(" · ")
                } else (summaryItems + timing + disclosureState).joinToString(" · "),
                leadingIcon = { iconModifier, tint ->
                    Icon(
                        imageVector = when {
                            needsAttention -> MuseIcons.alertTriangle
                            current != null -> MuseIcons.bolt
                            else -> MuseIcons.atom
                        },
                        contentDescription = null,
                        modifier = iconModifier,
                        tint = when {
                            needsAttention -> MaterialTheme.colorScheme.error
                            active -> MaterialTheme.accentColors.accent
                            else -> tint
                        },
                    )
                },
                expanded = expanded,
                actionLabel = stringResource(if (expanded) R.string.ux91_traceui_collapse else R.string.ux91_traceui_expand),
                onToggle = onToggle,
                foreground = colors.foreground,
                contentBackdrop = colors.contentBackdrop,
                stackSummary = true,
            )
            AnimatedVisibility(expanded, enter = MuseMotion.expandFadeEnter(), exit = MuseMotion.expandFadeExit()) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(MusePaddings.inputPadding),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    process.entries.forEach { entry ->
                        when (entry) {
                            is ReplyProcessEntry.Reasoning -> key("reasoning", entry.segment.id) {
                                val segment = entry.segment
                                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                                    if (process.entries.size > 1) {
                                        val label = stringResource(
                                            if (segment.active) R.string.chat_thinking_active else R.string.ux91_traceui_thinking,
                                        )
                                        ReplyBackdropText(label, MaterialTheme.typography.labelMedium, colors.foreground, colors.contentBackdrop)
                                    }
                                    DisableSelection {
                                        ReplyBackdropText(segment.text, MaterialTheme.typography.bodySmall, colors.foreground, colors.contentBackdrop)
                                    }
                                }
                            }
                            is ReplyProcessEntry.Operation -> key("tool", entry.operation.id) {
                                val operation = entry.operation
                                if (operation.id in selfDescribingOperations) {
                                    operationDetails(operation)
                                } else {
                                    val label = stringResource(
                                        R.string.ux91_traceui_action_status,
                                        stringResource(operation.kind.label),
                                        stringResource(operation.status.label),
                                    )
                                    val footer = buildList {
                                        operation.durationMs?.let { add(replyDurationLabel(it)) }
                                        if (operation.attempts > 1) add(stringResource(R.string.ux91_traceui_attempts, operation.attempts))
                                    }
                                    Column {
                                        ReplyBackdropText(label, MaterialTheme.typography.labelMedium, colors.foreground, colors.contentBackdrop)
                                        if (footer.isNotEmpty()) {
                                            ReplyBackdropText(footer.joinToString(" · "), MaterialTheme.typography.bodySmall, colors.foreground, colors.contentBackdrop)
                                        }
                                        operationDetails(operation)
                                    }
                                }
                            }
                        }
                    }
                    process.toolSpanMs?.let {
                        ReplyBackdropText(
                            stringResource(R.string.ux91_traceui_tool_span, replyDurationLabel(it)),
                            MaterialTheme.typography.bodySmall,
                            colors.foreground,
                            colors.contentBackdrop,
                        )
                    }
                    nativeDetails()
                }
            }
        }
    }
}
