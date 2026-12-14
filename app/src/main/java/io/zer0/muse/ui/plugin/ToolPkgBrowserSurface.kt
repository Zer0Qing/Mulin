package io.zer0.muse.ui.plugin

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.SystemClock
import android.util.Base64
import android.view.InputDevice
import android.view.KeyEvent
import android.view.KeyCharacterMap
import android.view.MotionEvent
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.FrameLayout
import io.zer0.common.AppJson
import io.zer0.muse.data.plugin.ToolPkgBrowser
import io.zer0.muse.data.plugin.int
import io.zer0.muse.data.plugin.string
import io.zer0.muse.tools.BrowserManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

internal class ToolPkgBrowserSurface(private val manager: BrowserManager) : ToolPkgBrowser.Surface {
    private val commands = Mutex()
    private val messages = ArrayDeque<JsonObject>()
    private var webView: WebView? = null
    private var requested: Long? = null
    private var painted: Long? = null
    private var pointer: Pair<Float, Float>? = null

    private data class Size(val width: Int, val height: Int)
    private data class Viewport(val size: Size, val pixelsPerCssPixel: Double)

    @SuppressLint("SetJavaScriptEnabled")
    fun attach(frame: FrameLayout) {
        val view = manager.attachToDisplay(frame)
        if (view === webView) return
        webView = view
        // Fixed host queries need DOM access. The sanitized document and its CSP prohibit page scripts.
        view.settings.javaScriptEnabled = true
        view.settings.useWideViewPort = true
        view.settings.loadWithOverviewMode = false
        view.settings.setSupportZoom(false)
        view.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        view.isFocusableInTouchMode = true
        view.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
                if (requested != null) {
                    if (messages.size == MAX_CONSOLE_MESSAGES) messages.removeFirst()
                    messages.addLast(buildJsonObject {
                        put("level", consoleMessage.messageLevel().name.lowercase())
                        put("message", consoleMessage.message().take(MAX_CONSOLE_CHARS))
                    })
                }
                return true
            }
        }
    }

    fun load(page: ToolPkgBrowser.Preview) {
        checkNotNull(webView) { "Open the package preview" }
        requested = page.renderId
        painted = null
        pointer = null
        messages.clear()
        val head = """
            <meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; form-action 'none'; base-uri 'none'">
            <meta name="toolpkg-render" content="${page.renderId}">
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <style>[data-mulin-ref]:hover, [data-mulin-ref][data-mulin-hover] { outline: 1px solid currentColor; }</style>
        """.trimIndent()
        val html = if (page.html.isEmpty()) "<html><head>$head</head><body></body></html>"
            else page.html.replaceFirst("<head>", "<head>$head")
        manager.displayPackagePage(html)
    }

    fun close() {
        requested = null
        painted = null
        webView = null
        manager.close()
    }

    override suspend fun ready(page: ToolPkgBrowser.Preview): Boolean = withContext(Dispatchers.Main.immediate) {
        val view = webView ?: return@withContext false
        if (!available(view, page)) return@withContext false
        if (painted == page.renderId) return@withContext true
        if (query(view, page, "return true;") != JsonPrimitive(true)) return@withContext false
        if (!paint(view, page)) return@withContext false
        painted = page.renderId
        true
    }

    override suspend fun text(page: ToolPkgBrowser.Preview): String = withContext(Dispatchers.Main.immediate) {
        val view = currentView(page)
        val value = query(view, page, "return document.body.innerText;") as? JsonPrimitive
        checkNotNull(value?.takeIf { it.isString }) { "Browser page changed during the operation" }
        value.content
    }

    override suspend fun act(
        page: ToolPkgBrowser.Preview,
        op: String,
        options: JsonObject,
        ref: String?,
        check: suspend () -> Unit,
    ): JsonObject = withContext(Dispatchers.Main.immediate) {
        commands.withLock {
            check()
            val view = currentView(page)
            val details = when (op) {
                "hover" -> hover(view, page, requireNotNull(ref), check)
                "pressKey" -> press(view, page, options, check)
                "resize" -> resize(view, page, options, check)
                "takeScreenshot" -> screenshot(view, page, options, ref, check)
                "consoleMessages" -> console(options)
                "verifyForm" -> verifyForm(view, page, options)
                else -> error("Unknown package browser operation")
            }
            check()
            currentView(page)
            JsonObject(details + ("session_id" to JsonPrimitive(page.sessionId)))
        }
    }

    private fun available(view: WebView, page: ToolPkgBrowser.Preview) =
        webView === view && requested == page.renderId && view.isAttachedToWindow &&
            view.isShown && view.hasWindowFocus() && view.width > 0 && view.height > 0

    private fun currentView(page: ToolPkgBrowser.Preview): WebView =
        checkNotNull(webView?.takeIf { available(it, page) && painted == page.renderId }) {
            "Browser page is no longer visible"
        }

    private suspend fun query(view: WebView, page: ToolPkgBrowser.Preview, body: String): JsonElement? {
        if (!available(view, page)) return null
        val script = """
            (() => {
              const mark = document.querySelector('meta[name="toolpkg-render"]');
              if (document.readyState !== 'complete' || !mark || mark.content !== '${page.renderId}') return null;
              $body
            })()
        """.trimIndent()
        return withTimeoutOrNull(RENDER_CALLBACK_MS) {
            suspendCancellableCoroutine<JsonElement?> { continuation ->
                view.evaluateJavascript(script) { result ->
                    if (continuation.isActive) {
                        continuation.resume(result?.let { AppJson.decodeFromString<JsonElement>(it) })
                    }
                }
            }
        }?.takeIf { available(view, page) }
    }

    private suspend fun paint(view: WebView, page: ToolPkgBrowser.Preview): Boolean =
        withTimeoutOrNull(RENDER_CALLBACK_MS) {
            suspendCancellableCoroutine { continuation ->
                view.postVisualStateCallback(page.renderId, object : WebView.VisualStateCallback() {
                    override fun onComplete(requestId: Long) {
                        if (continuation.isActive) continuation.resume(available(view, page) && requestId == page.renderId)
                    }
                })
                view.invalidate()
            }
        } == true

    private suspend fun hover(
        view: WebView, page: ToolPkgBrowser.Preview, ref: String, check: suspend () -> Unit,
    ): JsonObject {
        val bounds = elementBounds(view, page, ref)
        val x = bounds.exactCenterX()
        val y = bounds.exactCenterY()
        check()
        currentView(page)
        if (pointer == null) mouse(view, MotionEvent.ACTION_HOVER_ENTER, x, y)
        mouse(view, MotionEvent.ACTION_HOVER_MOVE, x, y)
        pointer = x to y
        // A touch-only WebView may ignore hardware hover. The offline document has no
        // page scripts, so expose the same highlight and identify how it was rendered.
        check()
        val mode = query(view, page, elementQuery(ref, """
            document.querySelectorAll('[data-mulin-hover]').forEach(node => node.removeAttribute('data-mulin-hover'));
            if (el.matches(':hover')) return 'pointer';
            const box = el.getBoundingClientRect();
            const x = box.left + box.width / 2, y = box.top + box.height / 2;
            if (!el.contains(document.elementFromPoint(x, y))) return null;
            for (const type of ['mouseover', 'mouseenter', 'mousemove']) {
                el.dispatchEvent(new MouseEvent(type, {view: window, clientX: x, clientY: y, bubbles: type !== 'mouseenter'}));
            }
            el.setAttribute('data-mulin-hover', '');
            return 'preview';
        """.trimIndent())) as? JsonPrimitive
        check(mode?.content == "pointer" || mode?.content == "preview") { "The hover target changed" }
        check(paint(view, page)) { "The preview could not be drawn" }
        check()
        val visible = query(view, page, elementQuery(ref, """
            const style = getComputedStyle(el);
            return (el.matches(':hover') || el.hasAttribute('data-mulin-hover')) &&
                style.outlineStyle === 'solid' && parseFloat(style.outlineWidth) > 0;
        """.trimIndent()))
        check(visible == JsonPrimitive(true)) { "The preview did not highlight this element" }
        return buildJsonObject { put("ref", ref); put("hovered", true); put("mode", requireNotNull(mode)) }
    }

    private fun mouse(view: WebView, action: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        val properties = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE }
        val coordinates = MotionEvent.PointerCoords().apply { this.x = x; this.y = y }
        val motion = MotionEvent.obtain(now, now, action, 1, arrayOf(properties), arrayOf(coordinates),
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
        try {
            view.dispatchGenericMotionEvent(motion)
        } finally {
            motion.recycle()
        }
    }

    private suspend fun press(
        view: WebView, page: ToolPkgBrowser.Preview, options: JsonObject, check: suspend () -> Unit,
    ): JsonObject {
        val key = requireNotNull(options.string("key")) { "Choose a browser key" }
        val code = requireNotNull(keys[key]) { "Only navigation keys work in the package preview" }
        check()
        currentView(page)
        check(view.requestFocus()) { "The package preview cannot receive keys" }
        val before = keyboardState(view, page)
        check()
        currentView(page)
        val now = SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            view.dispatchKeyEvent(KeyEvent(now, now, action, code, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD,
                0, 0, InputDevice.SOURCE_KEYBOARD))
        }
        val changed = withTimeoutOrNull(RENDER_CALLBACK_MS) {
            var after = before
            while (after == before) {
                delay(FRAME_POLL_MS)
                check()
                after = keyboardState(view, page)
            }
            paint(view, page)
        }
        check(changed == true) { "The key did not move focus or scroll this page" }
        return buildJsonObject { put("key", key) }
    }

    private suspend fun keyboardState(view: WebView, page: ToolPkgBrowser.Preview): JsonObject =
        checkNotNull(query(view, page, """
            const el = document.activeElement;
            return { x: scrollX, y: scrollY, focus: el ? el.getAttribute('data-mulin-ref') : null };
        """.trimIndent()) as? JsonObject) { "Browser page changed during the operation" }

    private suspend fun resize(
        view: WebView, page: ToolPkgBrowser.Preview, options: JsonObject, check: suspend () -> Unit,
    ): JsonObject {
        val target = Size(dimension(options, "width"), dimension(options, "height"))
        val frame = requireNotNull(view.parent as? FrameLayout) { "The preview is not attached" }
        check()
        currentView(page)
        val previous = view.layoutParams
        var applied = false
        val initial = viewport(view, page)
        val scale = initial.pixelsPerCssPixel
        var physical = if (initial.size == target) Size(view.width, view.height) else Size(
            ceil(target.width * scale).toInt().coerceIn(1, frame.width),
            ceil(target.height * scale).toInt().coerceIn(1, frame.height),
        )
        var observed = initial.size
        try {
            val measured = withTimeoutOrNull(RESIZE_TIMEOUT_MS) {
                repeat(MAX_RESIZE_LAYOUTS) {
                    check()
                    currentView(page)
                    val currentPhysical = Size(view.width, view.height)
                    view.layoutParams = FrameLayout.LayoutParams(physical.width, physical.height)
                    while (view.isLayoutRequested || view.width != physical.width || view.height != physical.height) {
                        delay(FRAME_POLL_MS)
                        check()
                        currentView(page)
                    }
                    if (!paint(view, page)) return@withTimeoutOrNull null
                    check()
                    var layout = viewport(view, page)
                    if (layout.size == target || physical != currentPhysical) {
                        // Commit only after Chromium can draw the measured viewport.
                        if (!paint(view, page)) return@withTimeoutOrNull null
                        check()
                        layout = viewport(view, page)
                    }
                    observed = layout.size
                    if (view.isLayoutRequested || view.width != physical.width || view.height != physical.height) {
                        return@repeat
                    }
                    if (observed == target && physical.width <= frame.width && physical.height <= frame.height) {
                        return@withTimeoutOrNull observed
                    }
                    val next = Size(
                        resizeAxis(physical.width, target.width - observed.width, layout.pixelsPerCssPixel, frame.width),
                        resizeAxis(physical.height, target.height - observed.height, layout.pixelsPerCssPixel, frame.height),
                    )
                    if (next == physical) return@withTimeoutOrNull null
                    physical = next
                }
                null
            }
            check()
            currentView(page)
            val result = checkNotNull(measured) {
                "Requested viewport ${target.width}×${target.height} CSS px could not be displayed. " +
                    "Last measured ${observed.width}×${observed.height} CSS px."
            }
            applied = true
            return buildJsonObject { put("width", result.width); put("height", result.height) }
        } finally {
            if (!applied && webView === view) view.layoutParams = previous
        }
    }

    private fun resizeAxis(pixels: Int, cssDifference: Int, scale: Double, limit: Int): Int {
        // A one-CSS-pixel error can come from crossing a fractional pixel boundary.
        val correction = if (cssDifference in -1..1) cssDifference else (cssDifference * scale).roundToInt()
        return (pixels + correction).coerceIn(1, limit)
    }

    private fun dimension(options: JsonObject, name: String): Int {
        val number = options[name] as? JsonPrimitive
        val size = options.int(name)
        require(number?.isString == false && size != null && size in MIN_VIEWPORT..MAX_VIEWPORT) {
            "Viewport dimensions are out of range"
        }
        return size
    }

    private suspend fun viewport(view: WebView, page: ToolPkgBrowser.Preview): Viewport {
        val metrics = checkNotNull(query(view, page, """
            return {
              width: window.innerWidth,
              height: window.innerHeight,
              pixelsPerCssPixel: window.devicePixelRatio * (window.visualViewport?.scale ?? 1)
            };
        """.trimIndent()) as? JsonObject) {
            "Browser page changed during the operation"
        }
        val scale = (metrics["pixelsPerCssPixel"] as? JsonPrimitive)?.content?.toDoubleOrNull()
        check(scale != null && scale.isFinite() && scale > 0) { "Browser viewport scale is unavailable" }
        return Viewport(Size(checkNotNull(metrics.int("width")), checkNotNull(metrics.int("height"))), scale)
    }

    private suspend fun screenshot(
        view: WebView, page: ToolPkgBrowser.Preview, options: JsonObject, ref: String?, check: suspend () -> Unit,
    ): JsonObject {
        require(!options.containsKey("fullPage") || options["fullPage"] == JsonPrimitive(false)) {
            "Only the visible preview can be captured"
        }
        require(options.string("element") == null || ref != null) { "Use the reference from the snapshot" }
        val format = when (options["type"]) {
            null, JsonPrimitive("png") -> Bitmap.CompressFormat.PNG
            JsonPrimitive("jpeg") -> Bitmap.CompressFormat.JPEG
            else -> error("Choose PNG or JPEG")
        }
        check(paint(view, page)) { "The preview is not ready to capture" }
        val bounds = ref?.let { elementBounds(view, page, it) } ?: Rect(0, 0, view.width, view.height)
        require(bounds.width().toLong() * bounds.height() <= MAX_SCREENSHOT_PIXELS) { "Reduce the viewport before capturing it" }
        check()
        currentView(page)
        val frame = requireNotNull(view.parent as? FrameLayout) { "The preview is not attached" }
        val bitmap = Bitmap.createBitmap(bounds.width(), bounds.height(), Bitmap.Config.ARGB_8888)
        val data = try {
            val canvas = Canvas(bitmap)
            canvas.translate(-(view.left + bounds.left).toFloat(), -(view.top + bounds.top).toFloat())
            frame.draw(canvas)
            withContext(Dispatchers.Default) {
                val output = ByteArrayOutputStream()
                check(bitmap.compress(format, 85, output) && output.size() <= MAX_SCREENSHOT_BYTES) {
                    "The preview image is too large"
                }
                Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
            }
        } finally {
            bitmap.recycle()
        }
        return buildJsonObject {
            put("mimeType", if (format == Bitmap.CompressFormat.PNG) "image/png" else "image/jpeg")
            put("contentBase64", data)
            put("width", bounds.width())
            put("height", bounds.height())
        }
    }

    private suspend fun elementBounds(view: WebView, page: ToolPkgBrowser.Preview, ref: String): Rect {
        val bounds = query(view, page, elementQuery(ref, """
            const r = el.getBoundingClientRect();
            if (r.width <= 0 || r.height <= 0 || r.left < 0 || r.top < 0 || r.right > innerWidth || r.bottom > innerHeight) return null;
            if (!el.contains(document.elementFromPoint(r.left + r.width / 2, r.top + r.height / 2))) return null;
            return {left: r.left, top: r.top, right: r.right, bottom: r.bottom, scale: devicePixelRatio};
        """.trimIndent())) as? JsonObject
        requireNotNull(bounds) { "Bring the whole element into view" }
        fun number(name: String) = requireNotNull((bounds[name] as? JsonPrimitive)?.content?.toDoubleOrNull())
        val scale = number("scale")
        val rect = Rect(floor(number("left") * scale).toInt(), floor(number("top") * scale).toInt(),
            ceil(number("right") * scale).toInt(), ceil(number("bottom") * scale).toInt())
        require(!rect.isEmpty && Rect(0, 0, view.width, view.height).contains(rect)) { "Bring the whole element into view" }
        return rect
    }

    private fun elementQuery(ref: String, body: String): String = """
        const ref = ${JsonPrimitive(ref)};
        const el = Array.from(document.querySelectorAll('[data-mulin-ref]')).find(node => node.dataset.mulinRef === ref);
        if (!el) return null;
        $body
    """.trimIndent()

    private suspend fun verifyForm(view: WebView, page: ToolPkgBrowser.Preview, options: JsonObject): JsonObject {
        val verified = query(view, page, """
            const fields = ${options["fields"]};
            const nodes = Array.from(document.querySelectorAll('[data-mulin-ref]'));
            return fields.every(field => {
              const el = nodes.find(node => node.dataset.mulinRef === field.ref);
              if (!el || el.disabled || el.readOnly) return false;
              if ('selected' in field) {
                return JSON.stringify(Array.from(el.selectedOptions, option => option.value)) === JSON.stringify(field.selected);
              }
              return 'checked' in field ? el.checked === field.checked : el.value === field.value;
            });
        """.trimIndent())
        check(verified == JsonPrimitive(true)) { "The form value could not be displayed" }
        return buildJsonObject {}
    }

    private fun console(options: JsonObject): JsonObject {
        require(!options.containsKey("filename")) { "Console messages are returned in the result" }
        val level = options.string("level") ?: "info"
        val minimum = requireNotNull(severity[level]) { "Unknown console level" }
        return buildJsonObject {
            put("messages", buildJsonArray {
                messages.filter { (severity[it.string("level")] ?: 0) >= minimum }.forEach { add(it) }
            })
        }
    }

    companion object {
        private const val RENDER_CALLBACK_MS = 900L
        private const val FRAME_POLL_MS = 32L
        private const val RESIZE_TIMEOUT_MS = 3_000L
        private const val MAX_RESIZE_LAYOUTS = 10
        private const val MIN_VIEWPORT = 100
        private const val MAX_VIEWPORT = 1600
        private const val MAX_SCREENSHOT_PIXELS = 2_500_000L
        private const val MAX_SCREENSHOT_BYTES = 384 * 1024
        private const val MAX_CONSOLE_CHARS = 256
        private const val MAX_CONSOLE_MESSAGES = 32
        private val severity = mapOf("verbose" to 0, "debug" to 0, "tip" to 0, "log" to 1, "info" to 1,
            "warning" to 2, "warn" to 2, "error" to 3)
        private val keys = mapOf(
            "Tab" to KeyEvent.KEYCODE_TAB,
            "ArrowUp" to KeyEvent.KEYCODE_DPAD_UP, "ArrowDown" to KeyEvent.KEYCODE_DPAD_DOWN,
            "ArrowLeft" to KeyEvent.KEYCODE_DPAD_LEFT, "ArrowRight" to KeyEvent.KEYCODE_DPAD_RIGHT,
            "PageUp" to KeyEvent.KEYCODE_PAGE_UP, "PageDown" to KeyEvent.KEYCODE_PAGE_DOWN,
            "Home" to KeyEvent.KEYCODE_MOVE_HOME, "End" to KeyEvent.KEYCODE_MOVE_END,
        )
    }
}
