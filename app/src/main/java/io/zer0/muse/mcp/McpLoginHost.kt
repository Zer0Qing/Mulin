package io.zer0.muse.mcp

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseDialog
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal fun launchMcpBrowser(context: Context, target: String): Boolean {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(target)).addCategory(Intent.CATEGORY_BROWSABLE).apply {
        selector = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER)
        addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
    }
    return runCatching { context.startActivity(intent) }.isSuccess
}

@Composable
internal fun McpLoginHost(sessionId: String?, assistantId: String) {
    if (sessionId.isNullOrBlank()) return
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val browserFailure = stringResource(R.string.mcp_authorize_failed)
    val host = remember(sessionId, assistantId, lifecycle, context, browserFailure) {
        McpLoginSurface(
            launch = { target ->
                launchMcpBrowser(context, target).also { opened ->
                    if (!opened) io.zer0.muse.ui.common.feedback.MuseToast.show(browserFailure)
                }
            },
            session = sessionId,
            assistant = assistantId,
            resumed = { lifecycle.currentState == Lifecycle.State.RESUMED },
        )
    }
    DisposableEffect(host) {
        McpLoginSurface.surfaces.update { it + host }
        onDispose {
            McpLoginSurface.surfaces.update { it - host }
            McpLoginSurface.queue.value.filter { host.matches(it.owner) }.forEach { it.decision.complete(false) }
        }
    }
    val queue by McpLoginSurface.queue.collectAsStateWithLifecycle()
    val prompt = queue.firstOrNull { host.matches(it.owner) } ?: return
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val cancel: () -> Unit = { prompt.decision.complete(false) }
    val message = when (prompt.access) {
        McpAccess.REGISTER -> R.string.mcp_login_confirm
        McpAccess.LOGIN -> if (prompt.target == null) R.string.mcp_login_prepare else R.string.mcp_login_confirm
        McpAccess.STEP_UP -> R.string.mcp_login_scope
        McpAccess.REFUSED -> R.string.mcp_login_refused
        McpAccess.MANUAL -> R.string.mcp_login_manual
        McpAccess.LOCAL -> R.string.mcp_login_local
        McpAccess.EXTERNAL -> R.string.mcp_login_external
        McpAccess.RECHECK -> R.string.mcp_login_recheck
        McpAccess.UNKNOWN -> R.string.mcp_auth_waiting
    }
    val action = when (prompt.access) {
        McpAccess.REGISTER -> R.string.mcp_authorize_action
        McpAccess.LOGIN, McpAccess.STEP_UP, McpAccess.EXTERNAL -> R.string.mcp_login_go
        McpAccess.RECHECK -> R.string.mcp_login_verify
        else -> null
    }
    val server = prompt.server
    val origin = server.url.toHttpUrlOrNull()?.toUri()?.rawAuthority?.substringAfterLast('@').orEmpty()
    val name = server.name.takeIf { it.matches(Regex("[\\p{L}\\p{N} ._-]{1,64}")) } ?: server.id
    MuseDialog(
        onDismissRequest = cancel,
        title = name,
        content = {
            if (origin.isNotEmpty()) Text(origin, style = MaterialTheme.typography.titleMedium)
            Text(stringResource(message), style = MaterialTheme.typography.bodyMedium)
            prompt.target?.toHttpUrlOrNull()?.let {
                Text(it.toUri().rawAuthority, style = MaterialTheme.typography.titleMedium)
                if (prompt.access == McpAccess.EXTERNAL) Text(it.toString(), style = MaterialTheme.typography.bodySmall)
            }
            if (prompt.scopes.isNotBlank()) Text(prompt.scopes, style = MaterialTheme.typography.bodyMedium)
        },
        confirmText = stringResource(action ?: R.string.common_close),
        onConfirm = if (action != null) {
            { scope.launch { prompt.approve() } }
        } else {
            null
        },
        dismissText = stringResource(if (action == null && prompt.access != McpAccess.UNKNOWN) R.string.common_close else R.string.common_cancel),
        onDismiss = cancel,
        properties = DialogProperties(
            securePolicy = SecureFlagPolicy.SecureOn,
            decorFitsSystemWindows = false,
            usePlatformDefaultWidth = false,
        ),
    )
}
