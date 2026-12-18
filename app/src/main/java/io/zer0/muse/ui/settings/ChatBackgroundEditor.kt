package io.zer0.muse.ui.settings

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.ChatBackgroundSelection
import io.zer0.muse.data.ChatBackgroundTarget
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.util.launchSafely
import kotlinx.coroutines.launch

internal class ChatBackgroundEditorState : ViewModel() {
    private var pending by mutableStateOf<ChatBackgroundSelection?>(null)
    private var saving by mutableStateOf<ChatBackgroundTarget?>(null)
    val busy get() = pending != null || saving != null
    fun isSaving(target: ChatBackgroundTarget) = saving == target

    fun choose(target: ChatBackgroundTarget, previous: String?, launch: () -> Boolean) {
        if (busy) return
        pending = ChatBackgroundSelection(target, previous, ProcessWriteGate.generation)
        if (!launch()) pending = null
    }

    fun picked(context: Context, settings: SettingsRepository, uri: Uri?) {
        val selection = pending ?: return
        pending = null
        if (uri != null) update(context, settings, selection, uri)
    }

    fun clear(context: Context, settings: SettingsRepository, target: ChatBackgroundTarget, previous: String?) {
        if (busy || previous.isNullOrBlank()) return
        update(context, settings, ChatBackgroundSelection(target, previous, ProcessWriteGate.generation), null)
    }

    private fun update(context: Context, settings: SettingsRepository, selection: ChatBackgroundSelection, image: Uri?) {
        val app = context.applicationContext
        saving = selection.target
        viewModelScope.launch {
            try {
                val result = ChatBackgroundStore.update(app, settings, selection, image)
                val message = when (result) {
                    ChatBackgroundResult.SAVED -> when {
                        selection.target is ChatBackgroundTarget.Conversation && image == null -> R.string.chat_background_cleared
                        selection.target is ChatBackgroundTarget.Conversation -> R.string.chat_background_saved
                        image == null -> R.string.chat_background_removed
                        else -> R.string.settings_chat_background_saved
                    }
                    ChatBackgroundResult.STALE -> R.string.chat_background_changed
                    ChatBackgroundResult.UNREADABLE -> R.string.settings_chat_background_failed
                    ChatBackgroundResult.TOO_LARGE -> R.string.chat_background_image_limit
                    ChatBackgroundResult.FAILED -> R.string.chat_background_save_failed
                }
                val text = if (result == ChatBackgroundResult.TOO_LARGE) {
                    app.getString(message, ChatBackgroundStore.MAX_IMAGE_MIB)
                } else {
                    app.getString(message)
                }
                MuseToast.show(text)
            } finally {
                saving = null
            }
        }
    }
}

internal class ChatBackgroundEditor(
    private val state: ChatBackgroundEditorState,
    private val context: Context,
    private val settings: SettingsRepository,
    private val launch: () -> Boolean,
) {
    val busy get() = state.busy
    fun isSaving(target: ChatBackgroundTarget) = state.isSaving(target)
    fun choose(target: ChatBackgroundTarget, previous: String?) = state.choose(target, previous, launch)
    fun clear(target: ChatBackgroundTarget, previous: String?) = state.clear(context, settings, target, previous)
}

@Composable
internal fun rememberChatBackgroundEditor(settings: SettingsRepository, key: String): ChatBackgroundEditor {
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val state = viewModel<ChatBackgroundEditorState>(key = "chat-background:$key")
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        state.picked(context, settings, uri)
    }
    return ChatBackgroundEditor(state, context, settings) {
        picker.launchSafely("image/*", context, localizedResources.getString(R.string.assistant_detail_no_image_app))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChatBackgroundButtons(editor: ChatBackgroundEditor, target: ChatBackgroundTarget, previous: String?) {
    val hasImage = !previous.isNullOrBlank()
    FlowRow(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
        MuseCapsuleButton(
            text = stringResource(if (hasImage) R.string.chat_background_replace_image else R.string.chat_background_choose_image),
            onClick = { editor.choose(target, previous) },
            enabled = !editor.busy,
            loading = editor.isSaving(target),
            fillWidth = false,
            variant = IosCapsuleButtonVariant.Secondary,
        )
        if (hasImage) {
            MuseCapsuleButton(
                text = stringResource(R.string.chat_background_remove_image),
                onClick = { editor.clear(target, previous) },
                enabled = !editor.busy,
                fillWidth = false,
                variant = IosCapsuleButtonVariant.Text,
            )
        }
    }
}
