package io.zer0.muse.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseAnchoredMenu
import io.zer0.muse.ui.common.form.MuseIconContainer
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.launch

internal data class ComposerDraftActions(
    val store: () -> Unit,
    val prepareSplit: () -> ChatDraftSplitPreview?,
    val saveSplit: suspend (ChatDraftSplitPreview) -> Boolean,
)

@Composable
internal fun DraftComposerActions(actions: ComposerDraftActions, sessionId: String?, canSplit: Boolean, saving: Boolean) {
    var menu by remember(sessionId) { mutableStateOf(false) }
    var preview by remember(sessionId) { mutableStateOf<ChatDraftSplitPreview?>(null) }
    var confirming by remember(sessionId) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Box {
        MuseTactileButton(
            icon = MuseIcons.stack,
            contentDescription = stringResource(R.string.chat_draft_actions),
            container = MuseIconContainer.Neutral,
            iconSize = MuseIconSizes.iconSmall,
            enabled = !saving,
            onClick = { menu = true },
        )
        MuseAnchoredMenu(expanded = menu && !saving, onDismissRequest = { menu = false }, alignEnd = true) {
            MuseListItem(
                headlineContent = { Text(stringResource(R.string.chat_draft_store)) },
                onClick = {
                    menu = false
                    actions.store()
                },
            )
            if (canSplit) {
                MuseListItem(
                    headlineContent = { Text(stringResource(R.string.chat_draft_split_title)) },
                    onClick = {
                        menu = false
                        preview = actions.prepareSplit()
                    },
                )
            }
        }
    }
    preview?.let { split ->
        MuseDialog(
            title = stringResource(R.string.chat_draft_split_title),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                    split.bubbles.forEachIndexed { index, text ->
                        val first = index == 0
                        DraftPreviewBubble(
                            text = text,
                            quote = (split.composer.replyQuoteOverride ?: split.composer.replyingTo?.content).takeIf { first },
                            imageCount = if (first) split.composer.images.size else 0,
                            documentNames = if (first) split.composer.documents.map(PendingDocument::name) else emptyList(),
                        )
                    }
                }
            },
            confirmText = stringResource(R.string.chat_draft_store),
            confirmEnabled = !saving && !confirming,
            onConfirm = {
                confirming = true
                scope.launch {
                    try {
                        if (actions.saveSplit(split)) preview = null
                    } finally {
                        confirming = false
                    }
                }
            },
            onDismissRequest = { if (!confirming) preview = null },
        )
    }
}
