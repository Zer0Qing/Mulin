package io.zer0.muse.ui.chat

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Path
import android.util.Base64
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal object AnnotatedChatImage {
    private val marker = "Muse annotated copy".encodeToByteArray()
    private val segment = byteArrayOf(-1, -2, 0, (marker.size + 2).toByte()) + marker
    private val headerLength = ((2 + segment.size + 2) / 3) * 4

    fun isCopy(encoded: String): Boolean {
        if (encoded.length < headerLength) return false
        val prefix = encoded.take(headerLength)
        if (!prefix.startsWith("/9j//g") || prefix.any { it == '\n' || it == '\r' }) return false
        val bytes = runCatching { Base64.decode(prefix, Base64.DEFAULT) }.getOrNull() ?: return false
        return bytes.size >= 2 + segment.size && segment.indices.all { bytes[it + 2] == segment[it] }
    }

    fun markCopy(encoded: String): String {
        val jpeg = Base64.decode(encoded, Base64.DEFAULT)
        require(jpeg.size > 2 && jpeg[0] == (-1).toByte() && jpeg[1] == (-40).toByte())
        return Base64.encodeToString(jpeg.copyOfRange(0, 2) + segment + jpeg.copyOfRange(2, jpeg.size), Base64.NO_WRAP)
    }
}

private const val STROKE_RATIO = 0.009f
private const val MAX_STROKES = 64
private const val MAX_POINTS = 512

@Composable
internal fun ChatImageAnnotationDialog(
    source: String,
    onSaveCopy: suspend (String) -> Boolean,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val ink = MaterialTheme.colorScheme.error
    val loaded by produceState<io.zer0.common.Result<Bitmap>?>(null, source) {
        value = resultOf { withContext(Dispatchers.Default) { decodeChatImageForEditing(source) } }
            .onError { _, cause -> Logger.w("ChatAnnotation", "读取待标注的图片失败", cause) }
    }
    val image = loaded?.getOrNull()
    DisposableEffect(image) {
        val preview = image
        onDispose { preview?.recycle() }
    }
    var strokes by remember(source) { mutableStateOf<List<List<Offset>>>(emptyList()) }
    var active by remember(source) { mutableStateOf<List<Offset>>(emptyList()) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val close = { if (!saving) onClose() }
    MuseDialog(
        onDismissRequest = close,
        title = stringResource(R.string.chat_annotation_title),
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                val bitmap = image
                if (bitmap == null) {
                    Text(stringResource(if (loaded == null) R.string.chat_annotation_loading else R.string.chat_annotation_read_failed))
                } else {
                    val preview = remember(bitmap) { bitmap.asImageBitmap() }
                    val canvasLabel = stringResource(R.string.chat_annotation_title)
                    Canvas(
                        Modifier.fillMaxWidth().aspectRatio(bitmap.width.toFloat() / bitmap.height)
                            .semantics { contentDescription = canvasLabel }
                            .pointerInput(source, saving) {
                                if (!saving) detectDragGestures(
                                    onDragStart = { point ->
                                        active = if (strokes.size < MAX_STROKES) listOf(
                                            Offset(point.x / size.width, point.y / size.height),
                                        ) else emptyList()
                                    },
                                    onDrag = { change, _ ->
                                        change.consume()
                                        if (active.isNotEmpty() && active.size < MAX_POINTS) {
                                            active = active + Offset(
                                                (change.position.x / size.width).coerceIn(0f, 1f),
                                                (change.position.y / size.height).coerceIn(0f, 1f),
                                            )
                                        }
                                    },
                                    onDragEnd = {
                                        if (active.size > 1) strokes = strokes + listOf(active)
                                        active = emptyList()
                                    },
                                    onDragCancel = { active = emptyList() },
                                )
                            },
                    ) {
                        drawImage(preview, dstSize = IntSize(size.width.toInt(), size.height.toInt()))
                        (strokes + listOf(active)).forEach { stroke ->
                            stroke.zipWithNext().forEach { (from, to) ->
                                drawLine(
                                    color = ink,
                                    start = Offset(from.x * size.width, from.y * size.height),
                                    end = Offset(to.x * size.width, to.y * size.height),
                                    strokeWidth = size.minDimension * STROKE_RATIO,
                                    cap = StrokeCap.Round,
                                )
                            }
                        }
                    }
                    if (!saving && strokes.isNotEmpty()) {
                        MuseCapsuleButton(
                            text = stringResource(R.string.chat_annotation_undo),
                            variant = IosCapsuleButtonVariant.Text,
                            onClick = { strokes = strokes.dropLast(1); failed = false },
                        )
                    }
                }
                if (failed) Text(stringResource(R.string.chat_annotation_failed), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmText = stringResource(R.string.chat_annotation_save_copy),
        confirmEnabled = image != null && !saving && strokes.isNotEmpty(),
        onConfirm = {
            if (!saving && strokes.isNotEmpty()) {
                saving = true
                failed = false
                val drawing = strokes
                scope.launch {
                    try {
                        resultOf { withContext(Dispatchers.Default) { renderAnnotation(source, drawing, ink.toArgb()) } }
                            .onSuccess { copy -> if (onSaveCopy(copy)) onClose() else failed = true }
                            .onError { _, cause ->
                                Logger.w("ChatAnnotation", "保存图片副本失败", cause)
                                failed = true
                            }
                    } finally {
                        saving = false
                    }
                }
            }
        },
        onDismiss = close,
    )
}

internal fun renderAnnotation(source: String, strokes: List<List<Offset>>, color: Int): String {
    val original = decodeChatImageForEditing(source)
    try {
        val copy = checkNotNull(original.copy(Bitmap.Config.ARGB_8888, true))
        try {
            val canvas = android.graphics.Canvas(copy)
            val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                strokeWidth = minOf(copy.width, copy.height) * STROKE_RATIO
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                style = Paint.Style.STROKE
            }
            strokes.forEach { stroke ->
                val first = stroke.first()
                val path = Path().apply {
                    moveTo(first.x * copy.width, first.y * copy.height)
                    stroke.drop(1).forEach { point -> lineTo(point.x * copy.width, point.y * copy.height) }
                }
                canvas.drawPath(path, ink)
            }
            return AnnotatedChatImage.markCopy(encodeChatImage(copy))
        } finally {
            copy.recycle()
        }
    } finally {
        original.recycle()
    }
}
