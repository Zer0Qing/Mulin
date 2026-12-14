package io.zer0.muse.ui.plugin

import android.app.AppOpsManager
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Build
import android.os.FileObserver
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.plugin.PluginCapabilityGateway
import io.zer0.muse.data.plugin.PluginKillSwitch
import io.zer0.muse.data.plugin.ToolPkgFeatures
import io.zer0.muse.data.plugin.ToolPkgHost
import io.zer0.muse.data.plugin.ToolPkgWindows
import io.zer0.muse.data.plugin.bool
import io.zer0.muse.data.plugin.int
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.ui.theme.largeCard
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
internal fun ToolPkgOverlayBinding(host: ToolPkgHost, activity: ComponentActivity) {
    val controller = remember(host, activity) { ToolPkgSystemOverlay(activity, host) }
    val request by host.windows.permissionRequest.collectAsState()
    DisposableEffect(controller) {
        controller.bind()
        onDispose { controller.unbind() }
    }
    LaunchedEffect(controller, request) { controller.refresh() }
    request?.takeIf(controller::canOffer)?.let { permission ->
        MuseDialog(
            onDismissRequest = { host.windows.dismiss(permission) },
            title = stringResource(R.string.toolpkg_overlay_title),
            content = { Text(stringResource(R.string.toolpkg_overlay_request, permission.label)) },
            onConfirm = { controller.approve(permission) },
        )
    }
}

private class ToolPkgSystemOverlay(private val activity: ComponentActivity, private val host: ToolPkgHost) {
    private val store = host.windows
    private val windows = activity.windowManager
    private val appOps = requireNotNull(activity.getSystemService(AppOpsManager::class.java))
    private val keyguard = requireNotNull(activity.getSystemService(KeyguardManager::class.java))
    private val attached = linkedMapOf<Int, Entry>()
    private var enabled: Boolean? = null
    private var settingsRequest: ToolPkgWindows.Permission? = null
    private var subscription: Job? = null
    private var bound = false
    private val lifecycle = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_RESUME) {
            val permission = settingsRequest
            settingsRequest = null
            refresh()
            if (permission != null && enabled == true && allowed(permission) && systemAllowed()) store.authorize(permission)
        }
        if (event == Lifecycle.Event.ON_DESTROY) unbind()
    }
    private val appOp = AppOpsManager.OnOpChangedListener { _, _ ->
        activity.runOnUiThread { if (bound) refresh() }
    }
    private var screenOn = true
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            screenOn = intent.action != Intent.ACTION_SCREEN_OFF
            refresh()
        }
    }

    @Suppress("DEPRECATION")
    private val killSwitch = object : FileObserver(activity.filesDir.absolutePath, CREATE or DELETE or MOVED_TO or MOVED_FROM) {
        override fun onEvent(event: Int, path: String?) {
            if (path == PluginKillSwitch.FLAG_FILE) activity.runOnUiThread { if (bound) refresh() }
        }
    }

    fun bind() {
        bound = true
        store.attach(true)
        store.systemAvailable = ::systemAllowed
        store.present = ::present
        appOps.startWatchingMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, activity.packageName, appOp)
        killSwitch.startWatching()
        ContextCompat.registerReceiver(
            activity,
            screen,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_USER_PRESENT)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        activity.lifecycle.addObserver(lifecycle)
        subscription = activity.lifecycleScope.launch {
            combine(host.manager.revisionFlow, host.ledger.changes, host.settings.pluginsGloballyEnabledFlow) { _, _, on -> on }
                .collect { on ->
                    enabled = on
                    refresh()
                }
        }
    }

    fun unbind() {
        if (!bound) return
        bound = false
        store.attach(false)
        subscription?.cancel()
        activity.lifecycle.removeObserver(lifecycle)
        activity.unregisterReceiver(screen)
        killSwitch.stopWatching()
        appOps.stopWatchingMode(appOp)
        store.present = {}
        store.systemAvailable = { false }
        attached.keys.toList().forEach(::remove)
        store.permissionRequest.value?.let(store::dismiss)
        if (!activity.isChangingConfigurations) {
            store.retainPermissions { false }
            store.retain { false }
        }
    }

    private fun systemAllowed(): Boolean = bound && settingsRequest == null && Settings.canDrawOverlays(activity)

    private fun allowed(permission: ToolPkgWindows.Permission): Boolean {
        val plugin = host.manager.findPlugin(permission.owner) ?: return false
        return host.currentPackage(permission.owner, permission.identity) &&
            host.permitted(plugin, PluginCapabilityGateway.UI_INTERACTIVE) && host.permitted(plugin, ToolPkgFeatures.OVERLAY)
    }

    fun canOffer(permission: ToolPkgWindows.Permission): Boolean = enabled == true && allowed(permission)

    fun approve(permission: ToolPkgWindows.Permission) {
        store.dismiss(permission)
        if (!canOffer(permission) || !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        if (systemAllowed()) {
            store.authorize(permission)
            return
        }
        settingsRequest = permission
        attached.keys.toList().forEach(::remove)
        try {
            activity.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.fromParts("package", activity.packageName, null)))
        } catch (failure: RuntimeException) {
            settingsRequest = null
            Logger.w("ToolPkgOverlay", "Overlay settings unavailable", failure)
            Toast.makeText(activity, R.string.quick_capture_overlay_permission_error, Toast.LENGTH_SHORT).show()
        }
    }

    fun refresh() {
        // A replacement activity must wait for settings before pruning retained windows.
        val globallyEnabled = enabled ?: return
        val osGranted = Settings.canDrawOverlays(activity)
        try {
            store.permissionRequest.value?.takeUnless(::canOffer)?.let(store::dismiss)
            store.retainPermissions { globallyEnabled && osGranted && allowed(it) }
            store.retain { globallyEnabled && allowed(ToolPkgWindows.Permission(it.owner, it.identity, it.label)) }
            present(store.windows.value)
        } catch (failure: RuntimeException) {
            Logger.w("ToolPkgOverlay", "Overlay removed after presentation failed", failure)
            store.retain { !it.system }
            Toast.makeText(activity, R.string.quick_capture_overlay_permission_error, Toast.LENGTH_SHORT).show()
        }
    }

    private fun present(items: List<ToolPkgWindows.Window>) {
        val visible = if (enabled == true && systemAllowed() && store.permissionRequest.value == null && screenOn && !keyguard.isKeyguardLocked) {
            items.filter { it.system && it.visible }
        } else {
            emptyList()
        }
        (attached.keys - visible.map { it.instance }.toSet()).forEach(::remove)
        for (item in visible) {
            val entry = attached[item.instance]
            if (entry == null) {
                add(item)
            } else {
                val previous = entry.item
                entry.item = item
                if (previous.options != item.options) {
                    entry.params = geometry(item)
                    windows.updateViewLayout(entry.root, entry.params)
                }
            }
        }
    }

    private fun add(item: ToolPkgWindows.Window) {
        val owner = OverlayOwner()
        val root = object : FrameLayout(activity) {
            override fun onFilterTouchEventForSecurity(event: MotionEvent): Boolean =
                !keyguard.isKeyguardLocked && event.flags and obscuredFlags == 0 && super.onFilterTouchEventForSecurity(event)
        }
        root.setViewTreeLifecycleOwner(owner)
        root.setViewTreeSavedStateRegistryOwner(owner)
        val compose = ComposeView(activity)
        root.addView(compose, FrameLayout.LayoutParams(-1, -1))
        val entry = Entry(item, owner, root, compose, geometry(item))
        compose.setContent {
            MuseTheme {
                Surface(Modifier.fillMaxSize(), shape = MuseShapes.largeCard, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    val drag = if (entry.item.options.bool("draggable")) {
                        Modifier.pointerInput(item.instance) {
                            detectDragGestures(onDragEnd = {
                                val density = activity.resources.displayMetrics.density
                                val area = area()
                                store.drag(
                                    entry.item,
                                    ((entry.params.x - area.left) / density).roundToInt(),
                                    ((entry.params.y - area.top) / density).roundToInt(),
                                )
                            }) { change, delta ->
                                change.consume()
                                val area = area()
                                val params = entry.params
                                params.x = (params.x + delta.x).roundToInt().coerceIn(area.left, area.right - params.width)
                                params.y = (params.y + delta.y).roundToInt().coerceIn(area.top, area.bottom - params.height)
                                try {
                                    windows.updateViewLayout(root, params)
                                } catch (failure: RuntimeException) {
                                    Logger.w("ToolPkgOverlay", "Could not move the floating window", failure)
                                    root.post { store.close(entry.item) }
                                }
                            }
                        }
                    } else {
                        Modifier
                    }
                    ToolPkgWindow(host, entry.item, drag)
                }
            }
        }
        try {
            windows.addView(root, entry.params)
            attached[item.instance] = entry
        } catch (failure: RuntimeException) {
            compose.disposeComposition()
            owner.destroy()
            throw failure
        }
    }

    private fun remove(instance: Int) {
        val entry = attached.remove(instance) ?: return
        entry.root.visibility = android.view.View.GONE
        try {
            // addView registers the root before its first attachment traversal.
            windows.removeViewImmediate(entry.root)
        } catch (failure: RuntimeException) {
            Logger.w("ToolPkgOverlay", "Window was detached by Android", failure)
        } finally {
            entry.compose.disposeComposition()
            entry.owner.destroy()
        }
    }

    @Suppress("DEPRECATION")
    private fun area(): android.graphics.Rect {
        if (Build.VERSION.SDK_INT >= 30) {
            val metrics = windows.maximumWindowMetrics
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
            )
            return android.graphics.Rect(
                insets.left,
                insets.top,
                metrics.bounds.width() - insets.right,
                metrics.bounds.height() - insets.bottom,
            )
        }
        val size = android.graphics.Point()
        windows.defaultDisplay.getSize(size)
        return android.graphics.Rect(0, 0, size.x, size.y)
    }

    private fun geometry(item: ToolPkgWindows.Window): WindowManager.LayoutParams {
        val area = area()
        val options = item.options
        val density = activity.resources.displayMetrics.density
        fun px(dp: Int) = (dp * density).roundToInt()
        val maxWidth = (area.width() * .75f).toInt().coerceAtLeast(1)
        val maxHeight = (area.height() * .45f).toInt().coerceAtLeast(1)
        val width = px(options.int("width") ?: 320).coerceIn(px(160).coerceAtMost(maxWidth), maxWidth)
        val height = px(options.int("height") ?: 320).coerceIn(px(100).coerceAtMost(maxHeight), maxHeight)
        val flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_SECURE or
            if (options.bool("focusable")) 0 else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        return WindowManager.LayoutParams(
            width,
            height,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = area.left + (options.int("x")?.let(::px) ?: (area.width() - width) / 2).coerceIn(0, area.width() - width)
            y = area.top + (options.int("y")?.let(::px) ?: (area.height() - height) / 2).coerceIn(0, area.height() - height)
            setTitle(activity.getString(R.string.toolpkg_overlay_title))
        }
    }

    private class Entry(
        item: ToolPkgWindows.Window,
        val owner: OverlayOwner,
        val root: FrameLayout,
        val compose: ComposeView,
        var params: WindowManager.LayoutParams,
    ) {
        var item by mutableStateOf(item)
    }

    private class OverlayOwner : LifecycleOwner, SavedStateRegistryOwner {
        override val lifecycle = LifecycleRegistry(this)
        private val saved = SavedStateRegistryController.create(this)
        override val savedStateRegistry get() = saved.savedStateRegistry
        init {
            saved.performRestore(null)
            lifecycle.currentState = Lifecycle.State.RESUMED
        }
        fun destroy() {
            lifecycle.currentState = Lifecycle.State.DESTROYED
        }
    }

    private companion object {
        val obscuredFlags = MotionEvent.FLAG_WINDOW_IS_OBSCURED or
            (if (Build.VERSION.SDK_INT >= 29) MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED else 0)
    }
}
