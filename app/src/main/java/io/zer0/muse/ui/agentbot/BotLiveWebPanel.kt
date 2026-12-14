package io.zer0.muse.ui.agentbot

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.BotLiveBinding
import io.zer0.muse.data.agentbot.BotLiveWeb
import io.zer0.muse.data.agentbot.BotLiveWebRoutes
import io.zer0.muse.data.agentbot.BotLiveWebStatus
import io.zer0.muse.tools.BotLiveBrowserHandBack
import io.zer0.muse.tools.BotLiveBrowserPhase
import io.zer0.muse.tools.BotLiveBrowserState
import io.zer0.muse.tools.BotLiveBrowserUiAccess
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.launch
import okhttp3.HttpUrl

internal val LocalBotLiveWebOpenInline = staticCompositionLocalOf<((BotLiveBinding) -> Unit)?> { null }

@Composable
internal fun BotLiveWebPanel(row: BotLiveRow) {
    val state = row.state
    val binding = state.binding
    if (state.revoked || state.phase.terminal) return
    val version = state.stateVersion
    val status by remember(binding, version) { BotLiveWeb.observe(binding, version) }
        .collectAsStateWithLifecycle(initialValue = null)
    val shown = status ?: return
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var busy by remember(shown) { mutableStateOf(false) }
    var message by remember(binding, version) { mutableStateOf<Int?>(null) }
    val launchBrowser = { url: HttpUrl ->
        lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && openBotLiveSystemBrowser(context, url)
    }
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
        when (shown) {
            BotLiveWebStatus.NeedsAddress -> WebStatus(R.string.bot_live_web_address)
            is BotLiveWebStatus.Confirm -> {
                Text(stringResource(R.string.bot_live_web_confirm, shown.host), style = MaterialTheme.typography.titleSmall)
                WebStatus(if (shown.account) R.string.bot_live_web_account_scope else R.string.bot_live_web_public_scope)
                val decide: (Boolean) -> Unit = { allow ->
                    scope.launch {
                        if (busy || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@launch
                        busy = true
                        try {
                            if (!BotLiveWeb.decide(binding, version, shown, allow)) message = R.string.bot_live_web_expired
                        } finally {
                            busy = false
                        }
                    }
                }
                WebButton(R.string.bot_live_web_allow, enabled = !busy) { decide(true) }
                WebButton(R.string.bot_live_web_deny, secondary = true, enabled = !busy) { decide(false) }
            }
            BotLiveWebStatus.Denied -> WebStatus(R.string.bot_live_web_denied)
            is BotLiveWebStatus.ManualOnly -> {
                Text(shown.host, style = MaterialTheme.typography.titleSmall)
                WebStatus(R.string.ux89_web_live_no_receipt)
                WebStatus(R.string.bot_live_web_upload)
                if (shown.canOpen) {
                    WebButton(R.string.bot_live_browser_open_external, enabled = !busy) {
                        scope.launch {
                            if (busy) return@launch
                            busy = true
                            try {
                                if (!BotLiveWeb.openExternal(binding, version, launch = launchBrowser)) {
                                    message = R.string.bot_live_web_external_failed
                                }
                            } finally {
                                busy = false
                            }
                        }
                    }
                }
                WebButton(R.string.bot_live_web_manual, secondary = true) {
                    scope.launch { BotLiveWeb.useManualResult(binding, version) }
                }
            }
            is BotLiveWebStatus.Visible -> WebPage(binding, version, shown.access, launchBrowser) { message = it }
            BotLiveWebStatus.Closed -> WebStatus(R.string.bot_live_web_expired)
        }
        message?.let { WebStatus(it) }
    }
}

@Composable
private fun WebPage(
    binding: BotLiveBinding,
    version: Long,
    access: BotLiveBrowserUiAccess,
    launchBrowser: (HttpUrl) -> Boolean,
    feedback: (Int?) -> Unit,
) {
    val state by access.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val openInline = LocalBotLiveWebOpenInline.current
    var expanded by remember(access) { mutableStateOf(false) }
    var verifiedReturn by remember(access) { mutableStateOf<BotLiveBrowserHandBack.AccountVerified?>(null) }
    val verifiedText = stringResource(R.string.ux89_web_live_account_verified)
    Text(state.host, style = MaterialTheme.typography.titleSmall)
    BotUx89LiveBrowserStatus(state, verifiedReturn)
    if (state.phase == BotLiveBrowserPhase.SYSTEM_BROWSER) {
        WebStatus(R.string.bot_live_web_upload)
    }
    if (state.phase != BotLiveBrowserPhase.CLOSED) {
        WebButton(R.string.bot_live_web_view, secondary = state.phase == BotLiveBrowserPhase.AUTOMATIC) {
            feedback(null)
            if (openInline == null) expanded = true else openInline(binding)
        }
    }
    if (state.phase in setOf(BotLiveBrowserPhase.NEEDS_HUMAN, BotLiveBrowserPhase.PAUSED, BotLiveBrowserPhase.SYSTEM_BROWSER)) {
        WebButton(R.string.bot_live_web_manual, secondary = true) {
            scope.launch { BotLiveWeb.useManualResult(binding, version) }
        }
    }
    if (expanded && state.phase != BotLiveBrowserPhase.CLOSED) {
        BotLiveBrowserSurface(
            access = access,
            onDismissRequest = { expanded = false },
            onTrustedSystemBrowser = { target ->
                expanded = false
                scope.launch {
                    if (!BotLiveWeb.openExternal(binding, version, access, target, launchBrowser)) {
                        feedback(R.string.bot_live_web_external_failed)
                    }
                }
            },
            onReturned = { receipt ->
                verifiedReturn = receipt
                expanded = false
                MuseToast.show(verifiedText)
                scope.launch { BotLiveWeb.wake(binding.taskId) }
            },
            onPublicResumed = { scope.launch { BotLiveWeb.wake(binding.taskId) } },
        )
    }
}

@Composable
internal fun BotUx89LiveBrowserStatus(state: BotLiveBrowserState, verifiedReturn: BotLiveBrowserHandBack.AccountVerified?) {
    WebStatus(state.ux89ControlLabel())
    if (state.phase != BotLiveBrowserPhase.CLOSED) WebStatus(state.ux89VerificationLabel(verifiedReturn))
}

@Composable
internal fun WebStatus(@StringRes text: Int) {
    Text(
        stringResource(text),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
internal fun WebButton(@StringRes text: Int, secondary: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    MuseCapsuleButton(
        text = stringResource(text),
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
        variant = if (secondary) IosCapsuleButtonVariant.Text else IosCapsuleButtonVariant.Primary,
        labelMaxLines = 3,
    )
}

internal fun openBotLiveSystemBrowser(context: Context, url: HttpUrl): Boolean {
    if (BotLiveWebRoutes.safeUrl(url.toString()) != url) return false
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url.toString())).addCategory(Intent.CATEGORY_BROWSABLE).apply {
        // Browser activities receive the approved URL without passing it to an app deep link.
        selector = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER)
    }
    return try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
