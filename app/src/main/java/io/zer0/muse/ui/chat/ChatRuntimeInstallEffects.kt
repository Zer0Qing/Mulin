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
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.runtime.installedRuntimeCapabilityLabel

internal data class ChatRuntimeInstallSnapshot(
    val messageId: String?,
    val state: RuntimeState,
    val progress: RuntimeInstaller.Progress?,
    val error: String?,
    val revision: String,
    val sessionId: String?,
    val requestId: String?,
    val completedRequest: String?,
    val requiresPython: Boolean = false,
) {
    fun completedInstallation(displayedSession: String?): RuntimeState.Ready? =
        (state as? RuntimeState.Ready)?.takeIf {
            messageId != null && sessionId != null && sessionId == displayedSession &&
                requestId != null && requestId == completedRequest && error == null
        }

    fun canContinue(displayedSession: String?): Boolean =
        completedInstallation(displayedSession)?.let { !requiresPython || it.hasPython } == true
}

@Composable
internal fun ChatRuntimeInstallEffects(
    context: Context,
    viewModel: ChatViewModel,
    snapshot: ChatRuntimeInstallSnapshot,
    consumeRequest: () -> Unit,
) {
    val resources = LocalResources.current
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
    LaunchedEffect(snapshot) {
        val displayedSession = effectiveChatSessionId(viewModel.state.value)
        val installed = snapshot.completedInstallation(displayedSession) ?: return@LaunchedEffect
        consumeRequest()
        MuseToast.show(resources.getString(installedRuntimeCapabilityLabel(installed)))
        if (snapshot.canContinue(displayedSession)) {
            viewModel.sendFromCard(resources.getString(R.string.runtime_ready_continue_prompt))
        }
    }
}
