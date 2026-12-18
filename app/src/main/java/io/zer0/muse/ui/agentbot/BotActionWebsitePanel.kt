package io.zer0.muse.ui.agentbot

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.BotActionAnswer
import io.zer0.muse.data.agentbot.BotActionRequest
import io.zer0.muse.data.agentbot.BotActionWebsite
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseIconSizes
import kotlinx.coroutines.launch
import java.net.URI
import java.net.URISyntaxException

@Composable
internal fun rememberBotActionWebsiteVisit(): MutableState<BotActionWebsiteVisit> {
    val visit = remember { mutableStateOf(BotActionWebsiteVisit.NOT_OPENED) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> visit.value = visit.value.onPause()
                Lifecycle.Event.ON_RESUME -> visit.value = visit.value.onResume()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    return visit
}

@Composable
internal fun BotActionWebsitePanel(
    request: BotActionRequest,
    visit: MutableState<BotActionWebsiteVisit>,
    isCurrent: () -> Boolean,
    onAnswer: (BotActionAnswer) -> Boolean,
    beginVisit: suspend (String) -> Boolean,
    abortVisit: (String) -> Unit,
    context: Context,
) {
    val host = request.host
    val uri = remember(request.website, host) { actionBrowserUri(request.website, host) }
    if (host == null || uri == null) {
        BotActionErrorText(stringResource(R.string.bot_action_website_unavailable))
        return
    }

    val scope = rememberCoroutineScope()
    val confirmedText = stringResource(R.string.ux89_web_external_confirmed)
    var checking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    val withCurrentWebsite: (suspend () -> Unit) -> Unit = { action ->
        if (!checking && isCurrent()) {
            checking = true
            error = null
            scope.launch {
                try {
                    val valid = BotActionWebsite.stillCurrent(request)
                    if (isCurrent()) {
                        if (valid) action() else error = R.string.bot_action_website_unavailable
                    }
                } finally {
                    checking = false
                }
            }
        }
    }

    Text(host, style = MaterialTheme.typography.titleMedium)
    BotActionSupportingText(stringResource(R.string.ux89_web_external_notice))
    if (visit.value.canConfirm) WebStatus(R.string.ux89_web_external_returned)
    error?.let { BotActionErrorText(stringResource(it)) }
    MuseCapsuleButton(
        text = stringResource(R.string.ux89_web_external_open),
        onClick = {
            withCurrentWebsite {
                if (io.zer0.muse.ui.common.SsrfGuard.isBlockedAsync(uri.toString()) ||
                    !isCurrent() || !BotActionWebsite.stillCurrent(request) || !beginVisit(request.id)
                ) {
                    error = R.string.bot_action_website_unavailable
                } else {
                    visit.value = BotActionWebsiteVisit.NOT_OPENED
                    if (isCurrent() && openActionInBrowser(context, uri)) {
                        visit.value = BotActionWebsiteVisit.OPENED
                    } else {
                        abortVisit(request.id)
                        error = R.string.bot_action_browser_unavailable
                    }
                }
            }
        },
        modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget).testTag("bot_action_open_site"),
        enabled = !checking,
        leadingIcon = MuseIcons.externalLink,
        labelMaxLines = 2,
    )
    MuseCapsuleButton(
        text = stringResource(R.string.ux89_web_external_confirm),
        onClick = {
            if (visit.value.canConfirm) {
                withCurrentWebsite {
                    if (visit.value.canConfirm && onAnswer(BotActionAnswer(completed = true))) {
                        MuseToast.show(confirmedText)
                    }
                }
            }
        },
        modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget).testTag("bot_action_submit"),
        enabled = !checking && visit.value.canConfirm,
        variant = IosCapsuleButtonVariant.Secondary,
        labelMaxLines = 2,
    )
}

private fun actionBrowserUri(website: String?, trustedHost: String?): Uri? {
    if (website == null || trustedHost.isNullOrBlank()) return null
    val parsed = try {
        URI(website)
    } catch (invalid: URISyntaxException) {
        return null
    }
    if (!parsed.scheme.equals("https", ignoreCase = true) ||
        !parsed.host.equals(trustedHost, ignoreCase = true) || parsed.rawUserInfo != null
    ) {
        return null
    }
    return Uri.parse(parsed.toASCIIString()).normalizeScheme()
}

private fun openActionInBrowser(context: Context, uri: Uri): Boolean {
    val intent = Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE).apply {
        // Resolve against installed browser activities while delivering the approved HTTPS URI.
        selector = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER)
    }
    return try {
        context.startActivity(intent)
        true
    } catch (missingBrowser: ActivityNotFoundException) {
        false
    } catch (blockedBrowser: SecurityException) {
        false
    }
}
