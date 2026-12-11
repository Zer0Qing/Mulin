package io.zer0.muse.ui.groupchat

import android.content.Context
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.groupchat.GroupArchiveResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
internal fun rememberGroupArchiveActions(
    onSetArchived: suspend (String, Boolean) -> GroupArchiveResult,
): GroupArchiveActions {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val write by rememberUpdatedState(onSetArchived)
    return remember(context, scope) { GroupArchiveActions(context, scope) { id, archived -> write(id, archived) } }
}

internal class GroupArchiveActions(
    private val context: Context,
    private val scope: CoroutineScope,
    private val write: suspend (String, Boolean) -> GroupArchiveResult,
) {
    val snackbarHost = SnackbarHostState()
    private var updating by mutableStateOf(emptySet<String>())
    private var feedback: Job? = null

    fun isUpdating(chatId: String): Boolean = chatId in updating

    fun change(chatId: String, name: String, archived: Boolean) {
        submit(chatId, name, archived, ProcessWriteGate.generation, offerUndo = true)
    }

    private fun submit(chatId: String, name: String, archived: Boolean, generation: Long, offerUndo: Boolean) {
        if (isUpdating(chatId)) return
        updating = updating + chatId
        feedback?.cancel()
        scope.launch {
            val result = try {
                if (generation == ProcessWriteGate.generation) write(chatId, archived) else GroupArchiveResult.FAILED
            } finally {
                updating = updating - chatId
            }
            if (result == GroupArchiveResult.UNCHANGED) return@launch
            feedback?.cancel()
            feedback = scope.launch {
                val currentGeneration = generation == ProcessWriteGate.generation
                val failed = result == GroupArchiveResult.FAILED || !currentGeneration
                val messageId = when {
                    failed && archived -> R.string.groupchat_archive_failed
                    failed -> R.string.groupchat_unarchive_failed
                    archived -> R.string.groupchat_archived
                    else -> R.string.groupchat_unarchived
                }
                val actionId = when {
                    !currentGeneration -> null
                    failed -> R.string.common_retry
                    offerUndo -> R.string.action_undo
                    else -> null
                }
                val click = snackbarHost.showSnackbar(
                    message = context.getString(messageId, name),
                    actionLabel = actionId?.let { context.getString(it) },
                    duration = if (actionId != null) SnackbarDuration.Long else SnackbarDuration.Short,
                )
                if (click == SnackbarResult.ActionPerformed) {
                    submit(chatId, name, if (failed) archived else !archived, generation, offerUndo = failed && offerUndo)
                }
            }
        }
    }
}
