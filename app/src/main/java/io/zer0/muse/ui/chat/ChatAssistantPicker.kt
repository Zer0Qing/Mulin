package io.zer0.muse.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.AssistantAvatar
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings

internal data class AssistantSwitchOrigin(val sessionId: String, val isAgentMode: Boolean, val generation: Long)

@Composable
internal fun ChatAssistantPicker(
    assistants: List<AssistantEntity>,
    currentId: String?,
    originChanged: Boolean,
    onDismiss: () -> Unit,
    onPick: suspend (AssistantEntity) -> Boolean,
    title: String = stringResource(R.string.chat_switch_assistant_title),
    emptyText: String = stringResource(R.string.chat_switch_assistant_empty),
    showFailure: Boolean = true,
) {
    val action = rememberListAction()
    LaunchedEffect(originChanged, action.pending) {
        if (originChanged && !action.pending) onDismiss()
    }
    val close = { if (!action.pending) onDismiss() }
    val choices = assistants.filter { it.enabled }
    val unnamed = stringResource(R.string.chat_delegate_unnamed_assistant)
    val identities = remember(choices, unnamed) { assistantChoiceIdentities(choices, unnamed) }
    MuseDialog(
        onDismissRequest = close,
        title = title,
        dismissText = stringResource(R.string.common_close),
        content = {
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                if (showFailure) {
                    ListActionFeedback(action, R.string.common_save_failed)
                } else if (action.pending) {
                    MuseSpinner()
                }
                if (choices.isEmpty()) {
                    Text(emptyText)
                }
                choices.forEach { assistant ->
                    val isCurrent = assistant.id == currentId
                    val identity = identities[assistant.id]
                    MuseListItem(
                        leadingContent = {
                            AssistantAvatar(
                                assistant,
                                modifier = if (identity == null) Modifier else Modifier.clearAndSetSemantics {},
                                avatarSize = MuseIconSizes.iconLarge,
                            )
                        },
                        headlineContent = {
                            Text(
                                assistant.name.ifBlank { unnamed },
                                maxLines = if (identity != null) 2 else Int.MAX_VALUE,
                                overflow = if (identity != null) TextOverflow.Ellipsis else TextOverflow.Clip,
                                color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            )
                        },
                        supportingContent = when {
                            identity != null -> { { Text(identity.label(), maxLines = 1, softWrap = false) } }
                            assistant.summary.isNotBlank() -> {
                                { Text(assistant.summary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            }
                            else -> null
                        },
                        trailingContent = if (isCurrent) {
                            { Icon(MuseIcons.check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                        } else {
                            null
                        },
                        modifier = Modifier.selectable(
                            selected = isCurrent,
                            enabled = !action.pending && !originChanged,
                            role = Role.RadioButton,
                            onClick = {
                                if (isCurrent) close() else action.submit(onDismiss) { onPick(assistant) }
                            },
                        ),
                    )
                }
            }
        },
    )
}
