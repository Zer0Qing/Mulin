package io.zer0.muse.ui.plugin

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import io.zer0.muse.R
import io.zer0.muse.data.plugin.PluginSessionContext
import io.zer0.muse.data.plugin.ToolPkgHost
import io.zer0.muse.data.plugin.ToolPkgUiGuard
import io.zer0.muse.data.plugin.ToolPkgWebSession
import io.zer0.muse.data.plugin.ToolPkgWindows
import io.zer0.muse.data.plugin.int
import io.zer0.muse.data.plugin.string
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBarIconButton
import io.zer0.muse.ui.common.state.MuseIndeterminateProgressBar
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.largeCard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.roundToInt

@Composable
internal fun ToolPkgWindowLayer(host: ToolPkgHost) {
    val windows by host.windows.windows.collectAsState()
    if (windows.none { it.visible && !it.system }) return
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        val density = LocalDensity.current
        windows.filter { it.visible && !it.system }.sortedBy { it.options["alwaysOnTop"] == JsonPrimitive(true) }.forEach { item ->
            key(item.instance) {
                val spec = item.options
                val minWidth = minOf(maxWidth, MusePaddings.compactSelectorMaxWidth)
                val minHeight = minOf(maxHeight, MusePaddings.touchTarget * 3)
                val width = (spec.int("width")?.dp ?: MusePaddings.dialogContentMaxHeight).coerceIn(minWidth, maxWidth)
                val height = (spec.int("height")?.dp ?: MusePaddings.dialogContentMaxHeight).coerceIn(minHeight, maxHeight)
                val endX = with(density) { (maxWidth - width).toPx() }.coerceAtLeast(0f)
                val endY = with(density) { (maxHeight - height).toPx() }.coerceAtLeast(0f)
                var x by remember(spec["x"], density) { mutableFloatStateOf(spec.int("x")?.times(density.density) ?: endX / 2) }
                var y by remember(spec["y"], density) { mutableFloatStateOf(spec.int("y")?.times(density.density) ?: endY / 2) }
                val drag = if (spec["draggable"] == JsonPrimitive(true)) {
                    Modifier.pointerInput(endX, endY, item.instance) {
                        detectDragGestures(onDragEnd = {
                            host.windows.drag(item, (x / density.density).roundToInt(), (y / density.density).roundToInt())
                        }) { change, delta ->
                            change.consume()
                            x = (x + delta.x).coerceIn(0f, endX)
                            y = (y + delta.y).coerceIn(0f, endY)
                        }
                    }
                } else {
                    Modifier
                }
                MuseSurface(
                    modifier = Modifier.offset {
                        IntOffset(x.coerceIn(0f, endX).roundToInt(), y.coerceIn(0f, endY).roundToInt())
                    }.width(width).height(height).pointerInput(Unit) {
                        // Prevent a tap on the window background from activating the page below it.
                        awaitPointerEventScope { while (true) awaitPointerEvent() }
                    },
                    shape = MuseShapes.largeCard,
                    elevation = MuseElevation.floating,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) { ToolPkgWindow(host, item, drag) }
            }
        }
    }
}

@Composable
internal fun ToolPkgWindow(host: ToolPkgHost, window: ToolPkgWindows.Window, drag: Modifier) {
    val scope = rememberCoroutineScope()
    val page = window.screen["page"] ?: window.screen["route"]
    val web = remember(window.instance, page) { ToolPkgWebSession(window.owner, window.identity, window.source) }
    var running by remember { mutableStateOf(false) }
    var error by remember(window.revision) { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize().padding(horizontal = MuseSpacing.md)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (window.system) stringResource(R.string.app_name) + " · " + window.label else window.label,
                drag.weight(1f).padding(vertical = MuseSpacing.md),
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            MuseTopBarIconButton(MuseIcons.x, stringResource(R.string.common_close), { host.windows.close(window) })
        }
        if (running) MuseIndeterminateProgressBar()
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = MuseSpacing.md),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            error?.let { Text(stringResource(R.string.toolpkg_action_failed, it), color = MaterialTheme.colorScheme.error) }
            val tree = window.screen["tree"] as? JsonObject ?: return@Column
            key(page) {
                CompositionLocalProvider(
                    LocalToolPkgWebSession provides web,
                    LocalToolPkgPrivateMaterial provides !window.system,
                ) {
                    ToolPkgView(tree, !running) { key, value, close ->
                        if (key == null && close) host.windows.close(window)
                        if (!running && key != null && host.windows.active(window)) {
                            val action = screenAction(window.screen, key, value, web)
                            val ticket = action.string("webReply")
                            if (ticket != null && !web.waiting(ticket)) return@ToolPkgView
                            running = true
                            error = null
                            scope.launch {
                                try {
                                    val guard = ToolPkgUiGuard {
                                        host.windows.active(window) && (ticket == null || web.waiting(ticket))
                                    }
                                    val next = withContext(window.source?.let { guard + PluginSessionContext(it) } ?: guard) {
                                        host.dispatch(window.owner, window.identity, action)
                                    }
                                    require(next is JsonObject)
                                    if (host.windows.active(window)) {
                                        if (close) {
                                            host.windows.close(window)
                                        } else if (host.windows.update(window, JsonObject(next - "receipt")) && ticket != null) {
                                            web.settle(ticket, next["receipt"] ?: JsonNull)
                                        }
                                    }
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (failure: Exception) {
                                    if (host.windows.active(window)) error = failure.message?.take(200).orEmpty()
                                } finally {
                                    if (ticket != null) web.settle(ticket, JsonNull)
                                    running = false
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
