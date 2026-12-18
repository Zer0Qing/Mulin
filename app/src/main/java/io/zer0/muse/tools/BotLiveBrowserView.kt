package io.zer0.muse.tools

import android.content.Context
import android.content.MutableContextWrapper
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import io.zer0.common.Logger
import io.zer0.muse.ui.common.SsrfGuard
import okhttp3.HttpUrl
import java.io.ByteArrayInputStream
import java.util.UUID

internal class BotLiveBrowserViewFactory(
    private val context: Context,
    private val supportsProfiles: () -> Boolean = { WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) },
    private val offlineHumanPage: ((HttpUrl) -> String?)? = null,
) {
    fun create(
        grant: BotLiveBrowserGrant,
        humanPermitted: () -> Boolean,
        onNavigation: (HttpUrl, Boolean) -> Unit,
        onHumanBlocked: () -> Unit,
        onFailure: () -> Unit,
        onRendererGone: () -> Unit,
    ): BotLiveBrowserView? {
        requireMainThread()
        if (!supportsProfiles() || !WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return null
        val store = try {
            ProfileStore.getInstance()
        } catch (_: RuntimeException) {
            Logger.w(msg = "Task browser profile storage unavailable")
            return null
        }
        BotLiveBrowserProfiles.sweepAfterStartup(store)
        val safeContext = MutableContextWrapper(context)
        val view = try {
            WebView(safeContext)
        } catch (_: RuntimeException) {
            Logger.w(msg = "Task browser view unavailable")
            return null
        }
        val name = BotLiveBrowserProfiles.reserve()
        return try {
            WebViewCompat.setProfile(view, name)
            val profile = WebViewCompat.getProfile(view)
            check(profile.name == name)
            BotLiveBrowserView(
                view, safeContext, profile.cookieManager, grant, offlineHumanPage, humanPermitted,
                onNavigation, onHumanBlocked, onFailure, onRendererGone,
            ) { BotLiveBrowserProfiles.release(store, name) }
        } catch (_: RuntimeException) {
            Logger.w(msg = "Task browser profile could not be bound; the page was discarded")
            view.destroy()
            BotLiveBrowserProfiles.release(store, name)
            null
        }
    }
}

private object BotLiveBrowserProfiles {
    private const val PROFILE_PREFIX = "muse-bot-live-"
    private val profileName = Regex("${PROFILE_PREFIX}[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}")
    private val handler = Handler(Looper.getMainLooper())
    private val active = mutableSetOf<String>()
    private val scheduled = mutableSetOf<String>()
    private val cleanupDelaysMs = longArrayOf(250L, 2_000L, 10_000L)
    private var sweepScheduled = false

    fun reserve(): String = (PROFILE_PREFIX + UUID.randomUUID()).also { active.add(it) }

    fun release(store: ProfileStore, name: String) {
        if (active.remove(name)) scheduleCleanup(store, name)
    }

    fun sweepAfterStartup(store: ProfileStore) {
        if (sweepScheduled) return
        sweepScheduled = true
        handler.post {
            try {
                store.getAllProfileNames().forEach { name -> scheduleCleanup(store, name) }
            } catch (_: RuntimeException) {
                sweepScheduled = false
                Logger.w(msg = "Task browser profile discovery deferred until the next browser opens")
            }
        }
    }

    private fun scheduleCleanup(store: ProfileStore, name: String) {
        if (profileName.matches(name) && name !in active && scheduled.add(name)) {
            attemptCleanup(store, name, attempt = 0)
        }
    }

    private fun attemptCleanup(store: ProfileStore, name: String, attempt: Int) {
        handler.postDelayed({
            if (name in active) {
                scheduled.remove(name)
                return@postDelayed
            }
            try {
                store.deleteProfile(name)
                scheduled.remove(name)
            } catch (_: RuntimeException) {
                // A renderer or another process can still hold a destroyed view's profile.
                if (attempt < cleanupDelaysMs.lastIndex) {
                    attemptCleanup(store, name, attempt + 1)
                } else {
                    scheduled.remove(name)
                    Logger.w(msg = "Task browser profile cleanup deferred until the next process")
                }
            }
        }, cleanupDelaysMs[attempt])
    }
}

internal class BotLiveBrowserView(
    val webView: WebView,
    private val context: MutableContextWrapper,
    val cookies: CookieManager,
    private val grant: BotLiveBrowserGrant,
    private val offlineHumanPage: ((HttpUrl) -> String?)?,
    private val humanPermitted: () -> Boolean,
    private val onNavigation: (HttpUrl, Boolean) -> Unit,
    private val onHumanBlocked: () -> Unit,
    private val onFailure: () -> Unit,
    onRendererGone: () -> Unit,
    private val deleteProfile: () -> Unit,
) {
    private val appContext = context.baseContext

    @Volatile private var human = false

    @Volatile private var preview = false
    private var closed = false
    private var navigationEpoch = 0L
    private var committedEpoch = -1L
    private var profileReleased = false

    init {
        webView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            webView.importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        }
        if (offlineHumanPage != null) {
            // Fixture responses are supplied locally and never enter website reputation checks.
            webView.settings.safeBrowsingEnabled = false
        }
        webView.isSaveEnabled = false
        webView.isSaveFromParentEnabled = false
        cookies.setAcceptThirdPartyCookies(webView, false)
        webView.settings.apply {
            allowFileAccess = false
            allowContentAccess = false
            javaScriptEnabled = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            domStorageEnabled = false
            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setGeolocationEnabled(false)
            blockNetworkLoads = true
        }
        webView.setDownloadListener { _, _, _, _, _ -> if (human) blockHuman() }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!human) return true
                if (request.isForMainFrame && canLoadMain(request.url.toString())) return false
                if (request.isForMainFrame) blockHuman()
                return true
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                if (!request.isForMainFrame) return deniedResponse()
                if (!human && (request.url.toString() == "about:blank" || (preview && request.url.scheme == "data"))) {
                    return null
                }
                val url = request.url.toString().botLiveBrowserUrl()
                if (url == null || !canLoadMain(request.url.toString()) ||
                    (request.method != "GET" && (request.method != "POST" || !grant.allowsHumanPost(url)))
                ) {
                    if (human && request.isForMainFrame) view.post { if (human) blockHuman() }
                    return deniedResponse()
                }
                val fixture = offlineHumanPage
                if (fixture == null) {
                    if (SsrfGuard.isBlocked(url.toString()) || !humanPermitted()) return deniedResponse()
                    // The renderer owns the interactive credential exchange.
                    return null
                }
                val body = fixture(url) ?: return deniedResponse()
                return WebResourceResponse("text/html", "UTF-8", ByteArrayInputStream(body.encodeToByteArray()))
            }

            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                if (!human || url == "about:blank") return
                navigationEpoch++
                view.alpha = 0f
                view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                val parsed = url.botLiveBrowserUrl()
                if (parsed != null && canLoadMain(url)) onNavigation(parsed, false) else blockHuman()
            }

            override fun onPageCommitVisible(view: WebView, url: String) {
                commitHumanPage(view, url, navigationEpoch)
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (!human && url == "about:blank") view.clearHistory()
                if (!human || url == "about:blank" || committedEpoch == navigationEpoch) return
                val epoch = navigationEpoch
                // A repeated navigation can finish without a new page-commit notification.
                view.postVisualStateCallback(
                    epoch,
                    object : WebView.VisualStateCallback() {
                        override fun onComplete(requestId: Long) = commitHumanPage(view, url, requestId)
                    },
                )
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (human && request.isForMainFrame) onFailure()
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
                if (human && request.isForMainFrame) onFailure()
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                destroyView(rendererGone = true)
                onRendererGone()
                return true
            }
        }
    }

    fun attach(container: ViewGroup) {
        if (closed || webView.parent != null) return
        context.baseContext = container.context
        container.addView(webView, ViewGroup.LayoutParams(-1, -1))
    }

    fun detach(container: ViewGroup) {
        if (webView.parent !== container) return
        container.removeView(webView)
        context.baseContext = appContext
    }

    fun showPreview(markup: String) {
        if (closed) return
        seal()
        preview = true
        webView.alpha = 1f
        webView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        webView.visibility = View.VISIBLE
        webView.loadData(Base64.encodeToString(markup.encodeToByteArray(), Base64.NO_WRAP), "text/html; charset=UTF-8", "base64")
    }

    fun startHuman(url: HttpUrl) {
        if (closed) return
        navigationEpoch++
        webView.alpha = 0f
        webView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        webView.visibility = View.VISIBLE
        preview = false
        human = true
        webView.settings.blockNetworkLoads = false
        webView.onResume()
        webView.loadUrl(url.toString())
    }

    fun seal() {
        if (closed) return
        navigationEpoch++
        val wasHuman = human
        human = false
        preview = false
        webView.visibility = View.INVISIBLE
        webView.settings.blockNetworkLoads = true
        webView.clearFocus()
        webView.stopLoading()
        webView.onPause()
        if (wasHuman) webView.loadUrl("about:blank")
        webView.clearHistory()
    }

    fun close() {
        destroyView(rendererGone = false)
        if (profileReleased) return
        profileReleased = true
        deleteProfile()
    }

    private fun destroyView(rendererGone: Boolean) {
        if (closed) return
        if (!rendererGone) seal()
        closed = true
        human = false
        (webView.parent as? ViewGroup)?.let(::detach)
        webView.destroy()
    }

    private fun canLoadMain(url: String): Boolean {
        if (!human || !humanPermitted()) return false
        val parsed = url.botLiveBrowserUrl() ?: return false
        return grant.allowsHumanMain(parsed)
    }

    private fun commitHumanPage(view: WebView, url: String, epoch: Long) {
        if (!human || url == "about:blank" || epoch != navigationEpoch || committedEpoch == epoch || view.url != url) return
        val parsed = url.botLiveBrowserUrl()
        if (parsed == null || !canLoadMain(url)) {
            blockHuman()
            return
        }
        committedEpoch = epoch
        view.alpha = 1f
        view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        onNavigation(parsed, true)
    }

    private fun blockHuman() {
        seal()
        onHumanBlocked()
    }

    private fun deniedResponse() = WebResourceResponse(
        "text/plain",
        "UTF-8",
        403,
        "Forbidden",
        emptyMap(),
        ByteArrayInputStream(byteArrayOf()),
    )
}
