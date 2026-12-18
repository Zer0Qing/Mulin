package io.zer0.muse.ui.agentbot

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.BotLiveBinding
import io.zer0.muse.data.agentbot.BotLiveWeb
import io.zer0.muse.data.agentbot.BotLiveWebStatus
import io.zer0.muse.tools.BotLiveBrowserHandBack
import io.zer0.muse.tools.BotLiveBrowserPhase
import io.zer0.muse.tools.BotLiveBrowserUiAccess
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.launch

/** Used above the composer after the task sheet is closed, so the user can keep sending. */
@Composable
internal fun BotLiveWebInlinePane(row: BotLiveRow, onDismiss: () -> Unit) {
    val state = row.state
    if (state.phase.terminal || state.revoked) return
    val binding = state.binding
    val version = state.stateVersion
    val status by remember(binding, version) { BotLiveWeb.observe(binding, version) }.collectAsStateWithLifecycle(null)
    val access = (status as? BotLiveWebStatus.Visible)?.access ?: return
    val context = LocalContext.current
    val window = remember(context) { context.activityWindowOwner()?.window } ?: return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var secure by remember(window, access) { mutableStateOf(false) }
    DisposableEffect(window, access, lifecycle) {
        val flag = WindowManager.LayoutParams.FLAG_SECURE
        val alreadySecure = window.attributes.flags and flag != 0
        window.addFlags(flag)
        secure = window.attributes.flags and flag != 0
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) access.leaveSurface()
        }
        lifecycle.addObserver(observer)
        onDispose {
            access.leaveSurface()
            lifecycle.removeObserver(observer)
            if (!alreadySecure) window.clearFlags(flag)
        }
    }
    BackHandler(onBack = onDismiss)
    if (secure) InlinePage(binding, version, access, onDismiss)
}

@Composable
private fun InlinePage(binding: BotLiveBinding, version: Long, access: BotLiveBrowserUiAccess, onDismiss: () -> Unit) {
    val state by access.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var verifiedReturn by remember(access) { mutableStateOf<BotLiveBrowserHandBack.AccountVerified?>(null) }
    val verifiedText = stringResource(R.string.ux89_web_live_account_verified)
    var failedToOpen by remember(access) { mutableStateOf(false) }
    val windowPixels = LocalWindowInfo.current.containerSize.height
    val paneHeight = with(LocalDensity.current) { windowPixels.toDp() } / 2
    MuseSurface(shape = MuseShapes.large, modifier = Modifier.fillMaxWidth().padding(horizontal = MusePaddings.screen)) {
        BoxWithConstraints(Modifier.fillMaxWidth().heightIn(max = paneHeight)) {
            val pageVisible = state.hasPreview || state.phase == BotLiveBrowserPhase.HUMAN
            val controlsHeight = if (pageVisible) maxHeight / 2 else maxHeight
            Column(Modifier.fillMaxWidth()) {
                Column(
                    Modifier.fillMaxWidth().heightIn(max = controlsHeight)
                        .verticalScroll(rememberScrollState()).padding(MusePaddings.cardInner),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    val capturedAt = state.previewCapturedAtMillis
                    if (capturedAt > 0L) {
                        val capturedTime = remember(capturedAt) {
                            java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
                                .format(java.util.Date(capturedAt))
                        }
                        Text(
                            stringResource(R.string.audit12_web_preview_source, state.host, capturedTime),
                            style = MaterialTheme.typography.titleSmall,
                        )
                    } else {
                        Text(state.host, style = MaterialTheme.typography.titleSmall)
                    }
                    BotUx89LiveBrowserStatus(state, verifiedReturn)
                    when (state.phase) {
                        BotLiveBrowserPhase.AUTOMATIC, BotLiveBrowserPhase.NEEDS_HUMAN, BotLiveBrowserPhase.PAUSED -> {
                            WebButton(R.string.bot_live_browser_take_over, secondary = state.phase == BotLiveBrowserPhase.AUTOMATIC) {
                                access.requestTakeover(state.pageGeneration)
                            }
                            if (state.canResumePublic) {
                                WebButton(R.string.bot_live_browser_resume_public, secondary = true) {
                                    access.resumePublic(state.pageGeneration)
                                }
                            }
                        }
                        BotLiveBrowserPhase.HUMAN -> WebButton(R.string.bot_live_browser_return, enabled = state.humanPageCommitted) {
                            val generation = state.pageGeneration
                            scope.launch {
                                val result = access.handBack(generation)
                                if (result is BotLiveBrowserHandBack.AccountVerified) {
                                    verifiedReturn = result
                                    MuseToast.show(verifiedText)
                                    BotLiveWeb.wake(binding.taskId)
                                }
                            }
                        }
                        BotLiveBrowserPhase.SYSTEM_BROWSER -> WebStatus(R.string.bot_live_web_upload)
                        BotLiveBrowserPhase.DRAINING, BotLiveBrowserPhase.RECHECKING, BotLiveBrowserPhase.CLOSED -> Unit
                    }
                    if (state.phase in externalPhases) {
                        WebButton(R.string.bot_live_browser_open_external, secondary = true) {
                            access.trustedSystemBrowser(state.pageGeneration)?.let { url ->
                                scope.launch {
                                    failedToOpen = !BotLiveWeb.openExternal(binding, version, access, url) {
                                        lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && openBotLiveSystemBrowser(context, it)
                                    }
                                }
                            }
                        }
                    }
                    if (state.phase == BotLiveBrowserPhase.SYSTEM_BROWSER) {
                        WebButton(R.string.bot_live_web_manual, secondary = true) {
                            scope.launch { BotLiveWeb.useManualResult(binding, version) }
                        }
                    }
                    if (failedToOpen) WebStatus(R.string.bot_live_web_external_failed)
                    WebButton(R.string.bot_live_browser_close, secondary = true) {
                        access.leaveSurface()
                        onDismiss()
                    }
                }
                AndroidView(
                    factory = { FrameLayout(it) },
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    onReset = null,
                    onRelease = access::detach,
                    update = { access.attach(it, state.pageGeneration) },
                )
            }
        }
    }
}

private val externalPhases = setOf(
    BotLiveBrowserPhase.NEEDS_HUMAN,
    BotLiveBrowserPhase.HUMAN,
    BotLiveBrowserPhase.PAUSED,
    BotLiveBrowserPhase.SYSTEM_BROWSER,
)

private tailrec fun Context.activityWindowOwner(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activityWindowOwner()
    else -> null // The page must be hosted in the same native window that is protected from capture.
}
