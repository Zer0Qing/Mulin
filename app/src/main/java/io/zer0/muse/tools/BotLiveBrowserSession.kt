package io.zer0.muse.tools

import io.zer0.common.VerificationPrivacy
import android.os.SystemClock
import android.view.ViewGroup
import androidx.annotation.MainThread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.safety.Cleaner
import org.jsoup.safety.Safelist

internal fun interface BotLiveBrowserTools {
    suspend fun execute(pageGeneration: Long, command: BotLiveBrowserCommand): BotLiveBrowserResult
}

internal interface BotLiveBrowserUiAccess {
    val state: StateFlow<BotLiveBrowserState>

    @MainThread fun attach(container: ViewGroup, pageGeneration: Long): Boolean

    @MainThread fun detach(container: ViewGroup)

    @MainThread fun requestTakeover(pageGeneration: Long): Boolean

    @MainThread fun leaveSurface()

    @MainThread fun trustedSystemBrowser(pageGeneration: Long): HttpUrl?

    @MainThread fun resumePublic(pageGeneration: Long): Boolean
    suspend fun handBack(pageGeneration: Long): BotLiveBrowserHandBack
}

internal class BotLiveBrowserSession(
    binding: BotLiveBrowserBinding,
    val grant: BotLiveBrowserGrant,
    private val authority: BotLiveBrowserAuthority,
    private val transport: BotLiveBrowserTransport,
    private val foreground: () -> Boolean,
    private val onClosed: (BotLiveBrowserSession) -> Unit,
) {
    @Volatile
    var binding: BotLiveBrowserBinding = binding
        private set
    private val browserState = MutableStateFlow(BotLiveBrowserState(BotLiveBrowserPhase.AUTOMATIC, 0, grant.landing.host))
    private lateinit var view: BotLiveBrowserView
    private var page = grant.landing
    private var document: Document? = null
    private var container: ViewGroup? = null
    private var selectedFilter: FilterSelection? = null
    private var flight: BotLiveBrowserFlight? = null
    private var verifiedAccount = false
    /** 接管只针对当前会话明确受控的那个页面（授权落地页），不拿 runId 充当标签 ID。 */
    private val takeoverGuard = BrowserTakeoverSessionGuard()
    private var privacy: AutoCloseable? = null
    private val takeoverTabId: String get() = grant.landing.toString()
    /** 最近一次真实把预览快照内容交给视图的时刻（未展示过预览则为 0）。 */
    private var lastPreviewCapturedAtMillis: Long = 0L

    private data class FilterSelection(val name: String, val destination: HttpUrl)

    val isClosed: Boolean get() = browserState.value.phase == BotLiveBrowserPhase.CLOSED
    val tools: BotLiveBrowserTools = BotLiveBrowserTools(::execute)
    val ui: BotLiveBrowserUiAccess = object : BotLiveBrowserUiAccess {
        override val state = browserState.asStateFlow()
        override fun attach(container: ViewGroup, pageGeneration: Long) = attachTo(container, pageGeneration)
        override fun detach(container: ViewGroup) = detachFrom(container)
        override fun requestTakeover(pageGeneration: Long) = startTakeover(pageGeneration)
        override fun leaveSurface() = leave()
        override fun trustedSystemBrowser(pageGeneration: Long): HttpUrl? {
            requireMainThread()
            if (browserState.value.phase !in externalBrowserPhases ||
                !allows(pageGeneration, BotLiveBrowserPermission.TAKE_OVER)
            ) {
                return null
            }
            useSystemBrowser()
            return grant.trustedFallback
        }
        override fun resumePublic(pageGeneration: Long): Boolean {
            requireMainThread()
            if (browserState.value.phase != BotLiveBrowserPhase.PAUSED || grant.requiresAccount(page) ||
                !grant.allowsPage(page) || !allows(pageGeneration, BotLiveBrowserPermission.HAND_BACK)
            ) {
                return false
            }
            change(BotLiveBrowserPhase.AUTOMATIC)
            return true
        }
        override suspend fun handBack(pageGeneration: Long) = returnControl(pageGeneration)
    }

    fun install(view: BotLiveBrowserView) {
        this.view = view
    }

    @MainThread
    fun isDrained(): Boolean {
        requireMainThread()
        return flight == null
    }

    @MainThread
    fun rebindVerifiedPage(previous: BotLiveBrowserBinding, next: BotLiveBrowserBinding, pageGeneration: Long): Boolean {
        requireMainThread()
        if (binding != previous || previous.copy(runId = next.runId) != next || !next.isComplete() ||
            !generationMatches(next) || !isVerifiedPageAt(pageGeneration)
        ) {
            return false
        }
        binding = next
        change(BotLiveBrowserPhase.AUTOMATIC, hasPreview = true)
        return true
    }

    @MainThread
    fun isVerifiedPageAt(pageGeneration: Long): Boolean {
        requireMainThread()
        return foreground() && SystemClock.elapsedRealtime() < grant.expiresAtElapsedMs && flight == null && verifiedAccount &&
            browserState.value.let { it.phase == BotLiveBrowserPhase.AUTOMATIC && it.pageGeneration == pageGeneration && it.hasPreview }
    }

    @MainThread
    fun publicPage(pageGeneration: Long): HttpUrl? {
        requireMainThread()
        return page.takeIf {
            allows(pageGeneration, BotLiveBrowserPermission.AUTOMATE) && flight == null &&
                browserState.value.phase == BotLiveBrowserPhase.AUTOMATIC && browserState.value.hasPreview &&
                document != null && grant.allowsPage(it) && !grant.requiresAccount(it)
        }
    }

    @MainThread
    fun publicDownloadUrl(pageGeneration: Long, url: String): HttpUrl? {
        val source = publicPage(pageGeneration) ?: return null
        val target = url.botLiveBrowserUrl()?.takeIf {
            grant.sameOrigin(it) && !grant.requiresAccount(it) && it.encodedQuery == null &&
                it != source && it.toString() == url && it.encodedPath.substringAfterLast('.').lowercase(java.util.Locale.ROOT) in
                setOf("csv", "tsv")
        } ?: return null
        val links = document?.select("a[href]") ?: return null
        return target.takeIf {
            links.any { link ->
                !link.isHidden() && link.parents().none { parent -> parent.isHidden() } && !link.hasAttr("ping") &&
                    source.resolve(link.attr("href")) == target
            }
        }
    }

    private suspend fun execute(expected: Long, command: BotLiveBrowserCommand): BotLiveBrowserResult =
        withContext(Dispatchers.Main.immediate) {
            if (!allows(expected, BotLiveBrowserPermission.AUTOMATE)) return@withContext blocked(BotLiveBrowserBlock.STALE)
            if (browserState.value.phase != BotLiveBrowserPhase.AUTOMATIC || flight != null ||
                takeoverGuard.assistantActionBlocked(takeoverTabId) != null
            ) {
                return@withContext blocked(phaseBlock())
            }
            when (command) {
                is BotLiveBrowserCommand.Navigate -> navigate(command.url.botLiveBrowserUrl())
                is BotLiveBrowserCommand.Read -> onVerifiedPage(expected) { read(command.target) }
                is BotLiveBrowserCommand.Click -> onVerifiedPage(expected) { click(command.target) }
                is BotLiveBrowserCommand.Fill -> onVerifiedPage(expected) { fill(command) }
                is BotLiveBrowserCommand.ApplyFilter -> {
                    onVerifiedPage(expected) { navigate(selectedFilter?.takeIf { it.name == command.target }?.destination) }
                }
            }.let { result ->
                if (!permits(BotLiveBrowserPermission.AUTOMATE)) blocked(BotLiveBrowserBlock.STALE) else result
            }
        }

    private suspend fun navigate(url: HttpUrl?): BotLiveBrowserResult {
        if (url == null || !grant.allowsPage(url)) return blocked(BotLiveBrowserBlock.OUTSIDE_SCOPE)
        val privatePage = grant.requiresAccount(url)
        if (privatePage && !verifiedAccount) {
            page = url
            return needHuman()
        }
        val atRequest = browserState.value.pageGeneration
        val profile = view.cookies
        val retrieved = runFlight(BotLiveBrowserPermission.AUTOMATE) { currentFlight ->
            if (privatePage && !verifyAccount(profile, currentFlight)) {
                BotLiveBrowserDocument.HumanRequired
            } else {
                transport.document(url, profile.takeIf { privatePage }, currentFlight)
            }
        }
        if (!allows(atRequest, BotLiveBrowserPermission.AUTOMATE) || browserState.value.phase != BotLiveBrowserPhase.AUTOMATIC) {
            return blocked(BotLiveBrowserBlock.STALE)
        }
        clearPage()
        page = url
        return when (retrieved) {
            is BotLiveBrowserDocument.Html -> {
                val parsed = Jsoup.parse(retrieved.markup, url.toString())
                if (grant.needsHuman(url, parsed)) {
                    needHuman()
                } else {
                    document = parsed
                    presentPreview()
                    change(BotLiveBrowserPhase.AUTOMATIC, hasPreview = true)
                    ready()
                }
            }
            BotLiveBrowserDocument.HumanRequired -> needHuman()
            BotLiveBrowserDocument.Failed -> {
                change(BotLiveBrowserPhase.PAUSED)
                blocked(BotLiveBrowserBlock.PAGE_ERROR)
            }
        }
    }

    private suspend fun onVerifiedPage(stamp: Long, action: suspend () -> BotLiveBrowserResult): BotLiveBrowserResult {
        if (!grant.requiresAccount(page)) return action()
        val profile = view.cookies
        val confirmed = verifiedAccount && runFlight(BotLiveBrowserPermission.AUTOMATE) { verifyAccount(profile, it) }
        if (!allows(stamp, BotLiveBrowserPermission.AUTOMATE) || browserState.value.phase != BotLiveBrowserPhase.AUTOMATIC) {
            return blocked(BotLiveBrowserBlock.STALE)
        }
        return if (confirmed) action() else needHuman()
    }

    private fun verifyAccount(profile: android.webkit.CookieManager, currentFlight: BotLiveBrowserFlight): Boolean =
        grant.accountCheck?.let { transport.verify(it, profile, currentFlight) } == true

    private fun read(key: String): BotLiveBrowserResult {
        val target = grant.targets[key] as? BotLiveBrowserTarget.Text ?: return blocked(BotLiveBrowserBlock.OUTSIDE_SCOPE)
        val element = document?.select(target.selector)?.singleOrNull()
            ?.takeUnless { it.isHidden() || it.parents().any { parent -> parent.isHidden() } }
            ?: return blocked(BotLiveBrowserBlock.UNVERIFIED)
        val readable = element.clone()
        readable.select(hiddenElements).remove()
        return BotLiveBrowserResult.UntrustedText(browserState.value.pageGeneration, readable.text().take(MAX_TEXT_LENGTH))
    }

    private suspend fun click(key: String): BotLiveBrowserResult {
        val target = grant.targets[key] as? BotLiveBrowserTarget.Link ?: return blocked(BotLiveBrowserBlock.OUTSIDE_SCOPE)
        val anchor = document?.select(target.selector)?.singleOrNull()?.takeIf {
            it.tagName() == "a" && it.hasAttr("href")
        } ?: return blocked(BotLiveBrowserBlock.UNVERIFIED)
        if (anchor.hasAttr("download") || anchor.hasAttr("ping")) return blocked(BotLiveBrowserBlock.OUTSIDE_SCOPE)
        return navigate(page.resolve(anchor.attr("href")))
    }

    private fun fill(command: BotLiveBrowserCommand.Fill): BotLiveBrowserResult {
        val target = grant.targets[command.target] as? BotLiveBrowserTarget.Filter
            ?: return blocked(BotLiveBrowserBlock.OUTSIDE_SCOPE)
        val destination = target.destinations[command.option] ?: return blocked(BotLiveBrowserBlock.OUTSIDE_SCOPE)
        val select = document?.select(target.selector)?.singleOrNull()?.takeIf {
            it.tagName() == "select" && !it.hasAttr("multiple") && !it.hasAttr("disabled")
        } ?: return blocked(BotLiveBrowserBlock.UNVERIFIED)
        val option = select.select("option[value]").asSequence().filter { it.attr("value") == command.option }.singleOrNull()
            ?.takeUnless { it.hasAttr("disabled") || it.parents().any { parent -> parent.hasAttr("disabled") } }
            ?: return blocked(BotLiveBrowserBlock.UNVERIFIED)
        select.select("option[selected]").removeAttr("selected")
        option.attr("selected", "")
        selectedFilter = FilterSelection(command.target, destination)
        presentPreview()
        change(BotLiveBrowserPhase.AUTOMATIC, hasPreview = true)
        return ready()
    }

    private fun presentPreview() {
        val currentDocument = document ?: return
        val preview = currentDocument.clone()
        preview.select(hiddenElements).remove()
        preview.select("select").forEach { select ->
            select.tagName("span").text(select.selectFirst("option[selected]")?.text().orEmpty())
        }
        val cleaned = Cleaner(
            Safelist.basicWithImages()
                .removeTags("a", "img")
                .addTags("table", "thead", "tbody", "tfoot", "tr", "th", "td"),
        )
            .clean(preview)
        cleaned.head().appendElement("meta").attr("http-equiv", "Content-Security-Policy")
            .attr("content", "default-src 'none'; form-action 'none'; base-uri 'none'")
        cleaned.head().appendElement("meta").attr("name", "viewport").attr("content", "width=device-width, initial-scale=1")
        view.showPreview(cleaned.outerHtml())
        lastPreviewCapturedAtMillis = System.currentTimeMillis()
    }

    private fun Element.isHidden(): Boolean = tagName() in hiddenTags || hasAttr("hidden") || attr("aria-hidden") == "true"

    private fun needHuman(): BotLiveBrowserResult {
        if (browserState.value.phase != BotLiveBrowserPhase.AUTOMATIC) return blocked(BotLiveBrowserBlock.STALE)
        verifiedAccount = false
        clearPage()
        change(BotLiveBrowserPhase.NEEDS_HUMAN)
        return blocked(BotLiveBrowserBlock.NEEDS_HUMAN)
    }

    private fun attachTo(target: ViewGroup, expected: Long): Boolean {
        requireMainThread()
        if (!allows(expected, BotLiveBrowserPermission.VIEW) || (container != null && container !== target)) return false
        container = target
        view.attach(target)
        return true
    }

    private fun detachFrom(target: ViewGroup) {
        requireMainThread()
        if (container !== target) return
        leave()
        view.detach(target)
        container = null
    }

    private fun leave() {
        requireMainThread()
        if (browserState.value.phase in manualPhases) protect()
    }

    private fun startTakeover(expected: Long): Boolean {
        requireMainThread()
        if (container == null || !allows(expected, BotLiveBrowserPermission.TAKE_OVER) ||
            browserState.value.phase !in takeoverPhases
        ) {
            return false
        }
        verifiedAccount = false
        clearPage()
        change(BotLiveBrowserPhase.DRAINING)
        val active = flight
        if (active != null) active.cancel() else handOverStoppedPage()
        return true
    }

    private fun handOverStoppedPage() {
        if (!permits(BotLiveBrowserPermission.TAKE_OVER) || container == null) {
            protect()
            return
        }
        val destination = page.takeIf(grant::allowsHumanMain) ?: grant.landing
        if (!grant.allowsHumanMain(destination)) {
            useSystemBrowser()
            return
        }
        change(BotLiveBrowserPhase.HUMAN)
        takeoverGuard.begin(takeoverTabId, destination.toString(), capturedAtMs = lastPreviewCapturedAtMillis)
        view.startHuman(destination)
    }

    fun permitsHumanNetwork(): Boolean =
        browserState.value.phase == BotLiveBrowserPhase.HUMAN && permits(BotLiveBrowserPermission.TAKE_OVER)

    fun humanNavigation(url: HttpUrl, committed: Boolean) {
        requireMainThread()
        if (!permitsHumanNetwork() || !grant.allowsHumanMain(url)) {
            useSystemBrowser()
            return
        }
        page = url
        change(BotLiveBrowserPhase.HUMAN, humanPageCommitted = committed)
        // 人工页面是实时渲染，不是截图：坐标失效，但预览时间只能是 0（无真实截图）。
        takeoverGuard.onPageChanged(takeoverTabId, url.toString(), capturedAtMs = 0L)
    }

    private suspend fun returnControl(expected: Long): BotLiveBrowserHandBack = withContext(Dispatchers.Main.immediate) {
        if (!allows(expected, BotLiveBrowserPermission.HAND_BACK) || browserState.value.phase != BotLiveBrowserPhase.HUMAN) {
            return@withContext BotLiveBrowserHandBack.Blocked(BotLiveBrowserBlock.STALE)
        }
        val settledPage = page.takeIf { browserState.value.humanPageCommitted && grant.requiresAccount(it) }
        clearPage()
        if (settledPage == null) {
            change(BotLiveBrowserPhase.PAUSED)
            takeoverGuard.onAccountSwitched(takeoverTabId)
            return@withContext BotLiveBrowserHandBack.Blocked(BotLiveBrowserBlock.UNVERIFIED)
        }
        change(BotLiveBrowserPhase.RECHECKING)
        val stamp = browserState.value.pageGeneration
        val profile = view.cookies
        val checkedPage = runFlight(BotLiveBrowserPermission.HAND_BACK) { current ->
            if (!verifyAccount(profile, current)) return@runFlight null
            val response = transport.document(settledPage, profile, current) as? BotLiveBrowserDocument.Html
                ?: return@runFlight null
            Jsoup.parse(response.markup, settledPage.toString()).takeUnless { grant.needsHuman(settledPage, it) }
        }
        if (!allows(stamp, BotLiveBrowserPermission.HAND_BACK) || browserState.value.phase != BotLiveBrowserPhase.RECHECKING) {
            return@withContext BotLiveBrowserHandBack.Blocked(BotLiveBrowserBlock.STALE)
        }
        if (checkedPage == null) {
            change(BotLiveBrowserPhase.PAUSED)
            return@withContext BotLiveBrowserHandBack.Blocked(BotLiveBrowserBlock.UNVERIFIED)
        }
        verifiedAccount = true
        document = checkedPage
        presentPreview()
        change(BotLiveBrowserPhase.AUTOMATIC, hasPreview = true)
        takeoverGuard.end(takeoverTabId, settledPage.toString(), capturedAtMs = lastPreviewCapturedAtMillis)
        BotLiveBrowserHandBack.AccountVerified(browserState.value.pageGeneration)
    }

    fun useSystemBrowser() {
        requireMainThread()
        if (isClosed) return
        flight?.cancel()
        verifiedAccount = false
        clearPage()
        takeoverGuard.end(takeoverTabId)
        change(BotLiveBrowserPhase.SYSTEM_BROWSER)
    }

    fun protect() {
        requireMainThread()
        if (isClosed || browserState.value.phase in protectedPhases) return
        flight?.cancel()
        verifiedAccount = false
        clearPage()
        takeoverGuard.end(takeoverTabId)
        change(BotLiveBrowserPhase.PAUSED)
    }

    fun close(rendererGone: Boolean = false) {
        requireMainThread()
        if (isClosed) return
        flight?.cancel()
        clearPage(seal = !rendererGone)
        takeoverGuard.end(takeoverTabId)
        change(BotLiveBrowserPhase.CLOSED)
        if (flight == null) release()
    }

    private suspend fun <T> runFlight(permission: BotLiveBrowserPermission, block: (BotLiveBrowserFlight) -> T): T {
        val starting = browserState.value
        val current = BotLiveBrowserFlight { browserState.value == starting && permits(permission) }
        flight = current
        var finished = false
        return try {
            withContext(Dispatchers.IO) { block(current) }.also { finished = true }
        } finally {
            current.cancel()
            flight = null
            when {
                isClosed -> release()
                browserState.value.phase == BotLiveBrowserPhase.DRAINING -> handOverStoppedPage()
                !finished -> protect()
            }
        }
    }

    private fun release() {
        view.close()
        onClosed(this)
    }

    private fun clearPage(seal: Boolean = true) {
        document = null
        selectedFilter = null
        if (seal) view.seal()
    }

    private fun change(phase: BotLiveBrowserPhase, hasPreview: Boolean = false, humanPageCommitted: Boolean = false) {
        when (phase) {
            BotLiveBrowserPhase.NEEDS_HUMAN, BotLiveBrowserPhase.DRAINING, BotLiveBrowserPhase.HUMAN,
            BotLiveBrowserPhase.RECHECKING, BotLiveBrowserPhase.SYSTEM_BROWSER ->
                if (privacy == null) privacy = VerificationPrivacy.enter()
            BotLiveBrowserPhase.AUTOMATIC, BotLiveBrowserPhase.CLOSED, BotLiveBrowserPhase.PAUSED -> {
                privacy?.close()
                privacy = null
            }
        }
        // 图片时间以真实截图为准：只有真的展示过预览快照时才带时间。
        val capturedAt = if (hasPreview) lastPreviewCapturedAtMillis else 0L
        browserState.value = browserState.value.let {
            BotLiveBrowserState(
                phase, it.pageGeneration + 1, it.host, hasPreview,
                canResumePublic = phase == BotLiveBrowserPhase.PAUSED && grant.allowsPage(page) && !grant.requiresAccount(page),
                humanPageCommitted = humanPageCommitted,
                previewCapturedAtMillis = capturedAt,
            )
        }
    }

    private fun ready() = BotLiveBrowserResult.Ready(browserState.value.pageGeneration)
    private fun blocked(reason: BotLiveBrowserBlock) = BotLiveBrowserResult.Blocked(reason)

    private fun phaseBlock(): BotLiveBrowserBlock = when (browserState.value.phase) {
        BotLiveBrowserPhase.AUTOMATIC, BotLiveBrowserPhase.DRAINING -> BotLiveBrowserBlock.BUSY
        BotLiveBrowserPhase.HUMAN, BotLiveBrowserPhase.NEEDS_HUMAN -> BotLiveBrowserBlock.NEEDS_HUMAN
        BotLiveBrowserPhase.RECHECKING, BotLiveBrowserPhase.PAUSED -> BotLiveBrowserBlock.UNVERIFIED
        BotLiveBrowserPhase.SYSTEM_BROWSER -> BotLiveBrowserBlock.UNAVAILABLE
        BotLiveBrowserPhase.CLOSED -> BotLiveBrowserBlock.STALE
    }

    private fun allows(expected: Long, permission: BotLiveBrowserPermission): Boolean =
        browserState.value.pageGeneration == expected && permits(permission)

    private fun permits(permission: BotLiveBrowserPermission): Boolean = !isClosed && foreground() && generationMatches(binding) &&
        SystemClock.elapsedRealtime() < grant.expiresAtElapsedMs && authority.permits(binding, permission)

    private companion object {
        val manualPhases = setOf(BotLiveBrowserPhase.HUMAN, BotLiveBrowserPhase.DRAINING, BotLiveBrowserPhase.RECHECKING)
        val takeoverPhases = setOf(BotLiveBrowserPhase.AUTOMATIC, BotLiveBrowserPhase.NEEDS_HUMAN, BotLiveBrowserPhase.PAUSED)
        val protectedPhases = setOf(BotLiveBrowserPhase.PAUSED, BotLiveBrowserPhase.SYSTEM_BROWSER)
        val externalBrowserPhases = setOf(
            BotLiveBrowserPhase.HUMAN,
            BotLiveBrowserPhase.NEEDS_HUMAN,
            BotLiveBrowserPhase.PAUSED,
            BotLiveBrowserPhase.SYSTEM_BROWSER,
        )
        val hiddenTags = setOf("script", "style", "template", "noscript", "iframe", "input", "textarea")
        val hiddenElements = hiddenTags.joinToString(",") + ",[hidden],[aria-hidden=true]"
        const val MAX_TEXT_LENGTH = 2_000
    }
}
