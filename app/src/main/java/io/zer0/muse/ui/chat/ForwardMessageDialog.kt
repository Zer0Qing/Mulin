package io.zer0.muse.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.data.session.FolderEntity
import io.zer0.muse.data.session.ForwardMessageResult
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.canReceiveForwardedText
import io.zer0.muse.data.session.displaySessionTitle
import io.zer0.muse.data.session.folderDisplayPath
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.theme.MuseDialogSizes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.uuid.Uuid

internal data class ForwardMessageDraft(
    val sourceSessionId: String,
    val sourceMessageId: Uuid,
    val text: String,
    val switchToken: Int,
    val generation: Long,
    private val operationId: Uuid = Uuid.random(),
) {
    fun idForTarget(targetSessionId: String): Uuid =
        Uuid.parse(UUID.nameUUIDFromBytes("$operationId/$targetSessionId".encodeToByteArray()).toString())
}

private data class ForwardDestination(val id: String, val title: String, val folderPath: String?)

@Composable
internal fun ForwardMessageDialog(
    draft: ForwardMessageDraft,
    sessions: List<SessionEntity>,
    folders: List<FolderEntity>,
    onDismiss: () -> Unit,
    onForward: suspend (String) -> ForwardMessageResult,
) {
    if (draft.text.isBlank()) {
        MuseDialog(
            title = stringResource(R.string.chat_forward_dialog_title),
            onDismissRequest = onDismiss,
            dismissText = stringResource(R.string.common_close),
            content = { Text(stringResource(R.string.chat_forward_no_text)) },
        )
        return
    }

    val newSessionLabel = stringResource(R.string.chat_new_session)
    val destinations = remember(sessions, folders, draft.sourceSessionId, newSessionLabel) {
        val folderById = folders.associateBy(FolderEntity::id)
        sessions.filter { it.canReceiveForwardedText(draft.sourceSessionId) }.map { session ->
            ForwardDestination(
                session.id,
                displaySessionTitle(session.title, newSessionLabel),
                folderDisplayPath(session.folderId, folderById),
            )
        }
    }
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var targetId by rememberSaveable { mutableStateOf<String?>(null) }
    var sending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    var unavailableTargets by remember { mutableStateOf(emptySet<String>()) }
    val target = destinations.firstOrNull { it.id == targetId }
    val success = target?.let { stringResource(R.string.chat_forward_done, it.title) }
    val matches = remember(destinations, unavailableTargets, query) {
        val filter = query.trim()
        destinations.filter {
            it.id !in unavailableTargets && (it.title.contains(filter, ignoreCase = true) || it.folderPath?.contains(filter, ignoreCase = true) == true)
        }
    }
    val canConfirm = !sending && target != null && target.id !in unavailableTargets && error != R.string.chat_forward_source_unavailable

    fun close() {
        if (sending) return
        if (targetId == null || error == R.string.chat_forward_source_unavailable) {
            onDismiss()
        } else {
            targetId = null
            error = null
        }
    }

    fun confirm() {
        if (!canConfirm || target == null || success == null) return
        sending = true
        error = null
        scope.launch {
            try {
                when (onForward(target.id)) {
                    ForwardMessageResult.Saved -> {
                        MuseToast.show(success)
                        onDismiss()
                    }
                    ForwardMessageResult.TargetUnavailable -> {
                        unavailableTargets = unavailableTargets + target.id
                        error = R.string.chat_forward_target_unavailable
                    }
                    ForwardMessageResult.SourceUnavailable -> error = R.string.chat_forward_source_unavailable
                    ForwardMessageResult.Failed -> error = R.string.chat_forward_retry
                }
            } finally {
                sending = false
            }
        }
    }

    MuseDialog(
        title = stringResource(if (targetId == null) R.string.chat_forward_dialog_title else R.string.chat_forward_confirm_title),
        onDismissRequest = ::close,
        dismissText = stringResource(
            when {
                targetId == null -> R.string.common_cancel
                error == R.string.chat_forward_source_unavailable -> R.string.common_close
                else -> R.string.action_back
            },
        ).takeUnless { sending },
        confirmText = stringResource(R.string.chat_forward_confirm),
        confirmEnabled = canConfirm,
        onConfirm = if (targetId == null) null else ::confirm,
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                if (targetId == null) {
                    MuseTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.chat_forward_search)) },
                        singleLine = true,
                    )
                    if (matches.isEmpty()) {
                        val allUnavailable = destinations.all { it.id in unavailableTargets }
                        Text(stringResource(if (allUnavailable) R.string.chat_forward_no_session else R.string.chat_forward_no_match))
                    } else {
                        LazyColumn(Modifier.fillMaxWidth().heightIn(max = MuseDialogSizes.contentMaxHeight / 2)) {
                            items(matches, key = ForwardDestination::id) { destination ->
                                MuseListItem(
                                    onClick = { targetId = destination.id },
                                    headlineContent = { Text(destination.title) },
                                    supportingContent = destination.folderPath?.let { path -> { Text(path) } },
                                )
                            }
                        }
                    }
                } else if (target == null) {
                    Text(stringResource(R.string.chat_forward_target_unavailable), color = MaterialTheme.colorScheme.error)
                } else {
                    Text(target.title, style = MaterialTheme.typography.titleSmall)
                    target.folderPath?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    Text(stringResource(R.string.chat_forward_text_only), style = MaterialTheme.typography.bodySmall)
                    Text(draft.text)
                    error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                }
            }
        },
    )
}
