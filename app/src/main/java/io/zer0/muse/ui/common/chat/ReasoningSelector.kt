package io.zer0.muse.ui.common.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.ai.core.ReasoningControl
import io.zer0.ai.core.ReasoningLevel
import io.zer0.muse.R
import io.zer0.muse.data.ReasoningDecision
import io.zer0.muse.data.ReasoningSource
import io.zer0.muse.data.decodeReplyReasoningReceipt
import io.zer0.muse.ui.assistant.reasoningLevelLabelRes
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors

internal val LocalOpenThinkingSettings = staticCompositionLocalOf<(() -> Unit)?> { null }

internal val visibleReasoningLevels = listOf(
    ReasoningLevel.OFF,
    ReasoningLevel.LOW,
    ReasoningLevel.MEDIUM,
    ReasoningLevel.HIGH,
    ReasoningLevel.XHIGH,
)

@Composable
internal fun ReasoningSelector(decision: ReasoningDecision, onDismiss: () -> Unit, onSelect: (ReasoningLevel?) -> Unit) {
    val source = decision.selection.source
    val locked = source == ReasoningSource.GLOBAL
    val colors = MaterialTheme.colorScheme
    val reason = reasoningLimitMessage(decision)
    val effective = reasoningEffectiveLabel(decision)
    val requested = stringResource(reasoningLevelLabelRes(decision.selection.requested))
    val onOpenSettings = LocalOpenThinkingSettings.current
    val headerMeta = listOfNotNull(
        decision.model?.name?.takeIf(String::isNotBlank),
        stringResource(source.labelRes()),
    ).joinToString(" · ")
    MuseBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(MusePaddings.inputPadding),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            Text(
                stringResource(R.string.chat_deep_thinking_cd),
                style = MaterialTheme.typography.titleMedium,
            )
            if (headerMeta.isNotBlank()) {
                Text(
                    headerMeta,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
            if (reason != null) {
                val limitDetail = if (decision.control == ReasoningControl.UNAVAILABLE) {
                    reason
                } else {
                    "$requested → $effective · $reason"
                }
                Text(limitDetail, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
        }
        Column(Modifier.selectableGroup()) {
            val selected = decision.selection.requested.takeIf { source == ReasoningSource.CONVERSATION || locked }
            (listOf(null) + visibleReasoningLevels).forEach { level ->
                val label = if (level == null) {
                    stringResource(R.string.thinking_selector_follow_default)
                } else {
                    stringResource(reasoningLevelLabelRes(level))
                }
                ReasoningLevelRow(label, selected == level, enabled = !locked) {
                    onSelect(level)
                    onDismiss()
                }
            }
        }
        if (locked && onOpenSettings != null) {
            MuseTextAction(
                text = stringResource(R.string.thinking_selector_open_settings),
                onClick = {
                    onDismiss()
                    onOpenSettings()
                },
            )
        }
    }
}

@Composable
internal fun ReasoningLevelRow(label: String, selected: Boolean, enabled: Boolean = true, onSelect: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MuseIconSizes.touchTarget)
            .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
            .padding(horizontal = MusePaddings.inputPadding, vertical = MuseSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
    ) {
        Text(
            label,
            modifier = Modifier.weight(1f),
            color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (selected) {
            Icon(
                imageVector = MuseIcons.check,
                contentDescription = null,
                tint = MaterialTheme.accentColors.accent,
                modifier = Modifier.size(MuseIconSizes.iconSmall),
            )
        }
    }
}

@Composable
internal fun reasoningEffectiveLabel(decision: ReasoningDecision): String = when {
    decision.control == null -> stringResource(R.string.thinking_value_unknown)
    decision.control == ReasoningControl.UNAVAILABLE -> stringResource(R.string.thinking_value_unsupported)
    decision.control == ReasoningControl.SWITCH && decision.effective != ReasoningLevel.OFF ->
        stringResource(R.string.thinking_value_enabled)
    else -> stringResource(reasoningLevelLabelRes(decision.effective ?: ReasoningLevel.AUTO))
}

@Composable
private fun reasoningLimitMessage(decision: ReasoningDecision): String? = when {
    decision.control == ReasoningControl.UNAVAILABLE -> stringResource(R.string.thinking_limit_unsupported)
    decision.control == ReasoningControl.SWITCH -> stringResource(R.string.thinking_limit_switch)
    decision.effective != null && decision.effective != decision.selection.requested ->
        stringResource(R.string.thinking_limit_effort, stringResource(reasoningLevelLabelRes(decision.effective ?: ReasoningLevel.AUTO)))
    else -> null
}

private fun ReasoningSource.labelRes() = when (this) {
    ReasoningSource.GLOBAL -> R.string.thinking_source_global
    ReasoningSource.CONVERSATION -> R.string.thinking_source_conversation
    ReasoningSource.ASSISTANT -> R.string.thinking_source_assistant
    ReasoningSource.DEFAULT -> R.string.thinking_source_default
}

@Composable
internal fun replyReasoningMetadata(raw: String?, showModel: Boolean, modelLabel: String? = null, showReceipt: Boolean = false): String? {
    if (!showModel && !showReceipt) return null
    val receipt = remember(raw) { raw?.let(::decodeReplyReasoningReceipt) }
    val model = if (showModel) receipt?.request?.modelId ?: modelLabel?.takeIf(String::isNotBlank) else null
    val detail = if (showReceipt && receipt != null) {
        val parameters = receipt.request.reasoningParameters
        val values = parameters.values.distinct().joinToString(" / ")
        val sent = values.ifBlank { stringResource(R.string.thinking_value_not_sent) }
        val requested = stringResource(reasoningLevelLabelRes(receipt.selection.requested))
        val source = stringResource(receipt.selection.source.labelRes())
        stringResource(R.string.chat_reasoning_receipt_detail, sent, requested, source)
    } else {
        null
    }
    return listOfNotNull(model, detail).joinToString(" · ").takeIf(String::isNotBlank)
}
