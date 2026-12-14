package io.zer0.muse.automation.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.automation.AutomationRuntime
import io.zer0.muse.automation.vdisplay.VirtualDisplayClient.ScreenshotResult
import io.zer0.muse.automation.vdisplay.VirtualDisplayInputCommand
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import kotlin.math.min

/**
 * 虚拟屏预览 + 触摸/按键/文本接管面板。
 */
@Composable
fun VirtualDisplayHandoffPanel(
    displayId: Int,
    packageName: String,
    screenshot: suspend () -> ScreenshotResult.Success?,
    tap: suspend (x: Int, y: Int) -> Boolean,
    /** 把目标应用交回主屏。返回 false 表示服务不可用或应用起不来。 */
    bringToMain: suspend () -> Boolean,
    onClose: () -> Unit,
    swipe: suspend (x1: Int, y1: Int, x2: Int, y2: Int) -> Boolean = { x1, y1, x2, y2 ->
        AutomationRuntime.swipe(displayId, x1, y1, x2, y2)
    },
    keyEvent: suspend (String) -> Boolean = { key ->
        AutomationRuntime.keyEvent(displayId, key)
    },
    inputText: suspend (String) -> Boolean = { text ->
        AutomationRuntime.inputText(displayId, text)
    },
    interactive: Boolean = true,
    showHandoffActions: Boolean = true,
    displayTitle: String? = null,
) {
    var frame by remember(displayId) { mutableStateOf<PreviewFrame?>(null) }
    var frameFresh by remember(displayId) { mutableStateOf(false) }
    var failures by remember(displayId) { mutableIntStateOf(0) }
    var lastAction by remember(displayId) { mutableStateOf<String?>(null) }
    var actionResult by remember(displayId) { mutableStateOf<String?>(null) }
    val input = remember(displayId) { DisplayInputDraft() }
    val scope = rememberCoroutineScope()
    val localizedResources = LocalResources.current

    fun canInject(): Boolean = interactive && failures == 0 &&
        frame?.let {
            it.hasMatchingAspectRatio && isPreviewFrameFresh(it.capture.timestampNanos, System.nanoTime())
        } == true

    suspend fun sendIfFresh(action: suspend () -> Boolean): Boolean = canInject() &&
        io.zer0.common.resultOf { action() }
            .onError { _, error -> io.zer0.common.Logger.w("VdHandoff", "虚拟屏输入失败", error) }
            .getOrNull() == true

    DisposableEffect(displayId) {
        onDispose {
            frame?.bitmap?.recycle()
            frame = null
        }
    }

    val timestamp = frame?.capture?.timestampNanos
    LaunchedEffect(displayId, timestamp) {
        val remaining = timestamp?.let { PREVIEW_INPUT_AGE_NS - (System.nanoTime() - it) } ?: 0L
        frameFresh = remaining in 1..PREVIEW_INPUT_AGE_NS
        if (frameFresh) delay(TimeUnit.NANOSECONDS.toMillis(remaining))
        frameFresh = false
    }

    LaunchedEffect(displayId) {
        while (true) {
            val capture = try {
                screenshot()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                io.zer0.common.Logger.w("VdHandoff", "预览暂不可用", e)
                null
            }
            val previous = frame
            if (capture == null) {
                failures += 1
            } else if (previous?.capture?.timestampNanos == capture.timestampNanos) {
                failures = 0
            } else {
                val bitmap = withContext(Dispatchers.Default) {
                    BitmapFactory.decodeByteArray(capture.bytes, 0, capture.bytes.size)
                }
                if (bitmap == null || bitmap.width != capture.encodedWidth || bitmap.height != capture.encodedHeight) {
                    bitmap?.recycle()
                    failures += 1
                } else {
                    frame = PreviewFrame(bitmap, capture)
                    previous?.bitmap?.recycle()
                    failures = 0
                }
            }
            delay(PREVIEW_INTERVAL_MS)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(MusePaddings.screen),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        Text(
            text = displayTitle ?: if (packageName.isBlank()) {
                stringResource(R.string.automation_vdisplay_title_no_pkg, displayId)
            } else {
                stringResource(R.string.automation_vdisplay_title_with_pkg, displayId, packageName)
            },
            style = MaterialTheme.typography.titleSmall,
        )
        val current = frame
        val inputReady = interactive && current?.hasMatchingAspectRatio == true && failures == 0 && frameFresh
        if (failures > 0 || (current != null && !frameFresh)) {
            Text(stringResource(R.string.automation_vdisplay_disconnected), style = MaterialTheme.typography.bodySmall)
        }
        if (current == null) {
            Text(
                text = if (failures > 3) {
                    stringResource(R.string.automation_vdisplay_disconnected)
                } else {
                    stringResource(R.string.automation_vdisplay_loading)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            val logical = Size(current.capture.logicalWidth.toFloat(), current.capture.logicalHeight.toFloat())
            val encoded = Size(current.capture.encodedWidth.toFloat(), current.capture.encodedHeight.toFloat())
            val image = remember(current) { current.bitmap.asImageBitmap() }
            var dragStart by remember(displayId) { mutableStateOf<Offset?>(null) }
            var dragEnd by remember(displayId) { mutableStateOf<Offset?>(null) }
            Image(
                bitmap = image,
                contentDescription = stringResource(R.string.automation_vdisplay_content_desc),
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxWidth()
                    .pointerInput(displayId, logical, encoded, inputReady) {
                        if (!inputReady) return@pointerInput
                        detectTapGestures { offset ->
                            val position = mapTapToDisplay(
                                offset,
                                Size(size.width.toFloat(), size.height.toFloat()),
                                logical,
                                encoded,
                            )
                            if (position != null) {
                                val (x, y) = position
                                scope.launch {
                                    if (sendIfFresh { tap(x, y) }) {
                                        lastAction = localizedResources.getString(R.string.automation_vdisplay_last_tap, x, y)
                                    }
                                }
                            }
                        }
                    }
                    .pointerInput(displayId, logical, encoded, inputReady) {
                        if (!inputReady) return@pointerInput
                        detectDragGestures(
                            onDragStart = { start ->
                                dragStart = start
                                dragEnd = start
                            },
                            onDrag = { change, _ ->
                                dragEnd = change.position
                            },
                            onDragCancel = {
                                dragStart = null
                                dragEnd = null
                            },
                            onDragEnd = {
                                val start = dragStart
                                val end = dragEnd
                                dragStart = null
                                dragEnd = null
                                if (start != null && end != null) {
                                    val viewSize = Size(size.width.toFloat(), size.height.toFloat())
                                    val first = mapTapToDisplay(start, viewSize, logical, encoded)
                                    val last = mapTapToDisplay(end, viewSize, logical, encoded)
                                    if (first != null && last != null &&
                                        (end - start).getDistance() >= MIN_SWIPE_DISTANCE_PX
                                    ) {
                                        scope.launch {
                                            if (sendIfFresh { swipe(first.first, first.second, last.first, last.second) }) {
                                                lastAction = localizedResources.getString(R.string.automation_vdisplay_last_swipe)
                                            }
                                        }
                                    }
                                }
                            },
                        )
                    },
            )
            if (!interactive) return@Column
            Text(
                text = lastAction ?: stringResource(R.string.automation_vdisplay_tap_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.smTight),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MuseCapsuleButton(
                    text = stringResource(R.string.automation_vdisplay_key_back),
                    enabled = inputReady,
                    onClick = { scope.launch { sendIfFresh { keyEvent("KEYCODE_BACK") } } },
                    variant = IosCapsuleButtonVariant.Secondary,
                    size = MuseButtonSize.Compact,
                    fillWidth = false,
                )
                MuseCapsuleButton(
                    text = stringResource(R.string.automation_vdisplay_key_home),
                    enabled = inputReady,
                    onClick = { scope.launch { sendIfFresh { keyEvent("KEYCODE_HOME") } } },
                    variant = IosCapsuleButtonVariant.Secondary,
                    size = MuseButtonSize.Compact,
                    fillWidth = false,
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.smTight),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                MuseTextField(
                    value = input.text,
                    onValueChange = input::edit,
                    placeholder = { Text(stringResource(R.string.automation_vdisplay_input_placeholder)) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                MuseCapsuleButton(
                    text = stringResource(R.string.automation_vdisplay_input_send),
                    enabled = inputReady && input.canSend,
                    onClick = {
                        val pending = input.begin()
                        if (pending != null) {
                            scope.launch {
                                var sent = false
                                try {
                                    sent = sendIfFresh { inputText(pending.text) }
                                } finally {
                                    input.complete(pending, sent)
                                }
                            }
                        }
                    },
                    leadingIcon = MuseIcons.send,
                    size = MuseButtonSize.Compact,
                    fillWidth = false,
                )
            }
        }
        input.error?.let { message ->
            Text(stringResource(message), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        if (!interactive || !showHandoffActions) return@Column
        // 能力边界必须写在按钮旁边：交回主屏**不保证**页面与输入状态还在。
        Text(
            text = stringResource(R.string.automation_handoff_bring_main_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        actionResult?.let { text ->
            Text(text = text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.smTight),
        ) {
            MuseCapsuleButton(
                text = stringResource(R.string.automation_handoff_bring_main),
                onClick = {
                    scope.launch {
                        val ok = runCatching { bringToMain() }.getOrDefault(false)
                        actionResult = localizedResources.getString(
                            if (ok) {
                                R.string.automation_handoff_bring_main_ok
                            } else {
                                R.string.automation_handoff_bring_main_failed
                            },
                        )
                    }
                },
                fillWidth = false,
            )
            MuseCapsuleButton(
                text = stringResource(R.string.automation_handoff_close_destroy),
                onClick = onClose,
                variant = IosCapsuleButtonVariant.Secondary,
                fillWidth = false,
            )
        }
    }
}

private data class PreviewFrame(val bitmap: Bitmap, val capture: ScreenshotResult.Success) {
    val hasMatchingAspectRatio: Boolean
        get() = capture.physicalWidth.toLong() * capture.logicalHeight ==
            capture.logicalWidth.toLong() * capture.physicalHeight
}

internal fun isPreviewFrameFresh(timestampNanos: Long, nowNanos: Long): Boolean =
    timestampNanos > 0L && nowNanos - timestampNanos in 0 until PREVIEW_INPUT_AGE_NS

/** Map the fitted encoded image to the logical display used by input injection. */
internal fun mapTapToDisplay(tap: Offset, viewSize: Size, displaySize: Size, encodedSize: Size = displaySize): Pair<Int, Int>? {
    val dimensions = listOf(viewSize.width, viewSize.height, displaySize.width, displaySize.height, encodedSize.width, encodedSize.height)
    if (!tap.x.isFinite() || !tap.y.isFinite() || dimensions.any { !it.isFinite() || it <= 0f }) return null
    val scale = min(viewSize.width / encodedSize.width, viewSize.height / encodedSize.height)
    val renderedWidth = encodedSize.width * scale
    val renderedHeight = encodedSize.height * scale
    val offsetX = (viewSize.width - renderedWidth) / 2f
    val offsetY = (viewSize.height - renderedHeight) / 2f
    val x = (tap.x - offsetX) / renderedWidth
    val y = (tap.y - offsetY) / renderedHeight
    if (x < 0f || x >= 1f || y < 0f || y >= 1f) return null
    return (x * displaySize.width).toInt().coerceAtMost(displaySize.width.toInt() - 1) to
        (y * displaySize.height).toInt().coerceAtMost(displaySize.height.toInt() - 1)
}

private val PREVIEW_INPUT_AGE_NS = TimeUnit.MILLISECONDS.toNanos(1_500L)

/** 预览轮询间隔：2.5 帧/秒 —— 够看清"在发生什么"，又不至于把设备压垮。 */
private const val PREVIEW_INTERVAL_MS = 400L
private const val MIN_SWIPE_DISTANCE_PX = 24f

internal class DisplayInputDraft {
    data class Submission(val text: String, val revision: Long)

    var text by mutableStateOf("")
        private set
    var error by mutableStateOf<Int?>(null)
        private set
    private var revision = 0L
    private var sending by mutableStateOf(false)
    val canSend: Boolean get() = !sending && text.isNotBlank()

    fun edit(value: String) {
        revision++
        text = value
        error = null
    }

    fun begin(): Submission? {
        if (!canSend) return null
        val value = text.trim()
        if (VirtualDisplayInputCommand.textRejectionReason(value) != null) {
            error = if (value.length > 500) R.string.automation_guard_too_long else R.string.automation_guard_symbols
            return null
        }
        sending = true
        error = null
        return Submission(value, revision)
    }

    fun complete(submission: Submission, sent: Boolean) {
        sending = false
        if (!sent) error = R.string.automation_guard_input_failed
        if (sent && submission.revision == revision) edit("")
    }
}
