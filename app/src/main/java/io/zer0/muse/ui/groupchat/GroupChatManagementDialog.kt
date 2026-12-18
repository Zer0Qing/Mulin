package io.zer0.muse.ui.groupchat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.theme.MusePaddings
import kotlinx.coroutines.launch

internal enum class GroupChatFormResult { INVALID, FAILED, SAVED }

@Composable
internal fun GroupChatRemovalDialog(
    title: String,
    body: String,
    onDismiss: () -> Unit,
    onRemove: suspend () -> Boolean,
    confirmText: String = stringResource(R.string.common_delete),
    @androidx.annotation.StringRes failureText: Int = R.string.groupchat_delete_failed,
    @androidx.annotation.StringRes busyText: Int = R.string.groupchat_deleting,
) {
    GroupChatManagementDialog(
        title = title,
        confirmText = confirmText,
        onDismiss = onDismiss,
        onSubmit = { if (onRemove()) GroupChatFormResult.SAVED else GroupChatFormResult.FAILED },
        destructive = true,
        failureText = failureText,
        busyText = busyText,
        content = { Text(body, style = MaterialTheme.typography.bodyMedium) },
    )
}

@Composable
internal fun GroupChatManagementDialog(
    title: String,
    confirmText: String,
    onDismiss: () -> Unit,
    onSubmit: suspend () -> GroupChatFormResult,
    destructive: Boolean = false,
    @androidx.annotation.StringRes failureText: Int = R.string.common_save_failed,
    canSubmit: Boolean = true,
    @androidx.annotation.StringRes busyText: Int = R.string.groupchat_saving,
    content: @Composable (saving: Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var failed by rememberSaveable { mutableStateOf(false) }
    val errorPosition = remember { BringIntoViewRequester() }
    MuseDialog(
        title = title,
        onDismissRequest = { if (!saving) onDismiss() },
        confirmText = when {
            saving -> stringResource(busyText)
            failed -> stringResource(R.string.common_retry)
            else -> confirmText
        },
        confirmEnabled = canSubmit && !saving,
        destructive = destructive,
        dismissText = if (saving) null else stringResource(R.string.common_cancel),
        onConfirm = {
            if (canSubmit && !saving) {
                saving = true
                failed = false
                scope.launch {
                    try {
                        when (onSubmit()) {
                            GroupChatFormResult.INVALID -> Unit
                            GroupChatFormResult.FAILED -> failed = true
                            GroupChatFormResult.SAVED -> onDismiss()
                        }
                    } finally {
                        saving = false
                    }
                }
            }
        },
        content = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            ) {
                if (failed) {
                    LaunchedEffect(errorPosition) { errorPosition.bringIntoView() }
                    Text(
                        text = stringResource(failureText),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.bringIntoViewRequester(errorPosition)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                content(saving)
            }
        },
    )
}
