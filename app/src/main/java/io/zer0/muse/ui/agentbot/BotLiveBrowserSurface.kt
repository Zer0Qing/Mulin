package io.zer0.muse.ui.agentbot

import android.widget.FrameLayout
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.tools.BotLiveBrowserHandBack
import io.zer0.muse.tools.BotLiveBrowserPhase
import io.zer0.muse.tools.BotLiveBrowserUiAccess
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.launch
import okhttp3.HttpUrl

@Composable
internal fun BotLiveBrowserSurface(
    access: BotLiveBrowserUiAccess,
    onDismissRequest: () -> Unit,
    onTrustedSystemBrowser: (HttpUrl) -> Unit,
    onReturned: (BotLiveBrowserHandBack.AccountVerified) -> Unit,
    onPublicResumed: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by access.state.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val returned by rememberUpdatedState(onReturned)
    var verifiedReturn by remember(access) { mutableStateOf<BotLiveBrowserHandBack.AccountVerified?>(null) }
    DisposableEffect(lifecycle, access) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) access.leaveSurface()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            access.leaveSurface()
        }
    }
    val dismiss = {
        access.leaveSurface()
        onDismissRequest()
    }
    Dialog(
        onDismissRequest = dismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, securePolicy = SecureFlagPolicy.SecureOn),
    ) {
        Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            BoxWithConstraints(Modifier.fillMaxSize().imePadding()) {
                val browserVisible = state.hasPreview || state.phase == BotLiveBrowserPhase.HUMAN
                val controlsMaxHeight = if (browserVisible) maxHeight / 2 else maxHeight
                Column(Modifier.fillMaxSize()) {
                    Column(
                        Modifier.fillMaxWidth().heightIn(max = controlsMaxHeight)
                            .verticalScroll(rememberScrollState()).padding(MusePaddings.screen),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    ) {
                        Text(
                            state.host,
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.semantics { heading() },
                        )
                        BotUx89LiveBrowserStatus(state, verifiedReturn)
                        when (state.phase) {
                            BotLiveBrowserPhase.AUTOMATIC, BotLiveBrowserPhase.NEEDS_HUMAN, BotLiveBrowserPhase.PAUSED -> {
                                BrowserAction(R.string.bot_live_browser_take_over) { access.requestTakeover(state.pageGeneration) }
                                if (state.canResumePublic) {
                                    BrowserAction(R.string.bot_live_browser_resume_public, secondary = true) {
                                        if (access.resumePublic(state.pageGeneration)) {
                                            onPublicResumed(access.state.value.pageGeneration)
                                        }
                                    }
                                }
                            }
                            BotLiveBrowserPhase.HUMAN -> BrowserAction(
                                R.string.bot_live_browser_return,
                                enabled = state.humanPageCommitted,
                            ) {
                                val generation = state.pageGeneration
                                scope.launch {
                                    when (val result = access.handBack(generation)) {
                                        is BotLiveBrowserHandBack.AccountVerified -> {
                                            verifiedReturn = result
                                            returned(result)
                                        }
                                        is BotLiveBrowserHandBack.Blocked -> Unit
                                    }
                                }
                            }
                            BotLiveBrowserPhase.SYSTEM_BROWSER, BotLiveBrowserPhase.DRAINING, BotLiveBrowserPhase.RECHECKING,
                            BotLiveBrowserPhase.CLOSED,
                            -> Unit
                        }
                        when (state.phase) {
                            BotLiveBrowserPhase.HUMAN, BotLiveBrowserPhase.NEEDS_HUMAN, BotLiveBrowserPhase.PAUSED,
                            BotLiveBrowserPhase.SYSTEM_BROWSER,
                            -> BrowserAction(
                                R.string.bot_live_browser_open_external,
                                secondary = state.phase != BotLiveBrowserPhase.SYSTEM_BROWSER,
                            ) {
                                access.trustedSystemBrowser(state.pageGeneration)?.let(onTrustedSystemBrowser)
                            }
                            BotLiveBrowserPhase.AUTOMATIC, BotLiveBrowserPhase.DRAINING, BotLiveBrowserPhase.RECHECKING,
                            BotLiveBrowserPhase.CLOSED,
                            -> Unit
                        }
                        BrowserAction(R.string.bot_live_browser_close, secondary = true, onClick = dismiss)
                    }
                    key(access) {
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
    }
}

@Composable
private fun BrowserAction(@StringRes text: Int, secondary: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    MuseCapsuleButton(
        text = stringResource(text),
        onClick = onClick,
        modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
        enabled = enabled,
        variant = if (secondary) IosCapsuleButtonVariant.Text else IosCapsuleButtonVariant.Primary,
        labelMaxLines = 3,
    )
}
