package io.zer0.muse.ui.groupchat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.screen.DrawerFloatingCircleButton
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.titleSmallStrong

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GroupChatTitleBar(
    name: String,
    memberCount: Int?,
    onBack: () -> Unit,
    onShowMembers: () -> Unit,
    menuOpen: Boolean,
    onOpenMenu: () -> Unit,
    onStopReading: (() -> Unit)?,
    museClassic: Boolean = false,
    duration: String? = null,
    discussionMode: String? = null,
) {
    val memberLabel = memberCount?.let { stringResource(R.string.groupchat_members_title, it) }
    ConversationTitleBar(
        onBack = onBack,
        menuOpen = menuOpen,
        onOpenMenu = onOpenMenu,
        museClassic = museClassic,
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
        } else {
            null
        },
    ) {
        val mode = discussionMode?.let { stringResource(ui106GroupDiscussionMode(it)) }
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = MuseSpacing.sm, vertical = MuseSpacing.xs),
            horizontalAlignment = if (museClassic) Alignment.CenterHorizontally else Alignment.Start,
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
        ) {
            Text(
                text = name,
                style = MaterialTheme.typography.titleSmallStrong,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = if (museClassic) TextAlign.Center else TextAlign.Start,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(
                    MuseSpacing.sm,
                    if (museClassic) Alignment.CenterHorizontally else Alignment.Start,
                ),
            ) {
                listOfNotNull(memberLabel, mode, duration).forEach { detail ->
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
