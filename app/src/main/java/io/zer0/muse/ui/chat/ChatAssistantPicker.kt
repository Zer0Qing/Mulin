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
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.AssistantAvatar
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
) {
    val action = rememberListAction()
    LaunchedEffect(originChanged, action.pending) {
        if (originChanged && !action.pending) onDismiss()
    }
    val close = { if (!action.pending) onDismiss() }
    val choices = assistants.filter { it.enabled }
    val unnamed = stringResource(R.string.chat_delegate_unnamed_assistant)
    MuseDialog(
        onDismissRequest = close,
        title = stringResource(R.string.chat_switch_assistant_title),
        dismissText = stringResource(R.string.common_close),
        content = {
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                ListActionFeedback(action, R.string.common_save_failed)
                if (choices.isEmpty()) {
                    Text(stringResource(R.string.chat_switch_assistant_empty))
                }
                choices.forEach { assistant ->
                    val isCurrent = assistant.id == currentId
                    MuseListItem(
                        leadingContent = { AssistantAvatar(assistant, avatarSize = MuseIconSizes.iconLarge) },
                        headlineContent = {
                            Text(
                                assistant.name.ifBlank { unnamed },
                                color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        supportingContent = if (assistant.summary.isBlank()) null else {
                            { Text(assistant.summary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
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
