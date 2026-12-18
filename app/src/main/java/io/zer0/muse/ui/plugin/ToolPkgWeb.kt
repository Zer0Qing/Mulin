package io.zer0.muse.ui.plugin

import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.SystemClock
import android.webkit.ConsoleMessage
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebMessage
import android.webkit.WebMessagePort
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import io.zer0.muse.R
import io.zer0.common.AppJson
import io.zer0.muse.data.plugin.ToolPkgWebSession
import io.zer0.muse.data.plugin.ToolPkgWebSessions
import io.zer0.muse.data.plugin.bool
import io.zer0.muse.data.plugin.int
import io.zer0.muse.data.plugin.string
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.theme.MusePaddings
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.ByteArrayInputStream
import java.net.URI
import java.util.Base64
import java.util.Locale
import java.util.UUID

internal val LocalToolPkgWebSession = compositionLocalOf<ToolPkgWebSession?> { null }

internal fun toolPkgExternalUrl(url: String): Boolean {
    val uri = runCatching { URI(url) }.getOrNull() ?: return false
    val host = uri.host?.trimEnd('.')?.lowercase(Locale.ROOT) ?: return false
    return uri.scheme == "https" && uri.userInfo == null && host.contains('.') &&
        host.substringAfterLast('.').any(Char::isLetter) &&
        listOf("invalid", "test", "example", "localhost", "local", "internal", "onion", "home.arpa").none {
            host.endsWith(".$it")
        }
}

@Composable
internal fun ToolPkgWeb(node: JsonObject, enabled: Boolean, modifier: Modifier, submit: ToolPkgAction) {
    val html = node.string("html")
    if (html.isNullOrEmpty()) {
        val url = node.string("url").orEmpty()
        val allowed = remember(url) { toolPkgExternalUrl(url) }
        val handler = LocalUriHandler.current
        var failed by remember(url) { mutableStateOf(false) }
        Column(modifier) {
            Text(url.take(1024), style = MaterialTheme.typography.bodySmall)
            if (allowed) {
                MuseCapsuleButton(stringResource(R.string.html_preview_open_in_browser_cd), {
                    failed = runCatching { handler.openUri(url) }.isFailure
                }, enabled = enabled)
            }
            if (!allowed || failed) Text(stringResource(R.string.toolpkg_component_unavailable, "WebView"))
        }
        return
    }
    val session = LocalToolPkgWebSession.current
    val controller = node.string("controller").orEmpty()
    val handler = LocalUriHandler.current
    val external = node.string("externalUrl")?.takeIf(::toolPkgExternalUrl)
    var externalFailed by remember(external) { mutableStateOf(false) }
    Column(modifier) {
        if (external != null) {
            MuseCapsuleButton(stringResource(R.string.html_preview_open_in_browser_cd), {
                externalFailed = runCatching { handler.openUri(external) }.isFailure
            }, enabled = enabled)
            if (externalFailed) Text(stringResource(R.string.toolpkg_component_unavailable, "WebView"))
        }
        key(session?.id, controller, node["viewKey"], node["url"], html, node["assets"], node["document"], node["refresh"], node["javaScriptEnabled"]) {
            ToolPkgLocalDocument(node, html, session, controller, submit)
        }
    }
}

@Composable
private fun ToolPkgLocalDocument(
    node: JsonObject,
    html: String,
    session: ToolPkgWebSession?,
    controller: String,
    submit: ToolPkgAction,
) {
    val currentSubmit by rememberUpdatedState(submit)
    val currentNode by rememberUpdatedState(node)
    var rendererGone by remember { mutableStateOf(false) }
    if (rendererGone) {
        Text(stringResource(R.string.toolpkg_component_unavailable, "WebView"))
        return
    }
    val domain = remember { "pkg-${UUID.randomUUID()}.invalid" }
    val origin = "https://$domain/"
    val original = remember(node["url"]) { node.string("url")?.let(Uri::parse) }
    val initial = origin + original?.encodedPath.orEmpty().trimStart('/') +
        original?.encodedQuery?.let { "?$it" }.orEmpty() + original?.encodedFragment?.let { "#$it" }.orEmpty()
    val height = node.int("height")?.coerceIn(48, 960)?.let { androidx.compose.ui.unit.Dp(it.toFloat()) }
    val document = remember(html) {
        val policy = "default-src 'none'; script-src 'self' 'unsafe-inline'; " +
            "style-src 'self' 'unsafe-inline'; img-src 'self' data:; base-uri 'none'; form-action 'none'"
        """<meta http-equiv="Content-Security-Policy" content="$policy">$html"""
    }
    val assets = node["assets"] as? JsonObject
    val client = remember(domain) { ToolPkgWebClient(domain, initial, document, assets, session, { currentNode }) { event, data ->
        currentSubmit(event, data, false)
    } }
    AndroidView(
        modifier = Modifier.fillMaxWidth().height(height ?: MusePaddings.dialogContentMaxHeight),
        factory = { context ->
            WebView(context).apply {
                settings.apply {
                    allowContentAccess = false
                    allowFileAccess = false
                    blockNetworkLoads = true
                    javaScriptCanOpenWindowsAutomatically = false
                    setSupportMultipleWindows(false)
                    domStorageEnabled = false
                    setGeolocationEnabled(false)
                    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    javaScriptEnabled = node["javaScriptEnabled"] != JsonPrimitive(false)
                }
                webViewClient = client
                webChromeClient = client.chrome
                client.gone = {
                    if (session != null) ToolPkgWebSessions.unbind(session, controller, this)
                    rendererGone = true
                }
                setDownloadListener { url, _, disposition, mime, length ->
                    client.event("onDownloadStart", buildJsonObject {
                        put("saveState", io.zer0.muse.workspace.FileOutputSaveState.DOWNLOAD_IN_PROGRESS.name)
                        put("url", client.original(url))
                        put("contentDisposition", disposition)
                        put("mimeType", mime)
                        put("contentLength", length)
                    })
                }
                if (session != null) ToolPkgWebSessions.bind(session, controller, this, initial, node.int("document"))
                loadUrl(initial)
                post { client.lifecycle("created") }
            }
        },
        onRelease = { view ->
            if (session != null) ToolPkgWebSessions.unbind(session, controller, view)
            client.release()
            view.stopLoading()
            view.destroy()
        },
        update = { view ->
            if (node.bool("stopped")) {
                view.stopLoading()
                client.close()
            } else client.syncInterfaces(view)
        },
    )
}

private class ToolPkgWebClient(
    private val domain: String,
    private val localUrl: String,
    private val document: String,
    private val assets: JsonObject?,
    private val session: ToolPkgWebSession?,
    private val node: () -> JsonObject,
    private val submit: (String, JsonElement) -> Unit,
) : WebViewClient() {
    var gone: () -> Unit = {}
    private var port: WebMessagePort? = null
    private var loaded = false
    private var released = false
    private var installed = emptyMap<String, Set<String>>()
    private val tickets = mutableSetOf<String>()
    private var lastMessage = 0L

    fun close() {
        port?.close()
        port = null
        tickets.forEach { session?.cancel(it) }
        tickets.clear()
    }

    fun release() {
        released = true
        close()
    }

    fun event(name: String, data: JsonObject) {
        if (released) return
        (node()["events"] as? JsonObject)?.string(name)?.let { submit(it, data) }
    }

    fun lifecycle(type: String) {
        event("onLifecycleEvent", buildJsonObject { put("type", type) })
    }

    fun original(value: String?): String? {
        val uri = value?.let(Uri::parse) ?: return null
        if (uri.scheme != "https" || uri.authority != domain) return null
        val original = node().string("url")?.takeIf(String::isNotBlank)?.let(Uri::parse) ?: return null
        return original.buildUpon().encodedPath(uri.encodedPath).encodedQuery(uri.encodedQuery).encodedFragment(uri.encodedFragment).build().toString()
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        if (!released && view.url == localUrl && request.isForMainFrame && request.hasGesture() && request.method == "GET") {
            val candidate = original(request.url.toString()) ?: request.url.toString()
            node().string("navigate")?.let { token ->
                submit(token, buildJsonObject {
                    put("url", candidate)
                    put("isMainFrame", true)
                    put("method", "GET")
                    put("hasGesture", true)
                })
            }
        }
        return true
    }

    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
        if (released || url != localUrl) {
            view.stopLoading()
            return
        }
        event("onPageStarted", page(view, url, true))
    }

    override fun onPageFinished(view: WebView, url: String?) {
        if (released || url != localUrl || loaded) return
        loaded = true
        syncInterfaces(view)
        if (view.settings.javaScriptEnabled) {
            // Read the current DOM title before Chromium updates its native title cache.
            view.evaluateJavascript("document.title") { value ->
                if (released || view.url != localUrl || node().bool("stopped")) return@evaluateJavascript
                val title = (runCatching { AppJson.parseToJsonElement(value) }.getOrNull() as? JsonPrimitive)
                    ?.takeIf { it.isString }?.content
                pageFinished(view, localUrl, title)
            }
        } else {
            pageFinished(view, localUrl, view.title)
        }
    }

    private fun pageFinished(view: WebView, url: String, title: String?) {
        val state = page(view, url, false, title)
        event("onPageFinished", state)
        event("onUrlChanged", buildJsonObject { put("url", original(url)); put("isMainFrame", true); put("method", "GET") })
        event("onStateChanged", state)
        val status = node().int("status")
        if (status != null && status >= 400) {
            event("onReceivedHttpError", buildJsonObject { put("url", original(url)); put("statusCode", status); put("isMainFrame", true) })
        }
    }

    override fun onPageCommitVisible(view: WebView, url: String) = lifecycle("pageCommitVisible")

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
        event("onReceivedError", buildJsonObject {
            put("url", original(request.url.toString()))
            put("errorCode", error.errorCode)
            put("description", error.description.toString().take(180))
        })
    }

    override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
        handler.cancel()
        event("onReceivedSslError", buildJsonObject { put("primaryError", error.primaryError); put("url", original(error.url)) })
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        lifecycle("renderProcessGone")
        release()
        gone()
        return true
    }

    val chrome = object : WebChromeClient() {
        override fun onProgressChanged(view: WebView, newProgress: Int) {
            if (newProgress == 0 || newProgress == 100) {
                event("onProgressChanged", page(view, view.url, newProgress < 100))
            }
        }

        override fun onConsoleMessage(message: ConsoleMessage): Boolean {
            event("onConsoleMessage", buildJsonObject {
                put("message", message.message().take(512))
                put("sourceId", original(message.sourceId()))
                put("lineNumber", message.lineNumber())
                put("level", message.messageLevel().name)
            })
            return true
        }
    }

    private fun page(view: WebView, url: String?, loading: Boolean, title: String? = view.title) = buildJsonObject {
        put("url", original(url))
        put("title", title?.take(180))
        put("loading", loading)
        put("progress", view.progress)
        put("canGoBack", node().bool("canGoBack"))
        put("canGoForward", node().bool("canGoForward"))
    }

    fun syncInterfaces(view: WebView) {
        if (!loaded || released || view.url != localUrl || !view.settings.javaScriptEnabled || node().bool("stopped")) return
        val interfaces = node()["interfaces"] as? JsonObject ?: JsonObject(emptyMap())
        val names = interfaces.mapNotNull { (name, methods) ->
            (methods as? JsonObject)?.let { name to it.keys.toSet() }
        }.toMap()
        if (names == installed && (names.isEmpty() || port != null)) return
        installed = names
        close()
        val clearBindings = """
            const bindingKey = Symbol.for('mulin.toolpkg.webview.bindings');
            for (const [name, methods] of window[bindingKey] || []) {
              if (window[name] === methods) delete window[name];
            }
            window[bindingKey] = new Map();
        """.trimIndent()
        if (names.isEmpty()) {
            view.evaluateJavascript("(() => { $clearBindings })()", null)
            return
        }
        val endpoint = "https://$domain"
        val handshake = "toolpkg-" + UUID.randomUUID().toString()
        val (native, page) = view.createWebMessageChannel()
        port = native
        native.setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
            override fun onMessage(port: WebMessagePort, message: WebMessage) {
                if (released || view.url != localUrl || port !== this@ToolPkgWebClient.port || message.ports.orEmpty().isNotEmpty()) return
                val now = SystemClock.uptimeMillis()
                if (now - lastMessage < 100) return
                val payload = message.data?.takeIf { it.length <= 4096 } ?: return
                val data = runCatching { AppJson.parseToJsonElement(payload) }.getOrNull() as? JsonObject ?: return
                val active = node()["interfaces"] as? JsonObject ?: return
                val methods = active[data.string("name")] as? JsonObject ?: return
                val action = methods.string(data.string("method").orEmpty()) ?: return
                val id = data.int("id")?.takeIf { it > 0 } ?: return
                val args = data["args"] as? JsonArray ?: return
                lastMessage = now
                val currentSession = session
                if (currentSession == null) {
                    submit(action, args)
                    return
                }
                val ticket = UUID.randomUUID().toString()
                if (!currentSession.expect(ticket) { result ->
                        // A guest can settle on a different dispatcher from the owning WebView.
                        view.post {
                            if (!tickets.remove(ticket) || released || this@ToolPkgWebClient.port !== port ||
                                view.url != localUrl
                            ) return@post
                            port.postMessage(WebMessage(buildJsonObject {
                                put("id", id)
                                put("value", result)
                            }.toString()))
                        }
                    }) return
                tickets.add(ticket)
                view.postDelayed({
                    if (tickets.remove(ticket)) currentSession.cancel(ticket)
                }, 4_000L)
                submit(action, buildJsonObject { put("ticket", ticket); put("args", args) })
            }
        })
        val definitions = JsonPrimitive(interfaces.toString())
        view.evaluateJavascript("""
            (() => {
              const definitions = JSON.parse($definitions);
              $clearBindings
              const bindings = window[bindingKey];
              addEventListener('message', function bind(event) {
                if (event.data !== '$handshake' || !event.ports[0]) return;
                removeEventListener('message', bind);
                if (bindings !== window[bindingKey]) return;
                const port = event.ports[0];
                let serial = 0;
                const pending = new Map();
                port.onmessage = event => {
                  const {id, value} = JSON.parse(event.data);
                  pending.get(id)?.(value);
                };
                Object.entries(definitions).forEach(([name, methods]) => {
                  if (name in window) return;
                  const wrapper = Object.fromEntries(Object.keys(methods).map(method => [
                    method, (...args) => new Promise(resolve => {
                      const payload = JSON.stringify({name, method, args, id:serial+1});
                      if (payload.length > 4096) { resolve(null); return; }
                      if (pending.size >= 16) { resolve(null); return; }
                      const id = ++serial;
                      const timeout = setTimeout(() => pending.get(id)?.(null), 4000);
                      pending.set(id, value => {
                        clearTimeout(timeout);
                        pending.delete(id);
                        resolve(value);
                      });
                      port.postMessage(payload);
                    })
                  ]));
                  window[name] = wrapper;
                  bindings.set(name, wrapper);
                });
              });
            })()
        """.trimIndent()) {
            if (!released && port === native && view.url == localUrl) {
                view.postWebMessage(WebMessage(handshake, arrayOf(page)), Uri.parse(endpoint))
            } else page.close()
        }
    }

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
        val url = request.url
        val withoutFragment = Uri.parse(localUrl).buildUpon().fragment(null).build()
        if (request.isForMainFrame && request.method == "GET" && url.buildUpon().fragment(null).build() == withoutFragment) {
            return WebResourceResponse("text/html", "UTF-8", ByteArrayInputStream(document.encodeToByteArray()))
        }
        val asset = assets?.get(url.encodedPath.orEmpty() + url.encodedQuery?.let { "?$it" }.orEmpty()) as? JsonObject
        if (!request.isForMainFrame && url.scheme == "https" && url.authority == domain && asset != null && request.method == "GET") {
            val type = asset.string("mime")
            val content = asset.string("content")
            if (type in types && content != null && content.length <= 1_500_000) {
                val data = runCatching { Base64.getDecoder().decode(content) }.getOrNull()
                if (data != null) return WebResourceResponse(type, "UTF-8", ByteArrayInputStream(data))
            }
        }
        return WebResourceResponse("text/plain", "UTF-8", 403, "Unavailable", emptyMap(), ByteArrayInputStream(byteArrayOf()))
    }

    private companion object {
        val types = setOf("text/css", "text/javascript", "application/javascript", "image/png", "image/jpeg", "image/webp", "image/svg+xml", "image/gif")
    }
}
