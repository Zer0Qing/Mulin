package io.zer0.muse.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import io.zer0.common.Logger
import io.zer0.common.Result
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.backup.AutoBackupRestorePreview
import io.zer0.muse.backup.BackupService
import io.zer0.muse.backup.SnapshotChatBrowser
import io.zer0.muse.backup.SnapshotChatMessage
import io.zer0.muse.backup.SnapshotChatSession
import io.zer0.muse.backup.SnapshotMessagePage
import io.zer0.muse.backup.SnapshotMessageRequest
import io.zer0.muse.backup.SnapshotSearchHit
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.theme.MusePaddings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * 本机快照聊天浏览器。
 *
 * 只从快照副本读取，退出时关闭 reader 并删除临时解包文件；界面上明确标注
 * “只读预览”，不提供恢复按钮，也不触碰当前主库。
 */
@Composable
internal fun SnapshotChatBrowserDialog(preview: AutoBackupRestorePreview, backupService: BackupService, onDismiss: () -> Unit) {
    var openAttempt by remember(preview) { mutableIntStateOf(0) }
    var snapshot by remember(preview, openAttempt) {
        mutableStateOf<SnapshotRead<OpenSnapshot>>(SnapshotRead.Pending)
    }
    LaunchedEffect(preview, openAttempt) {
        var opened: SnapshotChatBrowser? = null
        try {
            snapshot = readSnapshot("Could not open snapshot") {
                // 先接管 reader。关闭弹窗时，创建中的 ZIP 临时副本也需要回收。
                withContext(NonCancellable) { opened = backupService.openSnapshotBrowser(preview) }
                currentCoroutineContext().ensureActive()
                val reader = checkNotNull(opened)
                OpenSnapshot(reader, withContext(Dispatchers.IO) { reader.listSessions() })
            }
            if (snapshot is SnapshotRead.Ready) awaitCancellation()
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { opened?.close() }
        }
    }

    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.snapshot_browser_title),
        content = {
            when (val state = snapshot) {
                SnapshotRead.Pending -> Text(stringResource(R.string.settings_backup_preview_reading))
                SnapshotRead.Failed -> SnapshotReadError(
                    R.string.snapshot_browser_failed,
                    onRetry = { openAttempt++ },
                )
                is SnapshotRead.Ready -> SnapshotContents(state.value)
            }
        },
        confirmText = stringResource(R.string.common_close),
        onConfirm = onDismiss,
        dismissText = null,
        onDismiss = onDismiss,
    )
}

private data class OpenSnapshot(val browser: SnapshotChatBrowser, val sessions: List<SnapshotChatSession>)

private data class SnapshotDetailRequest(val sessionId: String, val page: SnapshotMessageRequest)

private data class SnapshotDetail(val session: SnapshotChatSession, val page: SnapshotMessagePage)

private sealed interface SnapshotRead<out T> {
    data object Pending : SnapshotRead<Nothing>
    data object Failed : SnapshotRead<Nothing>
    data class Ready<T>(val value: T) : SnapshotRead<T>
}

private suspend fun <T> readSnapshot(failure: String, read: suspend () -> T): SnapshotRead<T> {
    val result = resultOf { read() }
    currentCoroutineContext().ensureActive()
    return when (result) {
        is Result.Success -> SnapshotRead.Ready(result.data)
        is Result.Error -> {
            Logger.w("SnapshotChatBrowserDialog", failure, result.throwable)
            SnapshotRead.Failed
        }
    }
}

@Composable
private fun SnapshotContents(snapshot: OpenSnapshot) {
    var query by remember(snapshot) { mutableStateOf("") }
    var selected by remember(snapshot) { mutableStateOf<SnapshotDetailRequest?>(null) }
    var searchAttempt by remember(snapshot) { mutableIntStateOf(0) }
    var lookup by remember(snapshot, query, searchAttempt) {
        mutableStateOf<SnapshotRead<List<SnapshotSearchHit>>>(SnapshotRead.Pending)
    }

    LaunchedEffect(snapshot, query, searchAttempt) {
        if (query.isNotBlank()) {
            lookup = readSnapshot("Could not search snapshot") {
                withContext(Dispatchers.IO) { snapshot.browser.search(query) }
            }
        }
    }
    val listScroll = rememberScrollState()
    val request = selected
    if (request != null) {
        SnapshotDetailContent(
            snapshot.browser,
            request,
            onBack = { selected = null },
            onPage = { selected = request.copy(page = it) },
        )
        return
    }

    Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(listScroll),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
    ) {
        SnapshotReadOnlyLabel()
        SnapshotSearchAndList(
            query = query,
            onQueryChange = { query = it },
            lookup = lookup,
            sessions = snapshot.sessions,
            onRetry = { searchAttempt++ },
            onOpen = { id, message ->
                val page = message?.takeIf { it.isNotBlank() }?.let { SnapshotMessageRequest.Around(it) }
                    ?: SnapshotMessageRequest.Latest
                selected = SnapshotDetailRequest(id, page)
            },
        )
    }
}

@Composable
private fun SnapshotDetailContent(
    browser: SnapshotChatBrowser,
    request: SnapshotDetailRequest,
    onBack: () -> Unit,
    onPage: (SnapshotMessageRequest) -> Unit,
) {
    var attempt by remember(browser, request) { mutableIntStateOf(0) }
    var detail by remember(browser, request, attempt) {
        mutableStateOf<SnapshotRead<SnapshotDetail>>(SnapshotRead.Pending)
    }
    LaunchedEffect(browser, request, attempt) {
        detail = readSnapshot("Could not read snapshot conversation") {
            withContext(Dispatchers.IO) {
                val session = checkNotNull(browser.session(request.sessionId))
                val page = checkNotNull(browser.messagePage(request.sessionId, request.page))
                SnapshotDetail(session, page)
            }
        }
    }

    key(request) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
        ) {
            SnapshotReadOnlyLabel()
            MuseCapsuleButton(
                text = stringResource(R.string.snapshot_browser_back),
                variant = IosCapsuleButtonVariant.Text,
                onClick = onBack,
            )
            when (val state = detail) {
                SnapshotRead.Pending -> Text(stringResource(R.string.settings_backup_preview_reading))
                SnapshotRead.Failed -> SnapshotReadError(
                    R.string.snapshot_paging_read_failed,
                    onRetry = { attempt++ },
                )
                is SnapshotRead.Ready -> SnapshotMessages(state.value, onPage)
            }
        }
    }
}

@Composable
private fun SnapshotReadOnlyLabel() {
    Text(
        text = stringResource(R.string.snapshot_browser_readonly),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun SnapshotReadError(@StringRes message: Int, onRetry: () -> Unit) {
    Text(
        text = stringResource(message),
        color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodyMedium,
    )
    MuseCapsuleButton(
        text = stringResource(R.string.common_retry),
        variant = IosCapsuleButtonVariant.Secondary,
        onClick = onRetry,
    )
}

@Composable
private fun SnapshotMessages(detail: SnapshotDetail, onPage: (SnapshotMessageRequest) -> Unit) {
    val (session, page) = detail
    Text(
        text = session.title + " · " + session.assistantName,
        style = MaterialTheme.typography.titleSmall,
    )
    if (page.messages.isEmpty()) {
        Text(stringResource(R.string.snapshot_browser_no_messages), style = MaterialTheme.typography.bodySmall)
        return
    }
    page.earlier?.let {
        MuseCapsuleButton(
            text = stringResource(R.string.snapshot_paging_earlier),
            variant = IosCapsuleButtonVariant.Secondary,
            onClick = { onPage(it) },
        )
    }
    page.messages.forEach { message ->
        if (message.id == page.matchedId) {
            val requester = remember(message.id) { BringIntoViewRequester() }
            var placed by remember(message.id) { mutableStateOf(false) }
            LaunchedEffect(placed) {
                if (placed) requester.bringIntoView()
            }
            Column(
                modifier = Modifier.bringIntoViewRequester(requester).onGloballyPositioned { placed = true },
            ) {
                Text(
                    text = stringResource(R.string.snapshot_paging_match),
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelMedium,
                )
                SnapshotMessageBody(message)
            }
        } else {
            SnapshotMessageBody(message)
        }
    }
    page.later?.let {
        MuseCapsuleButton(
            text = stringResource(R.string.snapshot_paging_later),
            variant = IosCapsuleButtonVariant.Secondary,
            onClick = { onPage(it) },
        )
    }
}

@Composable
private fun SnapshotMessageBody(message: SnapshotChatMessage) {
    Text(
        text = if (message.role == "USER") {
            stringResource(R.string.snapshot_browser_you_prefix) + message.content
        } else {
            message.content
        },
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.padding(bottom = MusePaddings.tightGap),
    )
}

/** 搜索框 + 命中/会话列表；命中项按 sessionId 回到对应会话。 */
@Composable
private fun SnapshotSearchAndList(
    query: String,
    onQueryChange: (String) -> Unit,
    lookup: SnapshotRead<List<SnapshotSearchHit>>,
    sessions: List<SnapshotChatSession>,
    onRetry: () -> Unit,
    onOpen: (String, String?) -> Unit,
) {
    MuseTextField(
        value = query,
        onValueChange = onQueryChange,
        label = { Text(stringResource(R.string.snapshot_browser_search)) },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
    )
    if (query.isNotBlank()) {
        val hits = when (lookup) {
            SnapshotRead.Pending -> {
                Text(stringResource(R.string.settings_backup_preview_reading))
                return
            }
            SnapshotRead.Failed -> {
                SnapshotReadError(R.string.snapshot_paging_search_failed, onRetry)
                return
            }
            is SnapshotRead.Ready -> lookup.value
        }
        if (hits.isEmpty()) {
            Text(stringResource(R.string.snapshot_browser_no_hits), style = MaterialTheme.typography.bodySmall)
            return
        }
        Text(stringResource(R.string.snapshot_browser_hits), style = MaterialTheme.typography.labelMedium)
        hits.forEach { hit ->
            MuseCapsuleButton(
                text = if (hit.snippet.isEmpty()) hit.sessionTitle else hit.sessionTitle + " · " + hit.snippet,
                variant = IosCapsuleButtonVariant.Text,
                onClick = { onOpen(hit.sessionId, hit.messageId) },
            )
        }
        return
    }
    if (sessions.isEmpty()) {
        Text(stringResource(R.string.snapshot_browser_empty), style = MaterialTheme.typography.bodySmall)
        return
    }
    sessions.forEach { session ->
        MuseCapsuleButton(
            text = session.title + " · " + session.assistantName + " · " + session.messageCount,
            variant = IosCapsuleButtonVariant.Text,
            onClick = { onOpen(session.id, null) },
        )
    }
}
