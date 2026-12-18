package io.zer0.muse.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.connector.ConnectorAccessSnapshot
import io.zer0.muse.connector.ConnectorAccessStore
import io.zer0.muse.connector.ConnectorAuditStatus
import io.zer0.muse.connector.ConnectorConfig
import io.zer0.muse.connector.ConnectorDocumentGrant
import io.zer0.muse.connector.ConnectorFileGrant
import io.zer0.muse.connector.ConnectorFileSelection
import io.zer0.muse.connector.ConnectorOwner
import io.zer0.muse.connector.validConnectorDocumentId
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.actionItem
import io.zer0.muse.ui.common.surface.destructiveItem
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MusePaddings
import java.util.Date
import java.util.UUID
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

internal data class ConnectorAccessState(val snapshot: ConnectorAccessSnapshot?, val failed: Boolean, val retry: () -> Unit)

@Composable
internal fun rememberConnectorAccess(store: ConnectorAccessStore): ConnectorAccessState {
    val changed by store.changes.collectAsStateWithLifecycle()
    var attempt by remember { mutableStateOf(0) }
    var snapshot by remember { mutableStateOf<ConnectorAccessSnapshot?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(store, changed, attempt) {
        resultOf { store.snapshot() }
            .onSuccess {
                snapshot = it
                failed = false
            }
            .onError { _, error ->
                Logger.w("ConnectorSettings", "Unable to read scope: ${error?.javaClass?.simpleName}")
                failed = true
                snapshot = null
            }
    }
    return ConnectorAccessState(snapshot, failed) { attempt++ }
}

private data class ConnectorOwnerChoice(val owner: ConnectorOwner, val title: String, val assistant: String)

@Composable
private fun ConnectorOwnerPicker(
    onChoose: (ConnectorOwnerChoice) -> Unit,
    onDismiss: () -> Unit,
    @StringRes hint: Int? = null,
) {
    val sessions: SessionRepository = koinInject()
    val assistants: AssistantRepository = koinInject()
    val settings: SettingsRepository = koinInject()
    var attempt by remember { mutableStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    val choicesFlow = remember(sessions, assistants, settings, attempt) {
        combine(sessions.observeAllSessions(), settings.currentSpaceIdFlow, flow { emit(assistants.getAll()) }) { rows, space, agents ->
            val names = agents.filter { it.enabled }.associate { it.id to it.name }
            rows.asSequence().filter { it.deletedAt == null && !it.archived && !it.externalA2aSession && it.assistantId in names }
                .sortedByDescending { it.updatedAt }
                .map {
                    ConnectorOwnerChoice(ConnectorOwner(space, it.id, it.assistantId, it.createdAt), it.title, names.getValue(it.assistantId))
                }
                .toList()
        }.catch { error ->
            Logger.w("ConnectorSettings", "Unable to read conversations: ${error.javaClass.simpleName}")
            failed = true
        }
    }
    val choices by choicesFlow.collectAsStateWithLifecycle(initialValue = null)
    var query by remember { mutableStateOf("") }
    MuseSelectionSheet(
        title = stringResource(R.string.ui107_connectors_choose_chat),
        onDismissRequest = onDismiss,
    ) {
        hint?.let {
            Text(
                text = stringResource(it),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        when {
            failed -> CardGroup {
                item(headlineContent = { Text(stringResource(R.string.ui107_connectors_load_failed)) })
                actionItem(stringResource(R.string.common_retry), onClick = {
                    failed = false
                    attempt++
                })
            }
            choices == null -> Text(stringResource(R.string.ui107_connectors_loading))
            choices.isNullOrEmpty() -> Text(stringResource(R.string.ui107_connectors_no_chat))
            else -> {
                MuseTextField(value = query, onValueChange = { query = it }, label = {
                    Text(stringResource(R.string.ui107_connectors_search_chat))
                })
                val shown = choices.orEmpty().filter { it.title.contains(query, true) || it.assistant.contains(query, true) }
                if (shown.isEmpty()) {
                    Text(stringResource(R.string.ui107_connectors_no_chat_match))
                } else {
                    CardGroup {
                        shown.take(60).forEach { choice ->
                            navigationItem(
                                key = choice.owner.sessionId,
                                title = chatTitle(choice.title),
                                subtitle = choice.assistant,
                                onClick = { onChoose(choice) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun LocalFileConnector(store: ConnectorAccessStore, access: ConnectorAccessState) {
    val resources = LocalResources.current
    val settings: SettingsRepository = koinInject()
    val sessions: SessionRepository = koinInject()
    val space by settings.currentSpaceIdFlow.collectAsStateWithLifecycle(initialValue = null)
    val rowsFlow = remember(sessions) {
        sessions.observeAllSessions().catch { error ->
            Logger.w("ConnectorSettings", "Unable to read grant owners: ${error.javaClass.simpleName}")
            emit(emptyList())
        }
    }
    val rows by rowsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val scope = rememberCoroutineScope()
    var choosing by remember { mutableStateOf(false) }
    var owner by remember { mutableStateOf<ConnectorOwnerChoice?>(null) }
    var selection by remember { mutableStateOf<ConnectorFileSelection?>(null) }
    var pendingRemoval by remember { mutableStateOf<ConnectorFileGrant?>(null) }
    var busy by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null || owner == null) {
            owner = null
        } else {
            busy = true
            scope.launch {
                try {
                    resultOf { store.inspect(uri) }
                        .onSuccess { selection = it }
                        .onError { _, error ->
                            Logger.w("ConnectorSettings", "Unable to open selected file: ${error?.javaClass?.simpleName}")
                            owner = null
                            MuseToast.show(resources.getString(R.string.ui107_connectors_file_unreadable))
                        }
                } finally {
                    busy = false
                }
            }
        }
    }

    CardGroup(title = { Text(stringResource(R.string.ui107_connectors_files)) }) {
        when {
            access.failed -> {
                item(headlineContent = { Text(stringResource(R.string.ui107_connectors_load_failed)) })
                actionItem(stringResource(R.string.common_retry), onClick = access.retry)
            }
            access.snapshot == null -> item(headlineContent = { Text(stringResource(R.string.ui107_connectors_loading)) })
            else -> {
                for (grant in access.snapshot.files.filter { it.owner.spaceId == space }) {
                    val session = rows.firstOrNull { it.id == grant.owner.sessionId }
                    navigationItem(
                        key = grant.id,
                        title = grant.name,
                        subtitle = if (grant.owner.matches(session)) chatTitle(session?.title.orEmpty()) else
                            stringResource(R.string.ui107_connectors_chat_unavailable),
                        onClick = { pendingRemoval = grant },
                        enabled = !busy,
                    )
                }
                actionItem(
                    title = stringResource(R.string.ui107_connectors_choose_file),
                    enabled = !busy && space != null,
                    loading = busy,
                    onClick = { choosing = true },
                )
            }
        }
    }

    if (choosing) {
        ConnectorOwnerPicker(
            onChoose = {
                owner = it
                choosing = false
                picker.launch(arrayOf("text/*", "application/json", "application/xml"))
            },
            onDismiss = { choosing = false },
            hint = R.string.ui107_connectors_file_scope_hint,
        )
    }
    val selected = selection
    val selectedOwner = owner
    if (selected != null && selectedOwner != null) {
        val title = chatTitle(selectedOwner.title)
        val dismiss = {
            if (!busy) {
                selection = null
                owner = null
            }
        }
        MuseDialog(
            title = stringResource(R.string.ui107_connectors_grant_file),
            content = { Text(stringResource(R.string.ui107_connectors_grant_effect, selected.name, selectedOwner.assistant, title)) },
            confirmText = stringResource(R.string.ui107_connectors_allow_read),
            dismissText = stringResource(R.string.common_cancel),
            confirmEnabled = !busy && space == selectedOwner.owner.spaceId,
            onDismissRequest = dismiss,
            onDismiss = dismiss,
            onConfirm = {
                busy = true
                scope.launch {
                    try {
                        resultOf { store.grant(selectedOwner.owner, selected) }
                            .onSuccess {
                                selection = null
                                owner = null
                            }
                            .onError { _, error ->
                                Logger.w("ConnectorSettings", "Unable to save file scope: ${error?.javaClass?.simpleName}")
                                MuseToast.show(resources.getString(R.string.ui107_connectors_file_unreadable))
                            }
                    } finally {
                        busy = false
                    }
                }
            },
        )
    }
    pendingRemoval?.let { grant ->
        ConnectorGrantRemoval(grant.name, !busy, { pendingRemoval = null }) {
            busy = true
            scope.launch {
                try {
                    resultOf { store.revoke(grant.id) }
                        .onSuccess { pendingRemoval = null }
                        .onError { _, error ->
                            Logger.w("ConnectorSettings", "Unable to revoke file scope: ${error?.javaClass?.simpleName}")
                            MuseToast.show(resources.getString(R.string.common_save_failed))
                        }
                } finally {
                    busy = false
                }
            }
        }
    }
}

@Composable
internal fun ConnectorDocumentScope(
    config: ConnectorConfig,
    enabled: Boolean,
    canAdd: Boolean,
    onChange: suspend ((List<ConnectorDocumentGrant>) -> List<ConnectorDocumentGrant>) -> Unit,
) {
    val resources = LocalResources.current
    val settings: SettingsRepository = koinInject()
    val space by settings.currentSpaceIdFlow.collectAsStateWithLifecycle(initialValue = null)
    val sessions: SessionRepository = koinInject()
    val rowsFlow = remember(sessions) {
        sessions.observeAllSessions().catch { error ->
            Logger.w("ConnectorSettings", "Unable to read document grant owners: ${error.javaClass.simpleName}")
            emit(emptyList())
        }
    }
    val rows by rowsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val scope = rememberCoroutineScope()
    var confirmNarrow by remember { mutableStateOf(false) }
    var chooseChat by remember { mutableStateOf(false) }
    var owner by remember { mutableStateOf<ConnectorOwnerChoice?>(null) }
    var documentId by remember { mutableStateOf("") }
    var remove by remember { mutableStateOf<ConnectorDocumentGrant?>(null) }

    fun save(change: (List<ConnectorDocumentGrant>) -> List<ConnectorDocumentGrant>, close: () -> Unit) {
        scope.launch {
            resultOf { onChange(change) }.onSuccess { close() }.onError { _, error ->
                Logger.w("ConnectorSettings", "Unable to save document scope: ${error?.javaClass?.simpleName}")
                MuseToast.show(resources.getString(R.string.common_save_failed))
            }
        }
    }

    CardGroup(title = { Text(stringResource(R.string.ui107_connectors_documents)) }) {
        val grants = config.documentGrants
        if (grants == null) {
            actionItem(
                stringResource(R.string.ui107_connectors_narrow_scope),
                enabled = enabled,
                onClick = { confirmNarrow = true },
            )
        } else {
            for (grant in grants.filter { it.owner.spaceId == space }) {
                val session = rows.firstOrNull { it.id == grant.owner.sessionId }
                val label = if (grant.owner.matches(session)) chatTitle(session?.title.orEmpty()) else
                    stringResource(R.string.ui107_connectors_chat_unavailable)
                navigationItem(grant.documentId, onClick = { remove = grant }, subtitle = label, key = grant.id, enabled = enabled)
            }
            actionItem(
                stringResource(R.string.ui107_connectors_add_document),
                enabled = enabled && canAdd && space != null,
                onClick = { chooseChat = true },
            )
        }
    }
    if (confirmNarrow) {
        MuseDialog(
            title = stringResource(R.string.ui107_connectors_narrow_scope),
            content = { Text(stringResource(R.string.ui107_connectors_narrow_effect)) },
            confirmText = stringResource(R.string.ui107_connectors_narrow_scope),
            dismissText = stringResource(R.string.common_cancel),
            onDismissRequest = { if (enabled) confirmNarrow = false },
            onDismiss = { if (enabled) confirmNarrow = false },
            confirmEnabled = enabled,
            onConfirm = { save({ it }) { confirmNarrow = false } },
        )
    }
    if (chooseChat) {
        ConnectorOwnerPicker(onChoose = {
            documentId = ""
            owner = it
            chooseChat = false
        }, onDismiss = { chooseChat = false })
    }
    owner?.let { choice ->
        val title = chatTitle(choice.title)
        MuseDialog(
            title = stringResource(R.string.ui107_connectors_add_document),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                    Text(stringResource(R.string.ui107_connectors_document_effect, choice.assistant, title))
                    MuseTextField(
                        value = documentId,
                        onValueChange = { documentId = it },
                        label = { Text(stringResource(R.string.ui107_connectors_document_id)) },
                        enabled = enabled,
                    )
                }
            },
            confirmText = stringResource(R.string.ui107_connectors_allow_read),
            dismissText = stringResource(R.string.common_cancel),
            onDismissRequest = { if (enabled) owner = null },
            onDismiss = { if (enabled) owner = null },
            confirmEnabled = enabled && canAdd && space == choice.owner.spaceId && validConnectorDocumentId(documentId.trim()),
            onConfirm = {
                val id = documentId.trim()
                save({ grants ->
                    if (grants.any { it.documentId == id && it.owner == choice.owner }) grants
                    else grants + ConnectorDocumentGrant(UUID.randomUUID().toString(), id, choice.owner)
                }) { owner = null }
            },
        )
    }
    remove?.let { grant ->
        ConnectorGrantRemoval(grant.documentId, enabled, { remove = null }) {
            save({ grants -> grants.filterNot { it.id == grant.id } }) { remove = null }
        }
    }
}

@Composable
private fun ConnectorGrantRemoval(name: String, enabled: Boolean, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val dismiss = { if (enabled) onDismiss() }
    val title = stringResource(R.string.ui107_connectors_revoke_read)
    MuseDialog(
        title = title,
        content = { Text(stringResource(R.string.ui107_connectors_revoke_effect, name)) },
        confirmText = title,
        dismissText = stringResource(R.string.common_cancel),
        confirmEnabled = enabled,
        destructive = true,
        onDismissRequest = dismiss,
        onDismiss = dismiss,
        onConfirm = onConfirm,
    )
}

@Composable
internal fun ConnectorCallHistory(access: ConnectorAccessState, id: String) {
    var show by remember { mutableStateOf(false) }
    val settings: SettingsRepository = koinInject()
    val space by settings.currentSpaceIdFlow.collectAsStateWithLifecycle(initialValue = null)
    val title = stringResource(R.string.ui107_connectors_history)
    CardGroup {
        navigationItem(title, onClick = { show = true })
    }
    if (!show) return
    MuseSelectionSheet(title = title, onDismissRequest = { show = false }) {
        val entries = access.snapshot?.audit.orEmpty().filter { it.connectorId == id && (it.spaceId == null || it.spaceId == space) }
        when {
            access.failed -> CardGroup {
                item(headlineContent = { Text(stringResource(R.string.ui107_connectors_load_failed)) })
                actionItem(stringResource(R.string.common_retry), onClick = access.retry)
            }
            access.snapshot == null -> Text(stringResource(R.string.ui107_connectors_loading))
            entries.isEmpty() -> Text(stringResource(R.string.ui107_connectors_history_empty))
            else -> CardGroup {
                entries.forEach { entry ->
                    val status = stringResource(
                        when (entry.status) {
                            ConnectorAuditStatus.SUCCESS -> R.string.ui107_connectors_history_success
                            ConnectorAuditStatus.DENIED -> R.string.ui107_connectors_history_denied
                            ConnectorAuditStatus.FAILED -> R.string.ui107_connectors_history_failed
                            ConnectorAuditStatus.UNCONFIRMED -> R.string.ui107_connectors_history_unconfirmed
                        },
                    )
                    val operation = if (id == ConnectorAccessStore.LOCAL_AUDIT_ID) {
                        stringResource(R.string.ui107_connectors_read_file)
                    } else {
                        entry.method
                    }
                    val time = MuseDateFormats.dateTimeShort().format(Date(entry.at))
                    item(
                        headlineContent = { Text(entry.resourceLabel ?: operation) },
                        supportingContent = { Text(time) },
                        trailingContent = { Text(status) },
                    )
                }
            }
        }
    }
}

@Composable
private fun chatTitle(title: String): String = title.ifBlank { stringResource(R.string.ui107_connectors_untitled_chat) }
