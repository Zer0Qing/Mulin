package io.zer0.muse.ui.agentbot

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import java.io.Closeable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt

@OptIn(InternalComposeUiApi::class)
internal class BotLiveTimingFrameProbe(private val window: Window) : Closeable {
    class Sample(val target: BotLiveTimingDatabase.Target) {
        val started = AtomicLong()
        val touch = AtomicLong()
        val admitted = AtomicLong()
        val published = AtomicLong()
        val echoPublished = AtomicLong()
        val echoId = AtomicReference<String>()
        val firstCandidate = AtomicLong()
        val frame = AtomicReference<Frame>()
        val diagnostic = AtomicReference("no_pre_draw")
        val finished = CountDownLatch(1)
        var tapBounds: Rect? = null
        internal val readingPixels = AtomicBoolean()
    }

    class Frame(val submitted: Long, val copied: Long)

    private val decor = window.decorView
    private val tree = decor.viewTreeObserver
    private val copyThread = HandlerThread("bot-live-timing-pixels").apply { start() }
    private val copyHandler = Handler(copyThread.looper)
    private val previousCallback = checkNotNull(window.callback)
    private val active = AtomicReference<Sample>()
    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        checkFrame()
        true
    }

    init {
        check(decor.isHardwareAccelerated)
        tree.addOnPreDrawListener(preDraw)
        window.callback = object : Window.Callback by previousCallback {
            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    val sample = active.get()
                    if (sample?.tapBounds?.contains(event.x.toInt(), event.y.toInt()) == true) {
                        sample.touch.compareAndSet(0L, SystemClock.elapsedRealtimeNanos())
                    }
                }
                return previousCallback.dispatchTouchEvent(event)
            }
        }
    }

    fun arm(sample: Sample?) = active.set(sample)

    fun composerBounds(): Rect? = composerNode()?.visibleBounds()

    fun replaceComposer(text: String): Boolean =
        composerNode()?.config?.getOrNull(SemanticsActions.SetText)?.action?.invoke(AnnotatedString(text)) == true

    fun sendBounds(label: String): Rect? = composeOwner()?.rootSemanticsNode?.descendants()?.singleOrNull {
        it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true &&
            it.config.contains(SemanticsActions.OnClick) && !it.config.contains(SemanticsProperties.Disabled)
    }?.visibleBounds()

    fun retryBounds(inputId: String, label: String): Rect? = composeOwner()?.rootSemanticsNode?.descendants()
        ?.singleOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == "bot_input_row:$inputId" }
        ?.descendants()?.singleOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true
        }?.visibleBounds()

    private fun composerNode(): SemanticsNode? = composeOwner()?.rootSemanticsNode?.descendants()?.singleOrNull {
        it.config.contains(SemanticsActions.SetText) && !it.config.contains(SemanticsProperties.Disabled)
    }

    private fun SemanticsNode.visibleBounds(): Rect? {
        val bounds = boundsInWindow
        val area = Rect(
            ceil(bounds.left).toInt(),
            ceil(bounds.top).toInt(),
            floor(bounds.right).toInt(),
            floor(bounds.bottom).toInt(),
        )
        return area.takeUnless { it.isEmpty || !visibleWindow().contains(it) }
    }

    private fun checkFrame() {
        val sample = active.get() ?: return
        if (sample.frame.get() != null || sample.readingPixels.get()) return
        val messageId = sample.echoId.get() ?: sample.target.commit.get()?.messageId
            ?: return sample.diagnostic.set("pre_draw_before_input")
        fun fail(reason: String) {
            sample.diagnostic.set(reason)
        }
        val root = composeOwner()?.unmergedRootSemanticsNode ?: return fail("compose_root_missing")
        val transcript = root.descendants().singleOrNull {
            it.config.getOrNull(SemanticsProperties.TestTag) == "bot_conversation_transcript"
        } ?: return fail("transcript_missing")
        val dock = root.descendants().singleOrNull {
            it.config.getOrNull(SemanticsProperties.TestTag) == "bot_input_dock"
        }
        val dockedRow = dock?.inputRow(messageId)
        val viewport = if (dockedRow != null && dock != null) dock else transcript
        val row = if (dockedRow != null) {
            dockedRow
        } else {
            val indexForKey = transcript.config.getOrNull(SemanticsProperties.IndexForKey)
                ?: return fail("index_for_key_missing")
            if (indexForKey(messageId) < 0) return fail("message_key_missing")
            if (sample.target.role == "USER") {
                transcript.inputRow(messageId) ?: return fail("input_row_not_visible")
            } else {
                transcript
            }
        }
        val matching = row.descendants().filter { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == sample.target.body } == true &&
                node.config.contains(SemanticsActions.GetTextLayoutResult)
        }.toList()
        val text = matching.singleOrNull() ?: return fail("matching_text_nodes_${matching.size}")
        val layouts = mutableListOf<TextLayoutResult>()
        val getLayout = text.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action
            ?: return fail("text_layout_action_missing")
        if (!getLayout(layouts)) return fail("text_layout_query_failed")
        val layout = layouts.singleOrNull { it.layoutInput.text.text == sample.target.body }
            ?: return fail("matching_layout_missing")
        if (layout.lineCount == 0 || layout.isLineEllipsized(0)) return fail("first_line_incomplete")

        val position = text.positionInWindow
        val crop = Rect(
            floor(position.x + layout.getLineLeft(0)).toInt(),
            floor(position.y + layout.getLineTop(0)).toInt(),
            ceil(position.x + layout.getLineRight(0)).toInt(),
            ceil(position.y + layout.getLineBottom(0)).toInt(),
        )
        val visible = visibleWindow()
        if (crop.isEmpty || !visible.contains(crop) ||
            !viewport.boundsInWindow.containsCrop(crop) || !text.boundsInWindow.containsCrop(crop)
        ) {
            return fail("crop=$crop visible=$visible viewport=${viewport.boundsInWindow} text=${text.boundsInWindow}")
        }
        val candidate = SystemClock.elapsedRealtimeNanos()
        sample.firstCandidate.compareAndSet(0L, candidate)
        sample.readingPixels.set(true)
        sample.diagnostic.set("awaiting_frame_commit")
        val mask = Bitmap.createBitmap(crop.width(), crop.height(), Bitmap.Config.ARGB_8888)
        val maskCanvas = android.graphics.Canvas(mask)
        maskCanvas.translate(position.x - crop.left, position.y - crop.top)
        layout.multiParagraph.paint(Canvas(maskCanvas), Color.Black)
        tree.registerFrameCommitCallback {
            if (active.get() !== sample) {
                mask.recycle()
                return@registerFrameCommitCallback
            }
            val submitted = SystemClock.elapsedRealtimeNanos()
            sample.diagnostic.set("awaiting_pixel_copy")
            val pixels = Bitmap.createBitmap(crop.width(), crop.height(), Bitmap.Config.ARGB_8888)
            PixelCopy.request(window, crop, pixels, { result ->
                val copied = SystemClock.elapsedRealtimeNanos()
                try {
                    val matches = result == PixelCopy.SUCCESS && active.get() === sample && matchesGlyphs(mask, pixels)
                    if (matches) {
                        if (sample.frame.compareAndSet(null, Frame(submitted, copied))) {
                            sample.finished.countDown()
                        }
                    } else if (active.get() === sample) {
                        sample.diagnostic.set("pixel_copy_result_${result}_without_glyph_match")
                    }
                } finally {
                    mask.recycle()
                    pixels.recycle()
                    sample.readingPixels.set(false)
                }
            }, copyHandler)
        }
    }

    private fun visibleWindow(): Rect {
        val visible = Rect().also(decor::getWindowVisibleDisplayFrame)
        val screen = IntArray(2).also(decor::getLocationOnScreen)
        val windowPosition = IntArray(2).also(decor::getLocationInWindow)
        visible.offset(windowPosition[0] - screen[0], windowPosition[1] - screen[1])
        return visible
    }

    private fun composeOwner() = decor.composeRoot()?.semanticsOwner

    private fun View.composeRoot(): ViewRootForTest? {
        if (this is ViewRootForTest) return this
        if (this is ViewGroup) {
            for (index in 0 until childCount) {
                getChildAt(index).composeRoot()?.let { return it }
            }
        }
        return null
    }

    private fun SemanticsNode.descendants(): Sequence<SemanticsNode> = sequenceOf(this) + children.asSequence().flatMap { it.descendants() }

    private fun SemanticsNode.inputRow(messageId: String): SemanticsNode? = descendants().singleOrNull {
        it.config.getOrNull(SemanticsProperties.TestTag) == "bot_input_row:$messageId"
    }

    private fun androidx.compose.ui.geometry.Rect.containsCrop(crop: Rect): Boolean =
        crop.left >= floor(left) && crop.top >= floor(top) && crop.right <= ceil(right) && crop.bottom <= ceil(bottom)

    override fun close() {
        active.set(null)
        if (tree.isAlive) tree.removeOnPreDrawListener(preDraw)
        window.callback = previousCallback
        copyThread.quitSafely()
    }

    private companion object {
        // Contrast and spatial agreement distinguish glyphs from an empty bubble, unrelated ink, or a flat overlay.
        fun matchesGlyphs(mask: Bitmap, pixels: Bitmap): Boolean {
            val width = mask.width
            val height = mask.height
            val template = IntArray(width * height)
            val image = IntArray(width * height)
            mask.getPixels(template, 0, width, 0, 0, width, height)
            pixels.getPixels(image, 0, width, 0, 0, width, height)
            for (dy in -1..1) for (dx in -1..1) {
                var inkCount = 0
                var groundCount = 0
                var ink = 0.0
                var ground = 0.0
                var squares = 0.0
                for (y in 1 until height - 1) for (x in 1 until width - 1) {
                    val coverage = template[y * width + x] ushr 24
                    if (coverage in 9..199) continue
                    val pixel = image[(y + dy) * width + x + dx]
                    val luminance = ((pixel shr 16 and 255) * 3 + (pixel shr 8 and 255) * 6 + (pixel and 255)) / 10.0
                    if (coverage >= 200) {
                        inkCount++
                        ink += luminance
                    } else {
                        groundCount++
                        ground += luminance
                    }
                    squares += luminance * luminance
                }
                if (inkCount < 16 || groundCount < 16) continue
                val contrast = abs(ink / inkCount - ground / groundCount)
                val count = inkCount + groundCount
                val mean = (ink + ground) / count
                val variance = squares / count - mean * mean
                val inkFraction = inkCount.toDouble() / count
                if (contrast >= 16 && variance > 0 &&
                    contrast * sqrt(inkFraction * (1 - inkFraction) / variance) >= 0.45
                ) {
                    return true
                }
            }
            return false
        }
    }
}
