package io.zer0.muse.ui.assistant

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil.compose.AsyncImage
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.Result
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.assistant.AvatarDraft
import io.zer0.muse.data.assistant.AvatarPreparation
import io.zer0.muse.data.assistant.AvatarStorage
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.media.AssistantAvatar
import io.zer0.muse.ui.common.media.assistantAvatarImageRequest
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.theme.MuseAvatarSize
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

internal data class AvatarSelection(val assistantId: String, val original: String, val generation: Long)
internal data class AvatarPreview(val selection: AvatarSelection, val draft: AvatarDraft)

internal class AssistantAvatarEditorState : ViewModel() {
    private var picking by mutableStateOf<AvatarSelection?>(null)
    var preview by mutableStateOf<AvatarPreview?>(null)
        private set
    var removing by mutableStateOf<AvatarSelection?>(null)
        private set
    var preparing by mutableStateOf(false)
        private set
    var saving by mutableStateOf(false)
        private set
    var error by mutableStateOf<Int?>(null)
        private set

    val busy: Boolean get() = picking != null || preparing || saving

    fun beginPicker(assistant: AssistantEntity): Boolean {
        if (busy || preview != null || removing != null) return false
        error = null
        picking = selection(assistant)
        return true
    }

    fun pickFailed() {
        picking = null
        error = R.string.assistant_detail_no_image_app
    }

    fun picked(context: Context, uri: Uri?) {
        val selection = picking ?: return
        picking = null
        if (uri == null) return
        preparing = true
        val app = context.applicationContext
        viewModelScope.launch {
            var unclaimed: AvatarDraft? = null
            try {
                val result = resultOf {
                    withContext(Dispatchers.IO) {
                        AvatarStorage.prepare(app, uri).also { unclaimed = (it as? AvatarPreparation.Ready)?.draft }
                    }
                }
                when (result) {
                    is Result.Success -> when (val prepared = result.data) {
                        is AvatarPreparation.Ready -> {
                            preview = AvatarPreview(selection, prepared.draft)
                            unclaimed = null
                        }
                        AvatarPreparation.TooLarge -> error = R.string.assistant_avatar_too_large
                        AvatarPreparation.Unreadable -> error = R.string.assistant_avatar_unreadable
                    }
                    is Result.Error -> {
                        Logger.w("AssistantAvatar", "Could not prepare the selected image", result.throwable)
                        error = R.string.assistant_avatar_unreadable
                    }
                }
            } finally {
                unclaimed?.let { AvatarStorage.removeFile(it.file) }
                preparing = false
            }
        }
    }

    fun askRemove(assistant: AssistantEntity) {
        if (busy || preview != null || removing != null || assistant.avatarImageUrl.isBlank()) return
        error = null
        removing = selection(assistant)
    }

    fun dismiss() {
        if (saving) return
        preview?.draft?.let { AvatarStorage.removeFile(it.file) }
        preview = null
        removing = null
        error = null
    }

    fun confirm(context: Context, repo: AssistantRepository) {
        if (saving) return
        val draft = preview?.draft
        val change = preview?.selection ?: removing ?: return
        val app = context.applicationContext
        error = null
        saving = true
        viewModelScope.launch {
            try {
                val attempted = resultOf {
                    // Once confirmed, keep the published file and its database reference consistent through navigation.
                    withContext(NonCancellable + Dispatchers.IO) { publish(app, repo, change, draft) }
                }
                when (attempted) {
                    is Result.Success -> {
                        draft?.let { AvatarStorage.removeFile(it.file) }
                        preview = null
                        removing = null
                        if (!attempted.data) error = R.string.assistant_avatar_changed
                    }
                    is Result.Error -> {
                        Logger.w("AssistantAvatar", "Could not save the avatar selection", attempted.throwable)
                        error = R.string.assistant_detail_avatar_save_failed
                    }
                }
            } finally {
                if (!isActive) draft?.let { AvatarStorage.removeFile(it.file) }
                saving = false
            }
        }
    }

    private suspend fun publish(context: Context, repo: AssistantRepository, change: AvatarSelection, draft: AvatarDraft?): Boolean {
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != change.generation) return false
        val replacement = draft?.let { AvatarStorage.promote(context, it) }.orEmpty()
        var saved = false
        try {
            saved = repo.setAvatarIfCurrent(change.assistantId, change.original, replacement, change.generation)
        } finally {
            if (!saved) AvatarStorage.managedFile(context, replacement)?.let(AvatarStorage::removeFile)
        }
        if (saved) {
            resultOf { repo.discardUnreferencedAvatar(change.original) }.onError { _, failure ->
                Logger.w("AssistantAvatar", "The new avatar is saved but its predecessor could not be checked", failure)
            }
        }
        return saved
    }

    override fun onCleared() {
        if (!saving) preview?.draft?.let { AvatarStorage.removeFile(it.file) }
    }

    private fun selection(assistant: AssistantEntity) =
        AvatarSelection(assistant.id, assistant.avatarImageUrl, ProcessWriteGate.generation)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AssistantAvatarCard(
    assistant: AssistantEntity,
    state: AssistantAvatarEditorState,
    onPick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val image = assistant.avatarImageUrl.isNotBlank()
    CardGroup(modifier = modifier) {
        item(
            headlineContent = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md)) {
                    AssistantAvatar(assistant, avatarSize = MuseAvatarSize.detail)
                    Column {
                        Text(stringResource(R.string.assistant_detail_avatar))
                        val mode = when {
                            image -> R.string.assistant_detail_avatar_image_set
                            assistant.avatarEmoji.isNotBlank() -> R.string.assistant_detail_avatar_emoji
                            else -> R.string.assistant_detail_avatar_initial
                        }
                        Text(stringResource(mode), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            },
        )
        item(
            headlineContent = {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm), verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    MuseCapsuleButton(
                        text = stringResource(if (image) R.string.assistant_avatar_replace else R.string.assistant_avatar_choose),
                        onClick = onPick,
                        enabled = !state.busy,
                        loading = state.preparing,
                        variant = IosCapsuleButtonVariant.Secondary,
                        fillWidth = false,
                    )
                    if (image) {
                        MuseCapsuleButton(
                            text = stringResource(R.string.assistant_avatar_remove),
                            onClick = { state.askRemove(assistant) },
                            enabled = !state.busy,
                            variant = IosCapsuleButtonVariant.Text,
                            fillWidth = false,
                        )
                    }
                }
            },
            supportingContent = state.error?.let { resource ->
                { Text(avatarErrorText(resource), color = MaterialTheme.colorScheme.error) }
            },
        )
    }
}

@Composable
internal fun AssistantAvatarDialogs(state: AssistantAvatarEditorState) {
    val repo = koinInject<AssistantRepository>()
    val context = LocalContext.current
    state.preview?.let { selection ->
        val size = MuseAvatarSize.preview
        val pixels = with(LocalDensity.current) { size.roundToPx() }
        val file = selection.draft.file
        val request = remember(file, pixels) { assistantAvatarImageRequest(context, file.absolutePath, pixels) }
        var loaded by remember(file) { mutableStateOf(false) }
        var failed by remember(file) { mutableStateOf(false) }
        MuseDialog(
            title = stringResource(R.string.assistant_avatar_preview),
            onDismissRequest = { state.dismiss() },
            confirmText = stringResource(R.string.assistant_avatar_apply),
            confirmEnabled = loaded && !state.saving,
            onConfirm = { state.confirm(context, repo) },
            content = {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    AsyncImage(
                        model = request,
                        contentDescription = stringResource(R.string.assistant_avatar_preview),
                        modifier = Modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant),
                        contentScale = ContentScale.Crop,
                        onSuccess = {
                            failed = false
                            loaded = true
                        },
                        onError = {
                            loaded = false
                            failed = true
                        },
                    )
                    val error = state.error ?: R.string.assistant_avatar_unreadable.takeIf { failed }
                    if (error != null) Text(avatarErrorText(error), color = MaterialTheme.colorScheme.error)
                }
            },
        )
    }
    if (state.removing != null) {
        MuseDialog(
            title = stringResource(R.string.assistant_avatar_remove_title),
            onDismissRequest = { state.dismiss() },
            confirmText = stringResource(R.string.assistant_avatar_remove),
            confirmEnabled = !state.saving,
            onConfirm = { state.confirm(context, repo) },
            destructive = true,
            content = { Text(stringResource(state.error ?: R.string.assistant_avatar_remove_detail)) },
        )
    }
}

@Composable
private fun avatarErrorText(resource: Int): String = if (resource == R.string.assistant_avatar_too_large) {
    stringResource(resource, AvatarStorage.MAX_AVATAR_MIB)
} else {
    stringResource(resource)
}
