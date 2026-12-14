package io.zer0.muse.ui.plugin

import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.zer0.muse.R
import io.zer0.muse.data.plugin.PluginCapabilityGateway
import io.zer0.muse.data.plugin.PluginManager
import io.zer0.muse.data.plugin.ToolPkgHost
import io.zer0.muse.data.plugin.ToolPkgIdentity
import io.zer0.muse.data.plugin.ToolPkgTerminal
import io.zer0.muse.data.plugin.ToolPkgTerminalWorkspace
import io.zer0.muse.data.plugin.terminalEpoch
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseActionSheetRow
import io.zer0.muse.ui.common.icons.MuseIcons
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine

@Composable
internal fun rememberToolPkgTerminal(
    host: ToolPkgHost,
    plugin: PluginManager.InstalledPlugin,
    activity: ComponentActivity,
): ToolPkgTerminal {
    val owner = ToolPkgIdentity(plugin.id, plugin.contentSha256)
    val terminal = remember(host, owner, activity) {
        ToolPkgTerminal(owner, SystemClock::elapsedRealtime) { ToolPkgTerminalWorkspace(activity.cacheDir.toPath()) }
    }
    LifecycleResumeEffect(terminal, lifecycleOwner = activity) {
        terminal.setResumed(true)
        onPauseOrDispose { terminal.setResumed(false) }
    }
    LaunchedEffect(terminal) {
        combine(
            host.manager.revisionFlow,
            host.manager.publisherFlow,
            host.ledger.permissions,
            host.settings.pluginsGloballyEnabledFlow,
        ) { _, _, _, enabled -> enabled }.collect { enabled ->
            val trusted = host.manager.trustedPublishers().any {
                it.publisherId == plugin.publisherId && it.fingerprint == plugin.publisherKeyFingerprint
            }
            terminal.invalidate(
                host.terminalEpoch(owner.id),
                enabled && trusted && host.currentPackage(owner.id, owner.signature) &&
                    host.permitted(plugin, PluginCapabilityGateway.UI_INTERACTIVE),
            )
        }
    }
    return terminal
}

@Composable
internal fun ToolPkgTerminalControls(terminal: ToolPkgTerminal, pluginName: String) {
    val sessions by terminal.sessions.collectAsState()
    val request by terminal.request.collectAsState()
    val nextExpiry = sessions.minOfOrNull { minOf(it.expiresAt, it.jobDeadline ?: it.expiresAt) }
    LaunchedEffect(terminal, nextExpiry) {
        if (nextExpiry != null) {
            delay((nextExpiry - SystemClock.elapsedRealtime()).coerceAtLeast(0))
            terminal.expire()
        }
    }
    if (sessions.isNotEmpty()) {
        Column {
            sessions.forEach { session ->
                if (session.jobDeadline != null) {
                    MuseActionSheetRow(
                        text = stringResource(R.string.toolpkg_terminal_cancel_job, session.name),
                        icon = MuseIcons.x,
                    ) { terminal.cancelJob(session.id) }
                }
                MuseActionSheetRow(
                    text = stringResource(R.string.toolpkg_terminal_close, session.name),
                    icon = MuseIcons.x,
                ) { terminal.stop(session.id) }
            }
        }
    }
    request?.let { item ->
        val displayName = pluginName.filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }
        val text = when (item.action) {
            ToolPkgTerminal.Action.OPEN -> stringResource(R.string.toolpkg_terminal_open_body, displayName, item.name)
            ToolPkgTerminal.Action.COMMAND -> stringResource(R.string.toolpkg_terminal_run_body, displayName, item.detail, item.name)
            ToolPkgTerminal.Action.INPUT -> stringResource(R.string.toolpkg_terminal_input_body, displayName, item.detail, item.name)
        }
        MuseDialog(
            title = stringResource(R.string.toolpkg_terminal_title),
            content = { Text(text) },
            onDismissRequest = { terminal.answer(item, accepted = false) },
            confirmText = stringResource(
                when (item.action) {
                    ToolPkgTerminal.Action.OPEN -> R.string.toolpkg_terminal_open
                    ToolPkgTerminal.Action.COMMAND -> R.string.toolpkg_terminal_run
                    ToolPkgTerminal.Action.INPUT -> R.string.toolpkg_terminal_send_input
                },
            ),
            onConfirm = { terminal.answer(item, accepted = true) },
        )
    }
}
