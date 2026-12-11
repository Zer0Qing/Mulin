package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.backup.AutoBackupRestorePreview
import io.zer0.muse.backup.BackupService
import io.zer0.muse.backup.SnapshotChatBrowser
import io.zer0.muse.backup.SnapshotChatMessage
import io.zer0.muse.backup.SnapshotChatSession
import io.zer0.muse.backup.SnapshotSearchHit
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.theme.MusePaddings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 本机快照聊天浏览器。
 *
 * 只从快照副本读取，退出时关闭 reader 并删除临时解包文件；界面上明确标注
 * “只读预览”，不提供恢复按钮，也不触碰当前主库。
 */
@Composable
internal fun SnapshotChatBrowserDialog(preview: AutoBackupRestorePreview, backupService: BackupService, onDismiss: () -> Unit) {
    var browser by remember(preview) { mutableStateOf<SnapshotChatBrowser?>(null) }
    var sessions by remember(preview) { mutableStateOf<List<SnapshotChatSession>>(emptyList()) }
    var query by remember(preview) { mutableStateOf("") }
    var hits by remember(preview) { mutableStateOf<List<SnapshotSearchHit>>(emptyList()) }
    var selectedId by remember(preview) { mutableStateOf<String?>(null) }
    var current by remember(preview) { mutableStateOf<SnapshotChatSession?>(null) }
    var messages by remember(preview) { mutableStateOf<List<SnapshotChatMessage>>(emptyList()) }
    var failed by remember(preview) { mutableStateOf(false) }
    DisposableEffect(preview) {
        onDispose { browser?.close() }
    }
    LaunchedEffect(preview) {
        resultOf {
            val opened = backupService.openSnapshotBrowser(preview)
            browser = opened
            sessions = withContext(Dispatchers.IO) { opened.listSessions() }
        }.onError { _, error ->
            Logger.w("SnapshotChatBrowserDialog", "打开快照失败", error)
            failed = true
        }
    }

    LaunchedEffect(browser, query) {
        val reader = browser ?: return@LaunchedEffect
        resultOf { withContext(Dispatchers.IO) { reader.search(query) } }
            .onSuccess { hits = it }
            .onError { _, error ->
                Logger.w("SnapshotChatBrowserDialog", "搜索快照失败", error)
                failed = true
            }
    }

    LaunchedEffect(browser, selectedId) {
        val reader = browser ?: return@LaunchedEffect
        val id = selectedId ?: return@LaunchedEffect
        val detail = resultOf {
            withContext(Dispatchers.IO) { reader.session(id)?.let { it to reader.messages(id) } }
        }.onError { _, error ->
            Logger.w("SnapshotChatBrowserDialog", "读取快照会话失败", error)
            failed = true
        }.getOrNull()
        if (detail == null) {
            selectedId = null
        } else {
            messages = detail.second
            current = detail.first
        }
    }

    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.snapshot_browser_title),
        content = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
            ) {
                Text(
                    text = stringResource(R.string.snapshot_browser_readonly),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val session = current
                when {
                    failed -> Text(
                        text = stringResource(R.string.snapshot_browser_failed),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    browser == null -> Text(stringResource(R.string.settings_backup_preview_reading))
                    session != null -> {
                        MuseCapsuleButton(
                            text = stringResource(R.string.snapshot_browser_back),
                            variant = IosCapsuleButtonVariant.Text,
                            onClick = { selectedId = null; current = null },
                        )
                        SnapshotMessages(session = session, messages = messages)
                    }
                    selectedId != null -> Text(stringResource(R.string.settings_backup_preview_reading))
                    else -> SnapshotSearchAndList(
                        query = query,
                        onQueryChange = { value ->
                            query = value
                            hits = emptyList()
                        },
                        hits = hits,
                        sessions = sessions,
                        onOpen = { selectedId = it },
                    )
                }
            }
        },
        confirmText = stringResource(R.string.common_close),
        onConfirm = onDismiss,
        dismissText = null,
        onDismiss = onDismiss,
    )
}

/** 会话详情：只读正文，不做任何"恢复到这里"的入口。 */
@Composable
private fun SnapshotMessages(session: SnapshotChatSession, messages: List<SnapshotChatMessage>) {
    Text(
        text = session.title + " · " + session.assistantName,
        style = MaterialTheme.typography.titleSmall,
    )
    if (messages.isEmpty()) {
        Text(stringResource(R.string.snapshot_browser_no_messages), style = MaterialTheme.typography.bodySmall)
        return
    }
    messages.forEach { message ->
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
}

/** 搜索框 + 命中/会话列表；命中项按 sessionId 回到对应会话。 */
@Composable
private fun SnapshotSearchAndList(
    query: String,
    onQueryChange: (String) -> Unit,
    hits: List<SnapshotSearchHit>,
    sessions: List<SnapshotChatSession>,
    onOpen: (String) -> Unit,
) {
    MuseTextField(
        value = query,
        onValueChange = onQueryChange,
        label = { Text(stringResource(R.string.snapshot_browser_search)) },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
    )
    if (query.trim().isNotEmpty()) {
        if (hits.isEmpty()) {
            Text(stringResource(R.string.snapshot_browser_no_hits), style = MaterialTheme.typography.bodySmall)
            return
        }
        Text(stringResource(R.string.snapshot_browser_hits), style = MaterialTheme.typography.labelMedium)
        hits.forEach { hit ->
            MuseCapsuleButton(
                text = if (hit.snippet.isEmpty()) hit.sessionTitle else hit.sessionTitle + " · " + hit.snippet,
                variant = IosCapsuleButtonVariant.Text,
                onClick = { onOpen(hit.sessionId) },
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
            onClick = { onOpen(session.id) },
        )
    }
}
