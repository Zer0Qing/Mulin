package io.zer0.muse.ui.plugin

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.widget.FrameLayout
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.zer0.muse.R
import io.zer0.muse.data.plugin.ToolPkgHandoff
import io.zer0.muse.data.plugin.ToolPkgHost
import io.zer0.muse.data.plugin.ToolPkgIdentity
import io.zer0.muse.data.plugin.toolPkgUnlocked
import io.zer0.muse.tools.BrowserManager
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal tailrec fun Context.toolPkgActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.toolPkgActivity()
    else -> {
        // The system picker and chooser require a foreground activity.
        null
    }
}

internal fun requireToolPkgForeground(context: Context, lifecycle: Lifecycle): Activity {
    check(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && toolPkgUnlocked(context)) {
        "Return to the unlocked package page"
    }
    return requireNotNull(context.toolPkgActivity()) { "No foreground activity" }
}

@Composable
internal fun ToolPkgHandoffUi(host: ToolPkgHost, owner: String, identity: String, source: String) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(host, owner, identity, source, lifecycle) {
        val key = ToolPkgIdentity(owner, identity)
        val observer = LifecycleEventObserver { _, _ ->
            host.handoff.attach(key, source, lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        }
        host.handoff.attach(key, source, lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            host.handoff.detach(key, source)
        }
    }
    val pending by host.handoff.requests.collectAsState()
    val request = pending?.takeIf { it.owner.id == owner && it.owner.signature == identity && it.source == source } ?: return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    DisposableEffect(request) { onDispose { request.result.complete(false) } }
    suspend fun complete(run: (Activity) -> Unit = {}) {
        try {
            request.valid()
            if (!request.result.isActive) return
            run(requireToolPkgForeground(context, lifecycle))
            request.result.complete(true)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            request.result.completeExceptionally(failure)
        }
    }
    when (val action = request.action) {
        is ToolPkgHandoff.Action.Chooser -> LaunchedEffect(request) { complete { it.startActivity(action.intent) } }
        is ToolPkgHandoff.Action.Upload -> MuseDialog(
            onDismissRequest = { request.result.complete(false) },
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
                securePolicy = SecureFlagPolicy.SecureOn,
            ),
            scrollContent = false,
            title = stringResource(R.string.toolpkg_upload_title),
            content = {
                Column(
                    Modifier.heightIn(max = MusePaddings.dialogContentMaxHeight).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    Text(action.target, style = MaterialTheme.typography.bodyMedium)
                    action.paths.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            },
            confirmText = stringResource(R.string.toolpkg_upload_action),
            onConfirm = { scope.launch { complete() } },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ToolPkgBrowserPreview(host: ToolPkgHost, pkg: String, identity: String, source: String) {
    val preview by host.browser.preview.collectAsState()
    DisposableEffect(host, pkg, identity, source) {
        onDispose { host.browser.closeSource(pkg, identity, source) }
    }
    val active = preview?.takeIf { it.owner.pkg == pkg && it.owner.identity == identity && it.owner.source == source } ?: return
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val manager = remember(active.owner) { BrowserManager.packagePreview(context) }
    val surface = remember(manager) { ToolPkgBrowserSurface(manager) }
    DisposableEffect(surface, lifecycle) {
        val observer = LifecycleEventObserver { _, _ ->
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) host.browser.close(active.owner)
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            host.browser.detach(surface)
            surface.close()
        }
    }
    LaunchedEffect(active.owner) {
        while (isActive) {
            if (!host.browserPreviewValid(active.owner) || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                host.browser.close(active.owner)
                break
            }
            delay(100)
        }
    }
    fun move(action: String, tab: Int? = null) {
        scope.launch {
            if (!host.browserPreviewValid(active.owner) || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                host.browser.close(active.owner)
                return@launch
            }
            host.browser.apply(
                active.owner,
                buildJsonObject {
                    put("op", action)
                    if (tab != null) {
                        put("action", "select")
                        put("index", tab)
                    }
                },
            )
        }
    }
    Dialog(
        onDismissRequest = { host.browser.hide(active.owner) },
        properties = DialogProperties(usePlatformDefaultWidth = false, securePolicy = SecureFlagPolicy.SecureOn),
    ) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(MuseSpacing.sm)) {
                Text(
                    active.title.ifBlank { active.url },
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (active.title.isNotBlank()) {
                    Text(
                        active.url,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.browser_back),
                        onClick = { move("back") },
                        enabled = active.canBack,
                        variant = IosCapsuleButtonVariant.Text,
                        fillWidth = false,
                        labelMaxLines = 2,
                    )
                    MuseCapsuleButton(
                        text = stringResource(R.string.browser_forward),
                        onClick = { move("forward") },
                        enabled = active.canForward,
                        variant = IosCapsuleButtonVariant.Text,
                        fillWidth = false,
                        labelMaxLines = 2,
                    )
                    MuseCapsuleButton(
                        text = stringResource(R.string.browser_viewer_close),
                        onClick = { move("close") },
                        variant = IosCapsuleButtonVariant.Text,
                        fillWidth = false,
                        labelMaxLines = 2,
                    )
                }
                if (active.tabs > 1) {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    ) {
                        repeat(active.tabs) { index ->
                            MuseCapsuleButton(
                                text = stringResource(R.string.toolpkg_browser_tab, index + 1),
                                onClick = { move("tabs", index) },
                                enabled = index != active.index,
                                variant = IosCapsuleButtonVariant.Text,
                                fillWidth = false,
                            )
                        }
                    }
                }
                key(surface) {
                    AndroidView(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        factory = { FrameLayout(it).also(surface::attach) },
                    )
                    LaunchedEffect(active.renderId) {
                        surface.load(active)
                        host.browser.attach(active.owner, surface)
                    }
                }
            }
        }
    }
}
