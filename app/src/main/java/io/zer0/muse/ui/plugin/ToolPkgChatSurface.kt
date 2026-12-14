package io.zer0.muse.ui.plugin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.plugin.ToolPkgChatAction
import io.zer0.muse.data.plugin.ToolPkgChatApproval
import io.zer0.muse.data.plugin.ToolPkgHost
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.theme.MuseSpacing

@Composable
internal fun ToolPkgChatSurface(viewModel: ChatViewModel) {
    val approval = remember { ToolPkgHost.current()?.chat?.approval } ?: return
    val surface = remember(viewModel) {
        ToolPkgChatApproval.Surface(viewModel::toolPkgChatAnchor, viewModel::openTaskConversation, viewModel::refreshToolPkgChat)
    }
    LifecycleResumeEffect(approval, surface) {
        approval.attach(surface)
        onPauseOrDispose { approval.detach(surface) }
    }
}

@Composable
internal fun ToolPkgChatDialog(approval: ToolPkgChatApproval) {
    LifecycleResumeEffect(approval) {
        approval.present(true)
        onPauseOrDispose { approval.present(false) }
    }
    val pending by approval.requests.collectAsStateWithLifecycle()
    val active by approval.active.collectAsStateWithLifecycle()
    val request = pending ?: active ?: return
    val title = when (request.action) {
        ToolPkgChatAction.Create -> R.string.toolpkg_chat_create
        ToolPkgChatAction.CreateAndOpen -> R.string.toolpkg_chat_create_open
        ToolPkgChatAction.Open -> R.string.toolpkg_chat_open
        ToolPkgChatAction.Rename -> R.string.toolpkg_chat_rename
        ToolPkgChatAction.Delete -> R.string.toolpkg_chat_delete
        ToolPkgChatAction.Send -> R.string.toolpkg_chat_send
        ToolPkgChatAction.Preview -> R.string.toolpkg_chat_preview
    }
    val running = pending == null
    val dismiss = { if (running) approval.stop(request) else approval.decide(request, false) }
    MuseDialog(
        onDismissRequest = dismiss,
        title = stringResource(if (running) R.string.toolpkg_chat_sending else title),
        confirmText = stringResource(if (running) R.string.toolpkg_chat_cancel else title),
        onConfirm = { if (running) approval.stop(request) else approval.decide(request, true) },
        dismissText = if (running) null else stringResource(R.string.common_cancel),
        destructive = !running && request.action == ToolPkgChatAction.Delete,
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                Text("${request.packageName}\n${request.packageId}", style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.toolpkg_chat_source, request.source), style = MaterialTheme.typography.bodyMedium)
                request.target?.let { Text(stringResource(R.string.toolpkg_chat_target, it), style = MaterialTheme.typography.bodyMedium) }
                request.detail?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            }
        },
    )
}
