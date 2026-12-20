package io.zer0.muse.ui.settings

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.channel.Ui106ChannelsHeading
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.actionItem
import io.zer0.muse.ui.common.surface.destructiveItem
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.web.WebServer
import io.zer0.muse.web.WebServerConfig
import io.zer0.muse.web.a2a.A2aConnection
import io.zer0.muse.web.a2a.PhoneTaskAccess
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import io.zer0.muse.data.primaryLocale

/** 访问地址与 PIN 需要「一眼看到」的信息快照，组合成一屏之内的展示单元。 */
private data class WebAccessSnapshot(
    /** 服务真实运行状态（取自 WebServer，不看配置里的 enabled）。 */
    val running: Boolean,
    val loaded: Boolean,
    /** 实际监听端口；服务未运行时为配置端口。 */
    val port: Int,
    /** 最近一次启动失败原因。 */
    val lastError: String?,
    /** 当前可用访问地址。 */
    val address: WebAccessAddress,
    /** 当前 6 位 PIN；未生成时为空串。 */
    val pin: String,
)

@Composable
fun WebAccessPage(onBack: () -> Unit) {
    val settings: SettingsRepository = koinInject()
    val webServer: WebServer = koinInject()
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val scope = rememberCoroutineScope()
    val loadedConfig by settings.webServerConfigFlow.collectAsStateWithLifecycle(initialValue = null)
    val config = loadedConfig ?: WebServerConfig()
    var applying by remember { mutableStateOf(false) }
    var confirmPin by remember { mutableStateOf(false) }
    var confirmLan by rememberSaveable { mutableStateOf(false) }
    var showPin by remember { mutableStateOf(false) }
    val isRunning by webServer.isRunning.collectAsStateWithLifecycle(initialValue = false)
    val lastError by webServer.lastError.collectAsStateWithLifecycle(initialValue = null)
    // 端口以服务端实际监听为准：配置里的端口要等服务重启后才生效
    val port = webServer.status().port.takeIf { it > 0 } ?: config.port
    val addresses = remember(context, config.allowLan) {
        if (config.allowLan) observeLanAddresses(context) else flowOf(null)
    }
    val lanIp by addresses.collectAsStateWithLifecycle(initialValue = null)
    val snapshot = WebAccessSnapshot(
        running = isRunning,
        loaded = loadedConfig != null,
        port = port,
        lastError = lastError,
        address = resolveWebAccessAddress(config.allowLan, lanIp, port, config.httpsEnabled),
        pin = config.pin,
    )

    fun applyChange(regenerate: Boolean = false, change: (WebServerConfig) -> WebServerConfig) {
        if (loadedConfig == null || applying) return
        applying = true
        scope.launch {
            try {
                resultOf {
                    webServer.updateConfig(change)
                }.onSuccess { applied ->
                    when {
                        !applied && regenerate -> MuseToast.show(localizedResources.getString(R.string.remote_pin_restart_failed), 3500)
                        !applied -> MuseToast.show(
                            localizedResources.getString(R.string.settings_web_status_failed, webServer.lastError.value.orEmpty()),
                            3500,
                        )
                        regenerate -> MuseToast.show(
                            localizedResources.getString(R.string.ui106_channels_pin_updated),
                            3500,
                        )
                        else -> Unit
                    }
                }.onError { _, t -> MuseToast.show(localizedResources.getString(R.string.settings_web_failed, t?.message)) }
            } finally {
                applying = false
            }
        }
    }

    if (confirmLan) {
        MuseDialog(
            title = stringResource(R.string.settings_web_access_lan),
            content = { Text(stringResource(R.string.ui107_connectors_lan_effect)) },
            confirmText = stringResource(R.string.ui107_connectors_enable),
            confirmEnabled = !applying && loadedConfig != null,
            dismissText = stringResource(R.string.common_cancel),
            onDismissRequest = { confirmLan = false },
            onDismiss = { confirmLan = false },
            onConfirm = {
                confirmLan = false
                applyChange { it.copy(allowLan = true) }
            },
        )
    }

    if (confirmPin) {
        MuseDialog(
            title = stringResource(R.string.settings_web_regenerate_pin),
            content = { Text(stringResource(R.string.remote_pin_consequence)) },
            confirmText = stringResource(R.string.settings_web_regenerate_pin),
            confirmEnabled = !applying && loadedConfig != null,
            onDismissRequest = { confirmPin = false },
            onDismiss = { confirmPin = false },
            destructive = true,
            onConfirm = {
                confirmPin = false
                applyChange(regenerate = true) { it.withNewPin() }
            },
        )
    }

    if (showPin && loadedConfig != null) {
        MuseDialog(
            title = stringResource(R.string.connection_service_pin),
            properties = DialogProperties(
                securePolicy = SecureFlagPolicy.SecureOn,
                decorFitsSystemWindows = false,
                usePlatformDefaultWidth = false,
            ),
            onDismissRequest = { showPin = false },
            dismissText = stringResource(R.string.common_close),
            onDismiss = { showPin = false },
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                    WebAccessValueRow(
                        label = stringResource(R.string.ui106_channels_pairing_code),
                        value = snapshot.pin.ifBlank { stringResource(R.string.settings_web_pin_not_set) },
                        faded = snapshot.pin.isBlank(),
                        onCopy = null,
                        copyDescription = stringResource(R.string.settings_web_copy_pin),
                    )
                    if (config.allowLan) {
                        Text(
                            text = stringResource(R.string.ui106_channels_pin_trusted_devices),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    MuseTextAction(
                        text = stringResource(R.string.settings_web_regenerate_pin),
                        enabled = !applying,
                        onClick = {
                            showPin = false
                            confirmPin = true
                        },
                    )
                }
            },
            confirmText = stringResource(R.string.settings_web_copy_pin),
            confirmEnabled = !applying && snapshot.pin.isNotBlank(),
            onConfirm = {
                resultOf {
                    copyToClipboard(
                        context,
                        localizedResources.getString(R.string.connection_service_pin),
                        snapshot.pin,
                        sensitive = true,
                    )
                }.onSuccess {
                    MuseToast.show(localizedResources.getString(R.string.ui106_channels_pin_copied))
                }.onError { _, error ->
                    Logger.w("WebAccess", "Unable to copy pairing code: ${error?.javaClass?.simpleName}")
                    MuseToast.show(localizedResources.getString(R.string.ui106_channels_copy_failed))
                }
            },
        )
    }

    SettingsSubPageScaffold(title = stringResource(R.string.settings_nav_device_service), onBack = onBack) {
        item(key = "web_access_hero") {
            WebAccessHeroCard(
                snapshot = snapshot,
                onCopyAddress = {
                    scope.launch {
                        resultOf {
                            val latest = settings.webServerConfigFlow.first()
                            val activePort = webServer.status().port.takeIf { it > 0 } ?: latest.port
                            val url = withContext(Dispatchers.IO) { latest.currentAddress(activePort).url }
                            if (url == null) {
                                MuseToast.show(localizedResources.getString(R.string.settings_web_access_no_ip))
                            } else {
                                copyToClipboard(context, localizedResources.getString(R.string.settings_web_access_address), url)
                                MuseToast.show(localizedResources.getString(R.string.settings_web_address_copied, url))
                            }
                        }.onError { _, t -> MuseToast.show(localizedResources.getString(R.string.settings_web_failed, t?.message)) }
                    }
                },
            )
        }
        item(key = "web_access_switches") {
            WebAccessSwitchGroup(
                config = config,
                enabled = loadedConfig != null && !applying,
                onToggleEnabled = { enabled -> applyChange { it.copy(enabled = enabled) } },
                onToggleLan = { allow ->
                    if (allow) confirmLan = true else applyChange { it.copy(allowLan = false) }
                },
                pinSet = snapshot.pin.isNotBlank(),
                onOpenPin = { showPin = true },
            )
        }
        item(key = "a2a_connections") {
            A2aConnectionsGroup(webServer)
        }
        item(key = "a2a_phone_tasks") {
            A2aPhoneTaskApprovals(webServer, isRunning)
        }
        item(key = "a2a_workflow_runs") {
            A2aWorkflowRuns(webServer)
        }
    }
}

@Composable
private fun A2aConnectionsGroup(server: WebServer) {
    val localizedResources = LocalResources.current
    val scope = rememberCoroutineScope()
    var attempt by remember { mutableStateOf(0) }
    var loadFailed by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<A2aConnection?>(null) }
    var revoking by remember { mutableStateOf(false) }
    var pendingAccess by remember { mutableStateOf<Pair<A2aConnection, PhoneTaskAccess>?>(null) }
    var updatingAccess by remember { mutableStateOf<String?>(null) }
    var expandedConnection by rememberSaveable { mutableStateOf<String?>(null) }
    val connectionsFlow = remember(server, attempt) {
        server.a2aConnections.catch { error ->
            Logger.w("A2aConnections", "Unable to read connections: ${error.javaClass.simpleName}")
            loadFailed = true
        }
    }
    val connections by connectionsFlow.collectAsStateWithLifecycle(initialValue = null)
    if (connections == null && !loadFailed) return

    fun updateAccess(connection: A2aConnection, access: PhoneTaskAccess, enabled: Boolean) {
        if (updatingAccess != null || revoking) return
        updatingAccess = connection.id
        scope.launch {
            try {
                resultOf { server.setA2aPhoneTaskAccess(connection.id, enabled, access) }
                    .onSuccess { changed ->
                        if (!changed) MuseToast.show(localizedResources.getString(R.string.a2a_phone_task_unavailable))
                    }
                    .onError { _, error ->
                        Logger.w("A2aConnections", "Unable to update phone task access", error)
                        MuseToast.show(localizedResources.getString(R.string.a2a_phone_access_failed))
                    }
            } finally {
                updatingAccess = null
            }
        }
    }

    CardGroup(title = { Text(stringResource(R.string.a2a_connections_title)) }) {
        when {
            loadFailed -> {
                item(headlineContent = { Text(stringResource(R.string.a2a_connections_load_failed)) })
                actionItem(stringResource(R.string.common_retry), onClick = {
                    loadFailed = false
                    attempt++
                })
            }
            connections.isNullOrEmpty() -> item(headlineContent = { Text(stringResource(R.string.a2a_connections_empty)) })
            else -> for (connection in connections.orEmpty()) {
                val expiry = DateFormat.getDateTimeInstance(
                    DateFormat.SHORT,
                    DateFormat.SHORT,
                    LocalConfiguration.current.primaryLocale(),
                ).format(Date(connection.expiresAt))
                val expanded = expandedConnection == connection.id
                navigationItem(
                    key = connection.id,
                    title = a2aConnectionName(connection),
                    subtitle = stringResource(R.string.a2a_connection_expires, expiry),
                    expanded = expanded,
                    icon = MuseIcons.link,
                    titleMaxLines = 2,
                    onClick = { expandedConnection = if (expanded) null else connection.id },
                )
                if (!expanded) continue
                val accessTime = connection.lastAccessAt?.let { time ->
                    DateFormat.getDateTimeInstance(
                        DateFormat.SHORT, DateFormat.SHORT, LocalConfiguration.current.primaryLocale(),
                    ).format(Date(time))
                }
                item(
                    headlineContent = { Text(stringResource(R.string.ui107_connectors_last_access)) },
                    supportingContent = { Text(accessTime ?: stringResource(R.string.ui107_connectors_no_access)) },
                )
                for (access in PhoneTaskAccess.entries) {
                    switchItem(
                        key = "phone-access:${connection.id}:${access.name}",
                        title = stringResource(access.label()),
                        checked = connection.grantFor(access) != null,
                        enabled = updatingAccess == null && !revoking,
                        onCheckedChange = { enabled ->
                            if (enabled) pendingAccess = connection to access else updateAccess(connection, access, false)
                        },
                    )
                }
                destructiveItem(
                    key = "revoke:${connection.id}",
                    title = stringResource(R.string.a2a_connection_revoke),
                    enabled = !revoking,
                    onClick = { pending = connection },
                )
            }
        }
    }

    pendingAccess?.let { (connection, access) ->
        MuseDialog(
            title = stringResource(access.label()),
            content = { Text(stringResource(R.string.ui107_connectors_phone_access_effect, a2aConnectionName(connection))) },
            confirmText = stringResource(R.string.ui107_connectors_enable),
            dismissText = stringResource(R.string.common_cancel),
            onDismissRequest = { pendingAccess = null },
            onDismiss = { pendingAccess = null },
            onConfirm = {
                pendingAccess = null
                updateAccess(connection, access, true)
            },
        )
    }

    pending?.let { connection ->
        val dismiss = { if (!revoking) pending = null }
        MuseDialog(
            title = stringResource(R.string.a2a_connection_revoke_title, a2aConnectionName(connection)),
            content = { Text(stringResource(R.string.a2a_connection_revoke_effect)) },
            confirmText = stringResource(R.string.a2a_connection_revoke),
            confirmEnabled = !revoking,
            onDismissRequest = dismiss,
            onDismiss = dismiss,
            destructive = true,
            onConfirm = {
                revoking = true
                scope.launch {
                    try {
                        resultOf { server.revokeA2aConnection(connection.id) }
                            .onSuccess { pending = null }
                            .onError { _, error ->
                                Logger.w("A2aConnections", "Unable to revoke connection: ${error?.javaClass?.simpleName}")
                                MuseToast.show(localizedResources.getString(R.string.a2a_connection_revoke_failed))
                            }
                    } finally {
                        revoking = false
                    }
                }
            },
        )
    }
}

@Composable
private fun PhoneTaskAccess.label(): Int = when (this) {
    PhoneTaskAccess.APP_LAUNCH -> R.string.a2a_phone_access
    PhoneTaskAccess.WORKFLOW_RESULT -> R.string.a2a_workflow_share_access
    PhoneTaskAccess.WORKFLOW_RUN -> R.string.a2a_workflow_run_access
}

@Composable
internal fun a2aConnectionName(connection: A2aConnection): String = if (connection.name.isBlank()) {
    stringResource(R.string.a2a_connection_unnamed, connection.shortId)
} else {
    stringResource(R.string.a2a_connection_named, connection.name, connection.shortId)
}

/** 连接服务的状态和凭据。 */
@Composable
private fun WebAccessHeroCard(snapshot: WebAccessSnapshot, onCopyAddress: () -> Unit) {
    val url = snapshot.address.url
    CardGroup {
        content {
            Column(
                modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            ) {
                if (!snapshot.loaded) {
                    CircularProgressIndicator(modifier = Modifier.size(MuseIconSizes.iconMedium))
                    return@Column
                }
                Text(
                    text = when {
                        snapshot.running -> stringResource(R.string.settings_web_status_running, snapshot.port)
                        snapshot.lastError != null -> stringResource(R.string.settings_web_status_failed, snapshot.lastError)
                        else -> stringResource(R.string.settings_web_not_running)
                    },
                    style = MaterialTheme.typography.titleMedium,
                    color = if (snapshot.lastError != null && !snapshot.running) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                if (snapshot.running) {
                    Text(
                        text = stringResource(
                            if (snapshot.address.localOnly) R.string.settings_web_access_lan_off
                            else R.string.connection_service_lan_on,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                WebAccessValueRow(
                    label = stringResource(R.string.settings_web_access_address),
                    value = url ?: stringResource(R.string.settings_web_access_no_ip),
                    faded = url == null,
                    onCopy = onCopyAddress.takeIf { url != null },
                    copyDescription = stringResource(R.string.settings_web_copy_address),
                )
            }
        }
    }
}

/** 「标签 - 值 + 复制按钮」一行；值为空时用淡色提示文案而不是留白。 */
@Composable
private fun WebAccessValueRow(label: String, value: String, faded: Boolean, onCopy: (() -> Unit)?, copyDescription: String) {
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                color = if (faded) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (onCopy != null) {
                Spacer(modifier = Modifier.width(MuseSpacing.xs))
                MuseTactileButton(
                    icon = MuseIcons.copy,
                    onClick = onCopy,
                    contentDescription = copyDescription,
                    tint = MaterialTheme.colorScheme.onSurface,
                    iconSize = MuseIconSizes.iconMedium,
                )
            }
        }
    }
}

/** 启用开关、局域网开关、PIN 重新生成三行。 */
@Composable
private fun WebAccessSwitchGroup(
    config: WebServerConfig,
    enabled: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onToggleLan: (Boolean) -> Unit,
    pinSet: Boolean,
    onOpenPin: () -> Unit,
) {
    CardGroup(title = { Ui106ChannelsHeading(stringResource(R.string.ui106_channels_access_scope)) }) {
        switchItem(
            key = "web_access_enabled",
            enabled = enabled,
            title = stringResource(R.string.connection_service_enable),
            checked = config.enabled,
            onCheckedChange = onToggleEnabled,
            leadingContent = {
                Icon(
                    imageVector = MuseIcons.router,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(MuseIconSizes.iconMedium),
                )
            },
        )
        switchItem(
            key = "web_access_lan",
            enabled = enabled,
            title = stringResource(R.string.settings_web_access_lan),
            subtitle = if (config.allowLan) {
                stringResource(R.string.connection_service_lan_on)
            } else {
                stringResource(R.string.settings_web_access_lan_off)
            },
            checked = config.allowLan,
            onCheckedChange = onToggleLan,
            leadingContent = {
                Icon(
                    imageVector = MuseIcons.wifi,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(MuseIconSizes.iconMedium),
                )
            },
        )
        navigationItem(
            key = "web_access_regenerate_pin",
            enabled = enabled,
            title = stringResource(R.string.connection_service_pin),
            subtitle = stringResource(
                if (pinSet) R.string.ui106_channels_pin_hidden else R.string.settings_web_pin_not_set,
            ),
            icon = MuseIcons.lock,
            onClick = onOpenPin,
        )
    }
}

/** 写入剪贴板；标签只用于系统剪贴板条目的可读描述。 */
private fun copyToClipboard(context: Context, label: String, value: String, sensitive: Boolean = false) {
    val clipboard = checkNotNull(context.getSystemService(ClipboardManager::class.java))
    val clip = ClipData.newPlainText(label, value)
    if (sensitive) {
        clip.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
    }
    clipboard.setPrimaryClip(clip)
}
