package io.zer0.muse.runtime

import android.graphics.BitmapFactory
import android.graphics.Color
import android.util.Base64
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.data.plugin.ToolPkgBrowser
import io.zer0.muse.data.plugin.ToolPkgVisits
import io.zer0.muse.data.plugin.bool
import io.zer0.muse.data.plugin.int
import io.zer0.muse.data.plugin.string
import io.zer0.muse.tools.BrowserManager
import io.zer0.muse.ui.plugin.ToolPkgBrowserSurface
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ToolPkgOfflineBrowserInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun rendersAndOperatesOnlyOnTheCurrentOfflineViewport() {
        val browser = ToolPkgBrowser()
        val owner = ToolPkgVisits.Owner("fixture", "fixture-signature", "view:browser", 1, 1)
        val activity = compose.activity
        val surface = ToolPkgBrowserSurface(BrowserManager.packagePreview(activity))
        lateinit var viewportFrame: FrameLayout
        val html = buildString {
            append("""<h1 id="heading">Offline fixture</h1><script>document.body.innerText = 'altered';</script>""")
            append("""<input id="field" value="initial"><img src="https://fixture.invalid/should-not-load">""")
            repeat(50) { append("<p>Line $it</p>") }
        }
        browser.apply(owner, options("start"), browser.navigatePage("toolpkg:fixture", html))
        compose.setContent {
            val page by browser.preview.collectAsState()
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context ->
                    FrameLayout(context).also {
                        viewportFrame = it
                        surface.attach(it)
                    }
                },
            )
            DisposableEffect(surface) {
                browser.attach(owner, surface)
                onDispose {
                    browser.detach(surface)
                    surface.close()
                }
            }
            LaunchedEffect(page?.renderId) { page?.let(surface::load) }
        }
        suspend fun run(op: String, fields: JsonObjectBuilder.() -> Unit = {}): JsonObject {
            try {
                return supervisorScope {
                    val execution = async(Dispatchers.Default) {
                        browser.execute(owner, options(op, fields)) {
                            check(activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
                        }
                    }
                    // Form actions publish a new preview. Advance the Compose test clock so
                    // its LaunchedEffect can load the replacement before the host deadline.
                    compose.waitUntil(10_000) { execution.isCompleted }
                    execution.await()
                }
            } catch (failure: IllegalArgumentException) {
                throw IllegalArgumentException("Offline page operation $op failed at render ${browser.preview.value?.renderId}", failure)
            }
        }

        runBlocking {
            assertTrue(run("waitFor") { put("text", "Offline fixture") }.bool("matched"))
            assertTrue(run("waitFor") { put("textGone", "altered") }.bool("matched"))
            val viewport = run("resize") {
                put("width", 240)
                put("height", 260)
            }
            assertEquals(240, viewport.int("width"))
            assertEquals(260, viewport.int("height"))
            val renderedSize = CompletableDeferred<String>()
            compose.runOnIdle {
                val view = requireNotNull(viewportFrame.getChildAt(0) as? WebView)
                assertFalse(view.isLayoutRequested)
                assertTrue(view.width in 1..viewportFrame.width && view.height in 1..viewportFrame.height)
                view.evaluateJavascript("[window.innerWidth, window.innerHeight]") { value ->
                    renderedSize.complete(value)
                }
            }
            assertEquals("[240,260]", withTimeout(3_000) { renderedSize.await() })

            val snapshot = run("snapshot") {
                put("selector", "#heading")
                put("depth", 0)
            }
            val element = requireNotNull((snapshot["elements"] as? JsonArray)?.single()?.jsonObject)
            val ref = requireNotNull(element.string("ref"))
            val description = requireNotNull(element.string("element"))
            assertTrue(
                run("hover") {
                    put("ref", ref)
                    put("element", description)
                }.bool("hovered"),
            )
            val image = run("takeScreenshot") {
                put("ref", ref)
                put("element", description)
                put("type", "png")
            }
            val bytes = Base64.decode(requireNotNull(image.string("contentBase64")), Base64.DEFAULT)
            val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
            try {
                assertEquals(image.int("width"), bitmap.width)
                assertEquals(image.int("height"), bitmap.height)
                val pixels = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                assertTrue(pixels.any { Color.alpha(it) > 0 && Color.red(it) < 175 })
            } finally {
                bitmap.recycle()
            }
            assertEquals("PageDown", run("pressKey") { put("key", "PageDown") }.string("key"))
            run("type") {
                put("selector", "#field")
                put("text", "local value")
            }
            assertTrue(runCatching { run("takeScreenshot") { put("fullPage", true) } }.isFailure)
            assertTrue(runCatching { run("pressKey") { put("key", "Control+L") } }.isFailure)
        }
        compose.runOnIdle { browser.close(owner) }
        runBlocking {
            assertTrue(runCatching { run("snapshot") }.isFailure)
            assertFalse(browser.preview.value != null)
        }
    }

    private fun options(op: String, fields: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
        fields()
        put("op", op)
    }
}
