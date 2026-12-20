package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import io.zer0.ai.core.OAuthConfig
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.auth.OAuthManager
import io.zer0.muse.connector.ConnectorAccessStore
import io.zer0.muse.connector.ConnectorConfig
import io.zer0.muse.connector.isFeishuDocumentOrigin
import io.zer0.muse.connector.ConnectorStore
import io.zer0.muse.connector.connectorApiOrigin
import io.zer0.muse.connector.parseConnectorApiOriginInput
import io.zer0.muse.connector.validConnectorEndpoint
import io.zer0.muse.ui.channel.Ui106ChannelsAction
import io.zer0.muse.ui.channel.Ui106ChannelsHeading
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.findActivity
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import kotlinx.coroutines.launch

internal const val CONNECTOR_API_ORIGIN_FIELD_TAG = "connector-api-origin-field"

/**
 * v1.0.92: OAuth 连接器页 — 连接外部服务(通用 OAuth2)。
 *
 * 作用:为后续"数据接入类"功能(日历/笔记/代码托管等)提供统一的授权通道;
 * 授权走系统浏览器 + Deep Link 回调,凭证由 OAuthManager 加密保存。
 */
@Composable
fun ConnectorSettingsPage(onBack: () -> Unit, onOpenChannels: (() -> Unit)? = null) {
    val context = LocalContext.current
    val localizedResources by rememberUpdatedState(LocalResources.current)
    val scope = rememberCoroutineScope()
    val store = remember { ConnectorStore(context.applicationContext) }
    val accessStore = remember { ConnectorAccessStore(context.applicationContext) }
    val access = rememberConnectorAccess(accessStore)
    var connectors by remember { mutableStateOf<List<ConnectorConfig>>(emptyList()) }
    var configError by remember { mutableStateOf(false) }
    var ready by remember { mutableStateOf(false) }
    var reload by remember { mutableStateOf(0) }
    var saving by remember { mutableStateOf(false) }
    var showAdd by remember { mutableStateOf(false) }
    var editTarget by remember { mutableStateOf<ConnectorConfig?>(null) }
    var deleteTarget by remember { mutableStateOf<ConnectorConfig?>(null) }
    var disconnectTarget by remember { mutableStateOf<ConnectorConfig?>(null) }
    var authorizing by remember { mutableStateOf<Set<String>>(emptySet()) }
    var authorized by remember { mutableStateOf<Set<String>>(emptySet()) }
    var authorizationChecked by remember { mutableStateOf<Set<String>>(emptySet()) }
    var expandedId by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(reload) {
        configError = false
        val loaded = store.loadOrNull(retryCleanup = false)
        configError = loaded == null
        ready = loaded != null
        connectors = loaded.orEmpty()
        if (loaded != null) store.cleanupRetired()
    }

    LaunchedEffect(connectors) {
        val keys = connectors.map { it.credentialId }
        authorized = keys.filter { OAuthManager.getStoredToken(it) != null }.toSet()
        authorizationChecked = keys.toSet()
    }

    fun commit(updated: List<ConnectorConfig>) {
        if (!ready || saving) return
        val before = connectors
        saving = true
        scope.launch {
            resultOf { store.save(updated, before) }
                .onSuccess {
                    connectors = it
                    showAdd = false
                    editTarget = null
                    deleteTarget = null
                }
                .onError { _, _ -> MuseToast.show(context.getString(R.string.common_save_failed)) }
            saving = false
        }
    }

    SettingsSubPageScaffold(
        title = stringResource(SettingsDirectory.title(SettingsEntryId.CONNECTOR)),
        onBack = onBack,
        headerActions = {
            MuseTactileButton(
                icon = MuseIcons.plus,
                contentDescription = stringResource(R.string.connector_add),
                enabled = ready && !saving,
                onClick = { showAdd = true },
            )
        },
    ) {
        if (!ready && !configError) {
            item(key = "loading") {
                Box(Modifier.fillMaxWidth().padding(MusePaddings.sectionGap), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(modifier = Modifier.size(MuseIconSizes.iconMedium))
                }
            }
        }
        if (configError) {
            item(key = "error") {
                Text(
                    text = stringResource(R.string.connector_read_failed),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(vertical = MusePaddings.cardGap),
                )
            }
            item(key = "retry") {
                Ui106ChannelsAction(text = stringResource(R.string.common_retry), onClick = { reload++ })
            }
        }
        if (ready) {
            item(key = "authorization_heading") {
                Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                    Ui106ChannelsHeading(stringResource(R.string.ui106_channels_app_authorization))
                    Text(
                        text = stringResource(R.string.ui106_channels_connector_purpose),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        connectors.forEach { cfg ->
            item(key = cfg.id) {
                ConnectorRow(
                    config = cfg,
                    authorizationActive = cfg.credentialId in authorized,
                    authorizationInProgress = cfg.credentialId in authorizing,
                    checked = cfg.credentialId in authorizationChecked,
                    expanded = cfg.id == expandedId,
                    onExpand = { expandedId = if (expandedId == cfg.id) null else cfg.id },
                    enabled = !saving,
                    onConnect = {
                        val activity = context.findActivity()
                        if (invalidConnectorField(cfg.authorizeUrl, cfg.tokenUrl, cfg.clientId, cfg.apiOrigin) != null) {
                            editTarget = cfg
                        } else if (activity == null) {
                            MuseToast.show(
                                context.getString(
                                    R.string.connector_connect_failed,
                                    context.getString(R.string.connector_error_activity_unavailable),
                                ),
                            )
                        } else {
                            authorizing = authorizing + cfg.credentialId
                            scope.launch {
                                val oauthConfig = OAuthConfig(
                                    clientId = cfg.clientId,
                                    clientSecret = cfg.clientSecret.takeIf { it.isNotBlank() },
                                    authorizeUrl = cfg.authorizeUrl,
                                    tokenUrl = cfg.tokenUrl,
                                    redirectUri = "io.zer0.muse://oauth/callback",
                                    scope = cfg.scope,
                                )
                                try {
                                    OAuthManager.launchAuthorizationCodeFlow(
                                        activity = activity,
                                        config = oauthConfig,
                                        providerId = cfg.credentialId,
                                        persistIfCurrent = { persist ->
                                            checkNotNull(OAuthManager.secureStoreOrNull())
                                            store.persistIfCurrent(cfg, persist)
                                        },
                                    ).fold(
                                        onSuccess = {
                                            if (store.isCurrent(cfg)) {
                                                authorized = authorized + cfg.credentialId
                                                MuseToast.show(
                                                    context.getString(
                                                        R.string.connector_connect_success,
                                                        cfg.name.ifBlank { cfg.id },
                                                    ),
                                                )
                                            }
                                        },
                                        onFailure = {
                                            if (store.isCurrent(
                                                    cfg,
                                                )
                                            ) {
                                                MuseToast.show(context.getString(R.string.connector_auth_failed))
                                            }
                                        },
                                    )
                                } finally {
                                    authorizing = authorizing - cfg.credentialId
                                }
                            }
                        }
                    },
                    onDisconnect = { disconnectTarget = cfg },
                    onEdit = { editTarget = cfg },
                    onDelete = { deleteTarget = cfg },
                )
                if (cfg.id == expandedId) {
                    ConnectorCallHistory(access, cfg.id)
                    if (isFeishuDocumentOrigin(connectorApiOrigin(cfg.apiOrigin, cfg.tokenUrl))) {
                        ConnectorDocumentScope(
                            config = cfg,
                            enabled = !saving,
                            canAdd = cfg.credentialId in authorized,
                            onChange = { change ->
                                check(!saving)
                                saving = true
                                try {
                                    connectors = store.updateDocumentGrants(cfg, change)
                                } finally {
                                    saving = false
                                }
                            },
                        )
                    }
                }
            }
        }

        if (ready) {
            item(key = "local_connector") {
                LocalFileConnector(accessStore, access)
            }
            item(key = "local_connector_history") {
                ConnectorCallHistory(access, ConnectorAccessStore.LOCAL_AUDIT_ID)
            }
            if (onOpenChannels != null) {
                item(key = "related_channels") {
                    CardGroup {
                        navigationItem(
                            title = stringResource(SettingsDirectory.title(SettingsEntryId.CHANNEL)),
                            onClick = onOpenChannels,
                        )
                    }
                }
            }
        }
        if (ready && connectors.isEmpty()) {
            item(key = "empty") {
                Text(
                    text = stringResource(R.string.connector_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = MusePaddings.cardGap),
                )
            }
        }

    }

    if (showAdd || editTarget != null) {
        ConnectorEditDialog(
            initial = editTarget,
            saving = saving,
            onDismiss = {
                showAdd = false
                editTarget = null
            },
            onSave = { cfg ->
                commit(if (editTarget == null) connectors + cfg else connectors.map { if (it.id == cfg.id) cfg else it })
            },
        )
    }

    deleteTarget?.let { cfg ->
        MuseDialog(
            onDismissRequest = { if (!saving) deleteTarget = null },
            title = stringResource(R.string.settings141_scope_delete_connector),
            content = { Text(stringResource(R.string.settings141_scope_delete_connector_effect, cfg.name.ifBlank { cfg.id })) },
            confirmText = stringResource(R.string.settings141_scope_delete_connector),
            destructive = true,
            confirmEnabled = !saving,
            onConfirm = { commit(connectors.filterNot { it.id == cfg.id }) },
            dismissText = if (saving) null else stringResource(R.string.common_cancel),
            onDismiss = { if (!saving) deleteTarget = null },
        )
    }

    disconnectTarget?.let { cfg ->
        MuseDialog(
            onDismissRequest = { if (!saving) disconnectTarget = null },
            title = stringResource(R.string.settings141_scope_disconnect, cfg.name.ifBlank { cfg.id }),
            content = { Text(stringResource(R.string.connector_disconnect_local_effect)) },
            confirmText = stringResource(R.string.connector_disconnect),
            destructive = true,
            confirmEnabled = !saving,
            onConfirm = {
                saving = true
                scope.launch {
                    val disconnected = resultOf { store.disconnect(cfg) }
                        .onSuccess {
                            connectors = it
                            authorized = authorized - cfg.credentialId
                            disconnectTarget = null
                        }
                        .onError { _, _ -> MuseToast.show(localizedResources.getString(R.string.common_save_failed)) }
                        .getOrNull()
                    saving = false
                    if (disconnected != null) store.cleanupRetired()
                }
            },
            dismissText = if (saving) null else stringResource(R.string.common_cancel),
            onDismiss = { if (!saving) disconnectTarget = null },
        )
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun ConnectorRow(
    config: ConnectorConfig,
    authorizationActive: Boolean,
    authorizationInProgress: Boolean,
    checked: Boolean,
    expanded: Boolean,
    onExpand: () -> Unit,
    enabled: Boolean,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val status = stringResource(
        when {
            authorizationInProgress || !checked -> R.string.ui106_channels_checking_authorization
            authorizationActive -> R.string.ui106_channels_authorization_saved
            else -> R.string.ui106_channels_authorization_required
        },
    )
    CardGroup {
        navigationItem(
            title = config.name.ifBlank { stringResource(R.string.connector_page_title) },
            subtitle = status,
            icon = MuseIcons.link,
            expanded = expanded,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            titleMaxLines = 2,
            onClick = onExpand,
        )
        if (expanded) {
            content {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                    verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                ) {
                    Text(
                        text = stringResource(R.string.ui106_channels_requested_scope),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = config.scope.ifBlank { stringResource(R.string.ui106_channels_provider_scope) },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                        Ui106ChannelsAction(
                            text = stringResource(
                                if (authorizationActive) R.string.ui106_channels_authorize_again else R.string.connector_connect,
                            ),
                            onClick = onConnect,
                            enabled = enabled && checked && !authorizationInProgress,
                        )
                        Ui106ChannelsAction(
                            text = stringResource(R.string.common_edit),
                            onClick = onEdit,
                            enabled = enabled,
                        )
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                        if (authorizationActive || authorizationInProgress) {
                            Ui106ChannelsAction(
                                text = stringResource(R.string.connector_disconnect),
                                onClick = onDisconnect,
                                enabled = enabled,
                                destructive = true,
                            )
                        }
                        Ui106ChannelsAction(
                            text = stringResource(R.string.common_delete),
                            onClick = onDelete,
                            enabled = enabled,
                            destructive = true,
                        )
                    }
                }
            }
        }
    }
}

/** 添加/编辑连接器对话框。 */
@Composable
internal fun ConnectorEditDialog(
    initial: ConnectorConfig?,
    onDismiss: () -> Unit,
    saving: Boolean = false,
    onSave: (ConnectorConfig) -> Unit,
) {
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var authorizeUrl by remember { mutableStateOf(initial?.authorizeUrl.orEmpty()) }
    var tokenUrl by remember { mutableStateOf(initial?.tokenUrl.orEmpty()) }
    var apiOrigin by remember { mutableStateOf(initial?.apiOrigin.orEmpty()) }
    var invalid by remember { mutableStateOf<ConnectorField?>(null) }
    val apiOriginInvalid = invalid == ConnectorField.ORIGIN
    var scopeText by remember { mutableStateOf(initial?.scope.orEmpty()) }
    var clientId by remember { mutableStateOf(initial?.clientId.orEmpty()) }
    var clientSecret by remember { mutableStateOf(initial?.clientSecret.orEmpty()) }
    val errorPosition = remember { BringIntoViewRequester() }
    val fallbackOrigin = remember(tokenUrl) { connectorApiOrigin("", tokenUrl)?.toString()?.removeSuffix("/") }

    LaunchedEffect(invalid) {
        if (invalid != null) errorPosition.bringIntoView()
    }

    MuseDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = if (initial == null) {
            stringResource(R.string.connector_add)
        } else {
            stringResource(R.string.settings141_scope_edit_connector, initial.name.ifBlank { initial.id })
        },
        properties = DialogProperties(
            securePolicy = SecureFlagPolicy.SecureOn,
            decorFitsSystemWindows = false,
            usePlatformDefaultWidth = false,
        ),
        content = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.auxGap),
            ) {
                MuseTextField(
                    enabled = !saving,
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.common_name)) },
                )
                MuseTextField(
                    enabled = !saving,
                    value = authorizeUrl,
                    onValueChange = {
                        authorizeUrl = it
                        invalid = null
                    },
                    modifier = if (invalid == ConnectorField.AUTHORIZE) Modifier.bringIntoViewRequester(errorPosition) else Modifier,
                    isError = invalid == ConnectorField.AUTHORIZE,
                    supportingText = if (invalid == ConnectorField.AUTHORIZE) {
                        { Text(stringResource(R.string.connector_endpoint_invalid)) }
                    } else {
                        null
                    },
                    label = { Text(stringResource(R.string.connector_field_authorize)) },
                )
                MuseTextField(
                    enabled = !saving,
                    value = tokenUrl,
                    onValueChange = {
                        if (it.trim() != tokenUrl.trim()) clientSecret = ""
                        tokenUrl = it
                        invalid = null
                    },
                    modifier = if (invalid == ConnectorField.TOKEN) Modifier.bringIntoViewRequester(errorPosition) else Modifier,
                    isError = invalid == ConnectorField.TOKEN,
                    supportingText = if (invalid == ConnectorField.TOKEN) {
                        { Text(stringResource(R.string.connector_endpoint_invalid)) }
                    } else {
                        null
                    },
                    label = { Text(stringResource(R.string.connector_field_token)) },
                )
                MuseTextField(
                    enabled = !saving,
                    value = apiOrigin,
                    onValueChange = {
                        apiOrigin = it
                        invalid = null
                    },
                    modifier = Modifier.fillMaxWidth()
                        .then(if (apiOriginInvalid) Modifier.bringIntoViewRequester(errorPosition) else Modifier)
                        .testTag(CONNECTOR_API_ORIGIN_FIELD_TAG),
                    label = { Text(stringResource(R.string.connector_field_api_origin)) },
                    supportingText = {
                        Text(
                            when {
                                apiOriginInvalid -> stringResource(R.string.connector_api_origin_invalid)
                                fallbackOrigin != null -> stringResource(R.string.connector_api_origin_fallback, fallbackOrigin)
                                else -> stringResource(R.string.connector_api_origin_fallback_token)
                            },
                        )
                    },
                    isError = apiOriginInvalid,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    singleLine = true,
                )
                MuseTextField(
                    enabled = !saving,
                    value = scopeText,
                    onValueChange = { scopeText = it },
                    label = { Text(stringResource(R.string.connector_field_scope)) },
                )
                MuseTextField(
                    enabled = !saving,
                    value = clientId,
                    onValueChange = {
                        if (it.trim() != clientId.trim()) clientSecret = ""
                        clientId = it
                        invalid = null
                    },
                    modifier = if (invalid == ConnectorField.CLIENT) Modifier.bringIntoViewRequester(errorPosition) else Modifier,
                    isError = invalid == ConnectorField.CLIENT,
                    supportingText = if (invalid == ConnectorField.CLIENT) {
                        { Text(stringResource(R.string.connector_client_required)) }
                    } else {
                        null
                    },
                    label = { Text(stringResource(R.string.connector_field_client_id)) },
                )
                MuseTextField(
                    enabled = !saving,
                    value = clientSecret,
                    onValueChange = { clientSecret = it },
                    label = { Text(stringResource(R.string.connector_field_client_secret)) },
                    visualTransformation = PasswordVisualTransformation(),
                )
            }
        },
        confirmText = stringResource(R.string.common_save),
        confirmEnabled = !saving,
        onConfirm = save@{
            val origin = parseConnectorApiOriginInput(apiOrigin)
            invalid = invalidConnectorField(authorizeUrl, tokenUrl, clientId, apiOrigin)
            if (invalid != null) return@save
            onSave(
                ConnectorConfig(
                    id = initial?.id ?: ("cn_" + java.util.UUID.randomUUID()),
                    name = name.trim(),
                    authorizeUrl = authorizeUrl.trim(),
                    tokenUrl = tokenUrl.trim(),
                    scope = scopeText.trim(),
                    clientId = clientId.trim(),
                    clientSecret = clientSecret.trim(),
                    createdAt = initial?.createdAt ?: System.currentTimeMillis(),
                    apiOrigin = origin?.toString()?.removeSuffix("/").orEmpty(),
                ),
            )
        },
        dismissText = if (saving) null else stringResource(R.string.common_cancel),
        onDismiss = { if (!saving) onDismiss() },
    )
}

internal enum class ConnectorField { AUTHORIZE, TOKEN, CLIENT, ORIGIN }

internal fun invalidConnectorField(authorizeUrl: String, tokenUrl: String, clientId: String, apiOrigin: String): ConnectorField? {
    if (!validConnectorEndpoint(authorizeUrl)) return ConnectorField.AUTHORIZE
    if (!validConnectorEndpoint(tokenUrl)) return ConnectorField.TOKEN
    if (apiOrigin.isNotBlank() && parseConnectorApiOriginInput(apiOrigin) == null) return ConnectorField.ORIGIN
    if (clientId.isBlank()) return ConnectorField.CLIENT
    return null
}
