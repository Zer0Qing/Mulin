package io.zer0.muse.ui.chat

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalResources
import io.zer0.muse.R
import io.zer0.muse.runtime.RuntimeId
import io.zer0.muse.runtime.RuntimeInstallCardStore
import io.zer0.muse.runtime.RuntimeInstaller
import io.zer0.muse.runtime.RuntimeState

internal data class ChatRuntimeInstallSnapshot(
    val messageId: String?,
    val state: RuntimeState,
    val progress: RuntimeInstaller.Progress?,
    val error: String?,
    val revision: String,
    val missing: Boolean,
)

internal class ChatRuntimeInstallFlags(
    private val seen: () -> Boolean,
    private val markSeenAction: () -> Unit,
    private val autoContinued: () -> Boolean,
    private val markAutoContinuedAction: () -> Unit,
) {
    fun markSeen() {
        markSeenAction()
    }

    fun wasSeen(): Boolean = seen()

    fun markAutoContinued() {
        markAutoContinuedAction()
    }

    fun wasAutoContinued(): Boolean = autoContinued()
}

@Composable
internal fun ChatRuntimeInstallEffects(
    context: Context,
    viewModel: ChatViewModel,
    snapshot: ChatRuntimeInstallSnapshot,
    flags: ChatRuntimeInstallFlags,
) {
    val resources = LocalResources.current
    LaunchedEffect(snapshot.progress) {
        if (snapshot.progress != null) flags.markSeen()
    }
    LaunchedEffect(snapshot.messageId, snapshot.progress, snapshot.state, snapshot.error) {
        val messageId = snapshot.messageId ?: return@LaunchedEffect
        if (snapshot.state is RuntimeState.Ready) {
            RuntimeInstallCardStore.clear(context, messageId)
        } else {
            RuntimeInstallCardStore.record(
                context = context,
                messageId = messageId,
                runtimeId = RuntimeId.UBUNTU_NODE,
                version = snapshot.revision,
                progress = snapshot.progress,
                error = snapshot.error,
                ready = false,
            )
        }
    }
    LaunchedEffect(snapshot.state, snapshot.missing) {
        if (flags.wasSeen() &&
            snapshot.state is RuntimeState.Ready &&
            !flags.wasAutoContinued() &&
            snapshot.missing
        ) {
            flags.markAutoContinued()
            viewModel.sendFromCard(resources.getString(R.string.runtime_ready_continue_prompt))
        }
    }
}
