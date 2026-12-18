@file:Suppress("FunctionNaming")

package io.zer0.muse.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import io.zer0.muse.R
import io.zer0.muse.ui.common.chat.MessageSelectionLens
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing

/**
 * H32：在原文里选一句，再明确点「单独聊这句」。
 *
 * 正文放在只读 TextField 里，由平台的划选手势给出选区；没选中文字时确认按钮不可用，
 * 不会把整条消息或整个对话带进子对话。
 */
@Composable
internal fun FollowupSelectionDialog(
    text: String,
    onDismiss: () -> Unit,
    onConfirm: (start: Int, end: Int) -> Unit,
) {
    var value by remember(text) { mutableStateOf(TextFieldValue(text)) }
    val selection = value.selection
    val hasSelection = selection.min < selection.max && selection.max <= text.length
    val emptyLabel = stringResource(R.string.audit05_selection_empty)
    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.audit05_followup_title),
        dismissText = stringResource(R.string.common_cancel),
        confirmText = stringResource(R.string.audit05_followup_selection),
        confirmEnabled = hasSelection,
        onConfirm = { if (hasSelection) onConfirm(selection.min, selection.max) },
        onDismiss = onDismiss,
        content = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                Text(
                    text = stringResource(R.string.audit05_followup_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                MessageSelectionLens { lens ->
                    BasicTextField(
                        value = value,
                        onValueChange = { value = it },
                        readOnly = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        modifier = lens
                            .fillMaxWidth()
                            .heightIn(min = 96.dp, max = 320.dp)
                            .semantics { if (!hasSelection) stateDescription = emptyLabel },
                    )
                }
                Text(
                    text = if (hasSelection) text.substring(selection.min, selection.max).take(120) else emptyLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = MusePaddings.tinyGap),
                )
            }
        },
    )
}

/**
 * H32：子对话解决后，写下结论再明确带回原文草稿。
 *
 * 结论为空时确认按钮不可用；是否覆盖草稿由 [ChatSessionController.returnFollowupConclusionToSource] 判定，
 * 已有草稿一律保留。
 */
@Composable
internal fun FollowupReturnActions(childId: String, parentId: String, viewModel: ChatViewModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val linked by androidx.compose.runtime.produceState(false, childId, parentId) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val dir = java.io.File(context.filesDir, "selection-followup")
            SelectionFollowup.readOrigin(dir, childId)?.anchor?.sessionId == parentId
        }
    }
    if (!linked) return
    var showReturn by remember(childId) { mutableStateOf(false) }
    var showDetach by remember(childId) { mutableStateOf(false) }
    io.zer0.muse.ui.common.surface.MuseListItem(
        headlineContent = { Text(stringResource(R.string.audit05_finish_g_return_action)) },
        trailingContent = {
            io.zer0.muse.ui.common.form.MuseTextAction(
                text = stringResource(R.string.followup_detach_action),
                onClick = { showDetach = true },
                labelMaxLines = 2,
            )
        },
        onClick = { showReturn = true },
    )
    if (showReturn) FollowupConclusionDialog(
        onDismiss = { showReturn = false },
        onConfirm = { text -> showReturn = false; viewModel.returnFollowupConclusion(childId, text) },
    )
    if (showDetach) MuseDialog(
        onDismissRequest = { showDetach = false },
        title = stringResource(R.string.followup_detach_action),
        dismissText = stringResource(R.string.common_cancel),
        confirmText = stringResource(R.string.followup_detach_action),
        onConfirm = { showDetach = false; viewModel.detachFollowup(childId, parentId) },
        onDismiss = { showDetach = false },
        content = { Text(stringResource(R.string.followup_detach_hint)) },
    )
}

@Composable
internal fun FollowupConclusionDialog(
    onDismiss: () -> Unit,
    onConfirm: (conclusion: String) -> Unit,
) {
    var conclusion by remember { mutableStateOf("") }
    val canReturn = conclusion.isNotBlank()
    val hint = stringResource(R.string.audit05_finish_g_conclusion_hint)
    val emptyLabel = stringResource(R.string.audit05_finish_g_conclusion_empty)
    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.audit05_finish_g_conclusion_title),
        dismissText = stringResource(R.string.common_cancel),
        confirmText = stringResource(R.string.audit05_finish_g_return_action),
        confirmEnabled = canReturn,
        onConfirm = { if (canReturn) onConfirm(conclusion.trim()) },
        onDismiss = onDismiss,
        content = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                Text(
                    text = hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                BasicTextField(
                    value = conclusion,
                    onValueChange = { conclusion = it },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 96.dp, max = 240.dp)
                        .semantics {
                            if (!canReturn) stateDescription = emptyLabel
                        },
                )
            }
        },
    )
}
