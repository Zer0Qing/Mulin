package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.zer0.muse.R
import io.zer0.muse.data.ProxyConfig
import io.zer0.muse.data.audit.AuditLogger
import io.zer0.muse.diagnostics.CONNECTION_PROBE_ACTION
import io.zer0.muse.diagnostics.ConnectionProbe
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.statusColors
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
internal fun ProxyTestRow(
    proxyConfig: ProxyConfig,
    onResult: (ConnectionProbe.Result?) -> Unit = {},
    entryPoint: String = "proxy_settings",
    lastResult: ConnectionProbe.Result? = null,
) = key(proxyConfig) {
    var confirming by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<ConnectionProbe.Result?>(null) }
    val audit = koinInject<AuditLogger>()
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val route = ConnectionProbe.route(proxyConfig)
    Column(
        modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        MuseCapsuleButton(
            text = stringResource(R.string.proxy_test_action),
            loading = running,
            enabled = !running,
            onClick = {
                focus.clearFocus()
                confirming = true
            },
            variant = IosCapsuleButtonVariant.Secondary,
            fillWidth = false,
            labelMaxLines = Int.MAX_VALUE,
        )
        val outcome = result ?: lastResult
        val feedback = rememberSettingsFeedback(running to outcome)
        if (running || outcome != null) {
            val color = when {
                running -> MaterialTheme.colorScheme.onSurfaceVariant
                outcome?.status == ConnectionProbe.Status.PASSED -> MaterialTheme.statusColors.success
                else -> MaterialTheme.colorScheme.error
            }
            Text(
                text = if (running || outcome == null) stringResource(R.string.proxy_test_running) else connectionOutcome(outcome),
                style = MaterialTheme.typography.bodySmall,
                color = color,
                modifier = Modifier.settingsFeedback(feedback, color).semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
    if (confirming) {
        MuseDialog(
            title = stringResource(R.string.proxy_test_action),
            onDismissRequest = { confirming = false },
            confirmText = stringResource(R.string.proxy_test_action),
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { confirming = false },
            content = {
                Text(
                    stringResource(R.string.ui107_system_probe_consent, ConnectionProbe.HOST, connectionRouteLabel(route)),
                )
            },
            onConfirm = {
                confirming = false
                if (!running) {
                    running = true
                    result = null
                    onResult(null)
                    scope.launch {
                        try {
                            val completed = ConnectionProbe.run(proxyConfig)
                            result = completed
                            onResult(completed)
                            audit.log(
                                category = "system",
                                action = CONNECTION_PROBE_ACTION,
                                target = completed.route.name,
                                detail = mapOf("source" to entryPoint, "result" to completed.status.name),
                                success = completed.status == ConnectionProbe.Status.PASSED,
                            )
                        } finally {
                            running = false
                        }
                    }
                }
            },
        )
    }
}

@Composable
internal fun connectionRouteLabel(route: ConnectionProbe.Route): String = when (route) {
    ConnectionProbe.Route.DIRECT -> stringResource(R.string.ui107_system_direct)
    ConnectionProbe.Route.HTTP -> stringResource(R.string.proxy_type_http)
    ConnectionProbe.Route.SOCKS5 -> stringResource(R.string.proxy_type_socks5)
}

@Composable
internal fun connectionOutcome(result: ConnectionProbe.Result): String = when (result.status) {
    ConnectionProbe.Status.PASSED -> stringResource(R.string.ui107_system_probe_passed, connectionRouteLabel(result.route))
    ConnectionProbe.Status.INVALID_CONFIG -> stringResource(R.string.proxy_test_invalid_config)
    ConnectionProbe.Status.AUTH_REQUIRED -> stringResource(R.string.proxy_test_need_auth)
    ConnectionProbe.Status.DNS_FAILED -> stringResource(R.string.proxy_test_dns_failed)
    ConnectionProbe.Status.TIMED_OUT -> stringResource(R.string.proxy_test_timeout)
    ConnectionProbe.Status.HTTP_ERROR -> stringResource(R.string.ui107_system_probe_http, result.httpStatus ?: 0)
    ConnectionProbe.Status.CONNECTION_FAILED -> stringResource(R.string.ui106_safety_proxy_failed)
}
