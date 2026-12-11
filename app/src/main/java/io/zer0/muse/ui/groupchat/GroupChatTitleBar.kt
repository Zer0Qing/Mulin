package io.zer0.muse.ui.groupchat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.ui.chat.ConversationTitleBar
import io.zer0.muse.ui.chat.ConversationTitleText
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.screen.DrawerFloatingCircleButton

@Composable
internal fun GroupChatTitleBar(
    name: String,
    memberCount: Int?,
    onBack: () -> Unit,
    onShowMembers: () -> Unit,
    menuOpen: Boolean,
    onOpenMenu: () -> Unit,
    onStopReading: (() -> Unit)?,
) {
    ConversationTitleBar(
        onBack = onBack,
        menuOpen = menuOpen,
        onOpenMenu = onOpenMenu,
        titleModifier = if (memberCount != null) {
            Modifier.clickable(
                role = Role.Button,
                onClickLabel = stringResource(R.string.groupchat_tool_members),
                onClick = onShowMembers,
            )
        } else {
            Modifier
        },
        trailingAction = if (onStopReading != null) {
            {
                DrawerFloatingCircleButton(
                    icon = MuseIcons.stop,
                    contentDescription = stringResource(R.string.chat_tts_stop),
                    onClick = onStopReading,
                )
            }
        } else null,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            ConversationTitleText(name)
            if (memberCount != null) {
                Text(
                    text = stringResource(R.string.groupchat_members_title, memberCount),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    textAlign = TextAlign.Center,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
