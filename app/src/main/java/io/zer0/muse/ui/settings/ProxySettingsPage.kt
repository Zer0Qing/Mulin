package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.ProxyConfig
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MusePropertyOptions
import io.zer0.muse.ui.common.form.MuseSecretTextField
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/**
 * 全局网络代理设置页。
 *
 * 支持 HTTP / SOCKS5 代理，可配置主机、端口、用户名与密码。
 * 代理走动态 ProxySelector，保存后新连接立即生效。
 */
@Composable
@Suppress("LongMethod")
fun ProxySettingsPage(onBack: () -> Unit) {
    val settings: SettingsRepository = koinInject()
    val loaded by settings.proxyConfigFlow.collectAsStateWithLifecycle(initialValue = null)
    val proxyConfig = loaded
    if (proxyConfig == null) {
        SettingsSubPageScaffold(title = stringResource(R.string.proxy_title), onBack = onBack) {
            item { io.zer0.muse.ui.common.state.MuseLoadingState() }
        }
        return
    }
    val invalidProxy = stringResource(R.string.proxy_test_invalid_config)
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current

    // 本地草稿：口令不进 saved state（部分 ROM 会落盘），其余字段仍走 rememberSaveable 保草稿。
    var enabled by rememberSaveable(proxyConfig.enabled) { mutableStateOf(proxyConfig.enabled) }
    var type by rememberSaveable(proxyConfig.type) { mutableStateOf(proxyConfig.type) }
    var host by rememberSaveable(proxyConfig.host) { mutableStateOf(proxyConfig.host) }
    var portText by rememberSaveable(proxyConfig.port) { mutableStateOf(proxyConfig.port.toString()) }
    var username by rememberSaveable(proxyConfig.username) { mutableStateOf(proxyConfig.username) }
    var password by remember(proxyConfig.password) { mutableStateOf(proxyConfig.password) }
    var bypass by rememberSaveable(proxyConfig.bypassHosts) { mutableStateOf(proxyConfig.bypassHosts) }
    var saving by remember { mutableStateOf(false) }
    var connectionExpanded by rememberSaveable { mutableStateOf(proxyConfig.enabled) }
    var advancedExpanded by rememberSaveable { mutableStateOf(false) }
    var attemptedSave by remember { mutableStateOf(false) }

    val proxyTypes = listOf(
        "HTTP" to stringResource(R.string.proxy_type_http),
        "SOCKS5" to stringResource(R.string.proxy_type_socks5),
    )
    val proxySavedText = stringResource(R.string.proxy_saved_needs_restart)
    val saveFailureText = stringResource(R.string.common_save_failed)

    // 表单是否有未保存改动：返回时提示，避免改了一堆参数直接退出去。
    val dirty = enabled != proxyConfig.enabled ||
        type != proxyConfig.type ||
        host != proxyConfig.host ||
        portText != proxyConfig.port.toString() ||
        username != proxyConfig.username ||
        password != proxyConfig.password ||
        bypass != proxyConfig.bypassHosts

    fun save() {
        if (saving) return
        val port = parseProxyPort(portText)
        if (port == null || (enabled && host.isBlank())) {
            attemptedSave = true
            connectionExpanded = true
            MuseToast.show(invalidProxy)
            return
        }
        focus.clearFocus()
        attemptedSave = false
        saving = true
        scope.launch {
            try {
                settings.saveProxyConfig(
                    ProxyConfig(
                        enabled = enabled,
                        type = type,
                        host = host.trim(),
                        port = port,
                        username = username.trim(),
                        password = password,
                        bypassHosts = bypass.trim(),
                    ),
                )
                host = host.trim()
                portText = port.toString()
                username = username.trim()
                bypass = bypass.trim()
                MuseToast.show(proxySavedText)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Logger.w("ProxySettingsPage", "Could not save proxy settings")
                MuseToast.show(saveFailureText)
            } finally {
                saving = false
            }
        }
    }

    SettingsFormScaffold(
        title = stringResource(R.string.proxy_title),
        dirty = dirty,
        saving = saving,
        onSave = { save() },
        onDismiss = onBack,
    ) {
        item(key = "proxy_enable_group") {
            CardGroup {
                switchItem(
                    key = "proxy_enable",
                    modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.Proxy),
                    title = stringResource(R.string.proxy_enable),
                    checked = enabled,
                    enabled = !saving,
                    onCheckedChange = {
                        enabled = it
                        connectionExpanded = it
                    },
                    titleMaxLines = Int.MAX_VALUE,
                    leadingContent = {
                        Icon(
                            imageVector = MuseIcons.route,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                )
            }
        }
        item(key = "proxy_connection_group") {
            CardGroup {
                navigationItem(
                    key = "proxy_connection",
                    title = stringResource(R.string.ui106_safety_proxy_connection),
                    expanded = connectionExpanded,
                    titleMaxLines = Int.MAX_VALUE,
                    onClick = { connectionExpanded = !connectionExpanded },
                )
                if (connectionExpanded) {
                    content(key = "proxy_type") {
                        MusePropertyOptions(
                            title = stringResource(R.string.proxy_type),
                            options = proxyTypes.map { it.second },
                            selectedIndex = proxyTypes.indexOfFirst { it.first == type }.coerceAtLeast(0),
                            onSelect = { if (!saving) type = proxyTypes[it].first },
                            modifier = Modifier.padding(MusePaddings.cardInner),
                        )
                    }
                    content(key = "proxy_fields") {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                        ) {
                            MuseTextField(
                                value = host,
                                onValueChange = { host = it },
                                label = { Text(stringResource(R.string.proxy_host)) },
                                isError = attemptedSave && enabled && host.isBlank(),
                                enabled = !saving,
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            MuseTextField(
                                value = portText,
                                onValueChange = { portText = it },
                                label = { Text(stringResource(R.string.proxy_port)) },
                                isError = attemptedSave && parseProxyPort(portText) == null,
                                enabled = !saving,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
                content(key = "proxy_test") {
                    ProxyTestRow(
                        proxyConfig = ProxyConfig(
                            enabled = enabled,
                            type = type,
                            host = host.trim(),
                            port = parseProxyPort(portText) ?: 0,
                            username = username.trim(),
                            password = password,
                            bypassHosts = bypass,
                        ),
                    )
                }
            }
        }
        item(key = "proxy_advanced_group") {
            CardGroup {
                navigationItem(
                    key = "proxy_advanced",
                    title = stringResource(R.string.settings_directory_advanced),
                    expanded = advancedExpanded,
                    titleMaxLines = Int.MAX_VALUE,
                    onClick = { advancedExpanded = !advancedExpanded },
                )
                if (advancedExpanded) {
                    content(key = "proxy_advanced_fields") {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                        ) {
                            MuseTextField(
                                value = username,
                                onValueChange = { username = it },
                                label = { Text(stringResource(R.string.proxy_username)) },
                                enabled = !saving,
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            MuseSecretTextField(
                                value = password,
                                onValueChange = { if (!saving) password = it },
                                label = stringResource(R.string.proxy_password),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            MuseTextField(
                                value = bypass,
                                onValueChange = { bypass = it },
                                label = { Text(stringResource(R.string.proxy_bypass)) },
                                placeholder = { Text(stringResource(R.string.proxy_bypass_placeholder)) },
                                supportingText = { Text(stringResource(R.string.proxy_bypass_hint)) },
                                enabled = !saving,
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }
        item(key = "proxy_restart_hint") {
            Text(
                text = stringResource(R.string.proxy_restart_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

internal fun parseProxyPort(value: String): Int? = value.takeIf { it.length in 1..5 && it.all { digit -> digit in '0'..'9' } }
    ?.toIntOrNull()?.takeIf { it in 1..65535 }
