package io.zer0.muse.ui.groupchat

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.ui.chat.ComposerTool
import io.zer0.muse.ui.chat.MuseToolSheet
import io.zer0.muse.ui.theme.MuseHaptics

@Composable
internal fun GroupChatComposerToolSheet(
    fileCount: Int,
    canEditMemberModels: Boolean,
    onPickMedia: () -> Unit,
    onPickGalleryImages: (List<Uri>) -> Unit,
    onCapturePhoto: () -> Unit,
    onPickDocument: () -> Unit,
    onPickKnowledge: () -> Unit,
    onPickPromptTemplate: () -> Unit,
    onExpandInput: () -> Unit,
    onEditMemberModels: () -> Unit,
    onOpenSkills: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    fun select(action: () -> Unit) {
        MuseHaptics.light(haptic)
        onDismiss()
        action()
    }
    val entries = buildList {
        if (canEditMemberModels) {
            add(ComposerTool.MODEL.entry(title = stringResource(R.string.settings141_chat_member_models)) { select(onEditMemberModels) })
        }
        add(ComposerTool.FULLSCREEN.entry { select(onExpandInput) })
        add(
            ComposerTool.ATTACHMENT.entry(
                title = stringResource(
                    R.string.groupchat_file_count_label,
                    stringResource(ComposerTool.ATTACHMENT.label),
                    fileCount,
                    GROUP_FILE_EXCERPT_LIMIT,
                ),
                enabled = fileCount < GROUP_FILE_EXCERPT_LIMIT,
            ) { select(onPickDocument) },
        )
        add(ComposerTool.KNOWLEDGE.entry { select(onPickKnowledge) })
        add(ComposerTool.PROMPT_TEMPLATES.entry { select(onPickPromptTemplate) })
        if (onOpenSkills != null) add(ComposerTool.SKILLS.entry { select(onOpenSkills) })
    }
    MuseToolSheet(
        hapticFeedback = haptic,
        onPickImage = {
            onDismiss()
            onPickMedia()
        },
        onPickGalleryImages = { uris ->
            onDismiss()
            onPickGalleryImages(uris)
        },
        onCapturePhoto = {
            onDismiss()
            onCapturePhoto()
        },
        entries = entries,
        onDismiss = onDismiss,
        featuredTitleRes = emptyList(),
        galleryActionLabel = stringResource(R.string.settings_common_add),
        captureWithoutPreview = true,
    )
}
