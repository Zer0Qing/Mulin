package io.zer0.muse.ui.groupchat

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.core.content.FileProvider
import io.zer0.common.FileSizeFormatter
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.util.ShareIntentHelper
import io.zer0.muse.util.launchSafely
import io.zer0.muse.workspace.copyWorkspaceStream
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class GroupAttachmentKey(
    val chatId: String,
    val messageId: String,
    val index: Int,
    val generation: Long,
)

@Composable
internal fun GroupAttachmentRows(attachments: List<FileAttachment>, onOpen: ((Int) -> Unit)?) {
    if (attachments.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tinyGap)) {
        attachments.forEachIndexed { index, attachment ->
            MuseListItem(
                headlineContent = {
                    Text(attachment.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                },
                leadingContent = {
                    Icon(if (attachment.knowledgeDocumentId != null) MuseIcons.book else MuseIcons.fileText, contentDescription = null)
                },
                supportingContent = when {
                    attachment.knowledgeDocumentId != null -> ({ Text(stringResource(R.string.chat_tool_knowledge)) })
                    else -> attachment.sizeBytes?.let { size -> { Text(FileSizeFormatter.format(size)) } }
                },
                onClick = onOpen?.let { open -> { open(index) } },
            )
        }
    }
}

private sealed interface GroupAttachmentPreview {
    data object Loading : GroupAttachmentPreview
    data object Missing : GroupAttachmentPreview
    data class Ready(val attachment: FileAttachment) : GroupAttachmentPreview
}

@Composable
internal fun GroupAttachmentDialog(key: GroupAttachmentKey, viewModel: GroupChatViewModel, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val scope = rememberCoroutineScope()
    var choosingDestination by rememberSaveable(key.messageId, key.index) { mutableStateOf(false) }
    var saving by remember(key) { mutableStateOf(false) }
    suspend fun readFile(): Pair<FileAttachment, File>? =
        viewModel.readGroupAttachment(key.chatId, key.messageId, key.index, key.generation)
    val preview by produceState<GroupAttachmentPreview>(GroupAttachmentPreview.Loading, key) {
        value = GroupAttachmentPreview.Loading
        value = readFile()?.let { (attachment, _) -> GroupAttachmentPreview.Ready(attachment) }
            ?: GroupAttachmentPreview.Missing
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        choosingDestination = false
        val uri = result.data?.data
        if (result.resultCode != Activity.RESULT_OK || uri == null) return@rememberLauncherForActivityResult
        saving = true
        scope.launch {
            try {
                val resolved = readFile()
                val saved = resolved != null && withContext(Dispatchers.IO) {
                    resultOf {
                        val (attachment, file) = resolved
                        val size = requireNotNull(attachment.sizeBytes)
                        val operation = currentCoroutineContext()
                        file.inputStream().use { input ->
                            checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { output ->
                                val copied = copyWorkspaceStream(input, output, size) {
                                    operation.ensureActive()
                                    check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == key.generation)
                                }
                                check(copied == size)
                            }
                        }
                    }.onError { _, error -> Logger.w("GroupAttachment", "Unable to save a copy", error) }.isSuccess
                }
                val label = if (saved) R.string.workspace_export_saved else R.string.workspace_export_failed
                MuseToast.show(localizedResources.getString(label))
            } finally {
                saving = false
            }
        }
    }
    val ready = preview as? GroupAttachmentPreview.Ready
    MuseDialog(
        onDismissRequest = { if (!saving && !choosingDestination) onDismiss() },
        title = ready?.attachment?.name ?: stringResource(R.string.channel_attachment_title),
        content = {
            when (val state = preview) {
                GroupAttachmentPreview.Loading -> MuseSpinner()
                GroupAttachmentPreview.Missing -> Text(stringResource(R.string.groupchat_attachment_missing))
                is GroupAttachmentPreview.Ready -> {
                    Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                        Text(
                            FileSizeFormatter.format(state.attachment.sizeBytes ?: 0),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        state.attachment.excerpt?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                        MuseCapsuleButton(
                            text = stringResource(R.string.channel_attachment_open),
                            onClick = {
                                scope.launch {
                                    val resolved = readFile()
                                    if (resolved == null) {
                                        MuseToast.show(localizedResources.getString(R.string.groupchat_attachment_missing))
                                    } else {
                                        resultOf {
                                            val (attachment, file) = resolved
                                            val contentUri = FileProvider.getUriForFile(
                                                context, "${context.packageName}.fileprovider", file, attachment.name,
                                            )
                                            val intent = Intent(Intent.ACTION_VIEW).apply {
                                                setDataAndType(contentUri, attachment.mimeType)
                                                clipData = ClipData.newRawUri(attachment.name, contentUri)
                                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                            }
                                            context.startActivity(ShareIntentHelper.buildChooserIntent(context, intent, attachment.name))
                                        }.onError { _, error ->
                                            Logger.w("GroupAttachment", "Unable to open the attachment", error)
                                            MuseToast.show(localizedResources.getString(R.string.channel_attachment_open_failed))
                                        }
                                    }
                                }
                            },
                            variant = IosCapsuleButtonVariant.Text,
                            fillWidth = false,
                        )
                    }
                }
            }
        },
        confirmText = stringResource(R.string.workspace_export),
        confirmEnabled = !choosingDestination && !saving,
        onConfirm = ready?.attachment?.let { attachment ->
            {
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = attachment.mimeType
                    putExtra(Intent.EXTRA_TITLE, attachment.name)
                }
                choosingDestination = true
                if (!picker.launchSafely(intent, context, localizedResources.getString(R.string.workspace_export_failed))) {
                    choosingDestination = false
                }
            }
        },
        dismissText = stringResource(R.string.common_close),
        onDismiss = { if (!saving && !choosingDestination) onDismiss() },
    )
}
