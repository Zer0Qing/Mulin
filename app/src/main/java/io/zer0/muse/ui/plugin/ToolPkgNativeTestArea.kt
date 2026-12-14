package io.zer0.muse.ui.plugin

import android.view.ViewTreeObserver
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.zer0.muse.R
import io.zer0.muse.data.plugin.ToolPkgIdentity
import io.zer0.muse.data.plugin.ToolPkgNativeTarget
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.theme.MuseSpacing
import kotlin.math.abs

@Composable
internal fun ToolPkgNativeTestArea(
    identity: ToolPkgIdentity,
    pluginName: String,
    activityName: String,
    ownsPage: () -> Boolean,
    onTarget: (ToolPkgNativeTarget?) -> Unit,
) {
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val pageCurrent by rememberUpdatedState(ownsPage)
    val publish by rememberUpdatedState(onTarget)
    val scroll = rememberScrollState()
    val template = stringResource(R.string.toolpkg_native_test_control, 1)
    val labels = (0 until TEST_CONTROLS).map { stringResource(R.string.toolpkg_native_test_control, it + 1) }
    val currentLabels by rememberUpdatedState(labels)
    var lastClick by remember { mutableIntStateOf(-1) }
    var count by remember { mutableIntStateOf(0) }
    val bounds = remember { TestControlBounds() }
    fun activate(index: Int): Boolean {
        if (index !in bounds.visible()) return false
        lastClick = index
        count++
        return true
    }
    val target = remember(identity, view, lifecycle, scroll, template, activityName) {
        ToolPkgNativeTarget(
            identity = identity,
            packageName = view.context.packageName,
            activityName = activityName,
            isVisible = {
                pageCurrent() && view.isShown && view.hasWindowFocus() &&
                    lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            },
            controls = { bounds.visible().map { ToolPkgNativeTarget.Control(it, currentLabels[it]) } },
            click = ::activate,
            scroll = { direction ->
                abs(scroll.dispatchRawDelta(direction * bounds.viewport.height * SCROLL_FRACTION)) >= 1f
            },
        )
    }
    var revoked by remember(target) { mutableStateOf(false) }
    DisposableEffect(view, lifecycle, target) {
        publish(target)
        val revoke = {
            target.stop()
            revoked = true
            publish(null)
        }
        val focus = ViewTreeObserver.OnWindowFocusChangeListener { focused -> if (!focused) revoke() }
        val events = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE) revoke() }
        view.viewTreeObserver.addOnWindowFocusChangeListener(focus)
        lifecycle.addObserver(events)
        onDispose {
            target.stop()
            publish(null)
            view.viewTreeObserver.removeOnWindowFocusChangeListener(focus)
            lifecycle.removeObserver(events)
        }
    }
    val approval by target.prompt.collectAsState()
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
        Text(stringResource(R.string.toolpkg_native_test_title), style = MaterialTheme.typography.titleSmall)
        if (revoked) {
            Text(stringResource(R.string.toolpkg_native_test_revoked))
        } else {
            if (lastClick >= 0) {
                Text(stringResource(R.string.toolpkg_native_test_activated, (lastClick + 1), count))
            }
            Column(
                Modifier.fillMaxWidth().height(MuseSpacing.xxxl * 4)
                    .onGloballyPositioned { bounds.viewport = it.boundsInWindow() }
                    .verticalScroll(scroll, enabled = false),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            ) {
                labels.forEachIndexed { index, label ->
                    MuseCapsuleButton(label, onClick = {
                        if (activate(index)) target.invalidate()
                    }, modifier = Modifier.onGloballyPositioned { bounds.set(index, it) })
                }
            }
            approval?.let { prompt ->
                val action = when (prompt.operation) {
                    ToolPkgNativeTarget.Operation.READ -> stringResource(R.string.toolpkg_native_test_read)
                    ToolPkgNativeTarget.Operation.CLICK -> stringResource(
                        R.string.toolpkg_native_test_click,
                        requireNotNull(prompt.control).label,
                    )
                    ToolPkgNativeTarget.Operation.UP -> stringResource(R.string.toolpkg_native_test_up)
                    ToolPkgNativeTarget.Operation.DOWN -> stringResource(R.string.toolpkg_native_test_down)
                }
                Text(stringResource(R.string.toolpkg_native_test_approval, pluginName, action))
                Row(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    MuseCapsuleButton(stringResource(R.string.common_confirm), { target.answer(prompt, true) }, fillWidth = false)
                    MuseCapsuleButton(stringResource(R.string.common_cancel), { target.answer(prompt, false) }, fillWidth = false)
                }
            }
        }
    }
}

private class TestControlBounds {
    var viewport = Rect.Zero
    private val controls = mutableMapOf<Int, LayoutCoordinates>()

    fun set(index: Int, coordinates: LayoutCoordinates) {
        controls[index] = coordinates
    }

    fun visible(): List<Int> = controls.keys.sorted().filter { index ->
        val coordinates = controls[index] ?: return@filter false
        if (!coordinates.isAttached || coordinates.size.width <= 0 || coordinates.size.height <= 0) return@filter false
        val origin = coordinates.positionInWindow()
        val visible = coordinates.boundsInWindow()
        visible.width >= coordinates.size.width && visible.height >= coordinates.size.height &&
            origin.x >= viewport.left && origin.y >= viewport.top &&
            origin.x + coordinates.size.width <= viewport.right && origin.y + coordinates.size.height <= viewport.bottom
    }
}

private const val TEST_CONTROLS = 8
private const val SCROLL_FRACTION = 0.67f
