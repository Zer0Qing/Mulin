package io.zer0.muse.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.chat.ConversationTree
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors
import kotlin.uuid.Uuid

internal data class ChatReplyVersions(
    val question: UIMessage?,
    val replies: List<UIMessage>,
    val selectedId: Uuid,
)

internal fun ConversationTree.replyVersionsFor(anchorId: Uuid): ChatReplyVersions? {
    fun ConversationTree.AssistantNode.belongsToAnchor() =
        variants.any { it.id == anchorId && it.role == MessageRole.ASSISTANT && it.toolCallInfo == null && it.callReceipt == null }

    fun ConversationTree.AssistantNode.comparison(question: UIMessage?): ChatReplyVersions? {
        val current = currentVariant ?: return null
        val replies = variants.filter { it.role == MessageRole.ASSISTANT && it.toolCallInfo == null && it.callReceipt == null }
        if (replies.size < 2 || current.id != anchorId) return null
        return ChatReplyVersions(question, replies, current.id)
    }

    standaloneAssistantNodes.firstOrNull { it.belongsToAnchor() }?.let { return it.comparison(null) }
    for (user in userNodes) {
        val variant = user.currentVariant ?: continue
        val replyGroup = variant.assistantNodes.firstOrNull { it.belongsToAnchor() } ?: continue
        return replyGroup.comparison(variant.message)
    }
    return null
}

@Composable
internal fun ChatReplyVersionsSheet(
    comparison: ChatReplyVersions,
    canSwitch: Boolean,
    switching: Boolean,
    switchFailed: Boolean,
    onDismiss: () -> Unit,
    onSelect: (Uuid) -> Unit,
) {
    val title = stringResource(R.string.ui107_chat_reply_versions)
    MuseBottomSheet(
        onDismissRequest = onDismiss,
        paneTitle = title,
        canRequestDismiss = { !switching },
        scrollContent = false,
        headerContent = {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(bottom = MuseSpacing.sm),
            )
            if (switchFailed) {
                Text(
                    text = stringResource(R.string.ui107_chat_version_switch_failed),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        },
    ) {
        LazyColumn(modifier = Modifier.fillMaxWidth().selectableGroup()) {
            comparison.question?.let { question ->
                item {
                    Text(
                        text = replyBody(question),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth().padding(bottom = MuseSpacing.sm),
                    )
                }
            }
            itemsIndexed(comparison.replies, key = { _, reply -> reply.id.toString() }) { index, reply ->
                MuseDivider(startIndent = Dp.Hairline)
                val selected = reply.id == comparison.selectedId
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .heightIn(min = MuseIconSizes.touchTarget)
                        .selectable(
                            selected = selected,
                            enabled = canSwitch && !switching,
                            role = Role.RadioButton,
                            onClick = { if (selected) onDismiss() else onSelect(reply.id) },
                        )
                        .padding(vertical = MuseSpacing.md),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    ) {
                        Text(
                            text = stringResource(R.string.ui107_chat_version_number, index + 1),
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (selected) {
                            Text(
                                text = stringResource(R.string.ui107_chat_current_version),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.accentColors.accent,
                            )
                        }
                    }
                    Text(
                        text = replyBody(reply).ifBlank { stringResource(R.string.ui107_chat_no_message_text) },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}
