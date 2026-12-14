package io.zer0.muse.data.agentbot

import android.os.SystemClock
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.runtime.RuntimeUrlPolicy
import io.zer0.muse.tools.BrowserLoginPage
import io.zer0.muse.tools.BrowserManager
import io.zer0.muse.tools.BrowserManagerRegistry
import io.zer0.muse.ui.common.SsrfGuard
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.koin.core.context.GlobalContext
import java.lang.ref.WeakReference
import java.net.URI
import java.util.WeakHashMap

internal object BotActionWebsite {
    private data class PageSource(val browser: BrowserManager, val page: BrowserLoginPage)

    private data class Binding(
        val request: WeakReference<BotActionRequest>,
        val generation: Long,
        val createdAt: Long,
        val source: PageSource?,
    )

    private val bindings = WeakHashMap<BotActionRequest, Binding>()
    private const val MAX_AGE_MS = 5 * 60_000L

    suspend fun current(identity: AgentTurnIdentity, requestId: String, userText: String, loginOnly: Boolean): BotActionRequest? {
        if (identity.validate() != null || requestId.isBlank()) return null
        val registry = registry() ?: return null
        val generation = ProcessWriteGate.generation
        if (!registry.isNativeBotSession(identity.sessionId, identity.assistantId)) return null

        // 此处只使用既有判定，避免为了展示卡片主动访问用户提到的域名。
        val typedOrigin = if (loginOnly) {
            null
        } else {
            userSuppliedBotWebsite(userText)?.takeUnless { SsrfGuard.cachedVerdictOrNull(it.url) == true }
        }
        // A rejected or ambiguous URL must never silently redirect the user to a different open tab.
        if (!loginOnly && typedOrigin == null && httpScheme.containsMatchIn(userText)) return null
        val source = if (typedOrigin == null) findLoginPage(registry, identity.sessionId) else null
        val origin = typedOrigin ?: source?.page?.origin ?: return null
        if (!registry.isNativeBotSession(identity.sessionId, identity.assistantId)) return null
        if (source != null && !pageIsCurrent(registry, identity.sessionId, source)) return null
        if (ProcessWriteGate.restoring || generation != ProcessWriteGate.generation) return null

        val request = BotActionRequest(
            id = requestId,
            botId = identity.assistantId,
            sessionId = identity.sessionId,
            questionId = identity.requestId,
            kind = BotActionKind.WEBSITE,
            website = origin.url,
            host = origin.host,
        )
        synchronized(bindings) {
            bindings.remove(request)
            bindings[request] = Binding(WeakReference(request), generation, SystemClock.elapsedRealtime(), source)
        }
        return request
    }

    suspend fun stillCurrent(request: BotActionRequest): Boolean {
        val binding = synchronized(bindings) { bindings[request] }
            ?.takeIf { it.request.get() === request } ?: return false
        val website = request.website ?: return false
        val registry = registry() ?: return false
        if (!registry.isNativeBotSession(request.sessionId, request.botId)) return false
        if (SsrfGuard.cachedVerdictOrNull(website) == true) return false
        val source = binding.source
        if (source != null && !pageIsCurrent(registry, request.sessionId, source)) return false
        return !ProcessWriteGate.restoring && binding.generation == ProcessWriteGate.generation &&
            SystemClock.elapsedRealtime() - binding.createdAt < MAX_AGE_MS
    }

    private fun registry(): BrowserManagerRegistry? = GlobalContext.getOrNull()?.getOrNull<BrowserManagerRegistry>()

    private suspend fun findLoginPage(registry: BrowserManagerRegistry, sessionId: String): PageSource? {
        val browser = registry.getIfActive(sessionId) ?: return null
        return browser.currentLoginPage()?.let { PageSource(browser, it) }
    }

    private suspend fun pageIsCurrent(registry: BrowserManagerRegistry, sessionId: String, source: PageSource): Boolean =
        source.browser.isCurrentLoginPage(source.page) && registry.getIfActive(sessionId) === source.browser
}

internal data class BotWebsiteOrigin(val url: String, val host: String)

private val httpScheme = Regex("""https?://""", RegexOption.IGNORE_CASE)
private val urlInUserText = Regex(
    """(?:(?<![\p{L}\p{N}_@:/\\=])|(?<=[\u3400-\u9fff]))https?://[^\s\p{Z}<>，、！；？【】（）“”]+""",
    RegexOption.IGNORE_CASE,
)
private val hostname = Regex("""[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+""")

internal fun userSuppliedBotWebsite(text: String): BotWebsiteOrigin? {
    if (httpScheme.findAll(text).take(2).count() != 1) return null
    val url = urlInUserText.find(text)?.value
        ?.trimEnd('。', '，', '、', '！', '；', ')', ']', '）', '】', '"', '\'', '`') ?: return null
    return botWebsiteOrigin(url, allowPageParameters = false)
}

internal fun botWebsiteOrigin(raw: String, allowPageParameters: Boolean): BotWebsiteOrigin? {
    val address = runCatching { URI(raw) }.getOrNull() ?: return null
    if (!address.scheme.equals("https", ignoreCase = true) || address.rawUserInfo != null) return null
    if (!allowPageParameters && (address.rawQuery != null || address.rawFragment != null)) return null
    val host = address.host?.lowercase() ?: return null
    if (host.length > 253 || !hostname.matches(host) || host.split('.').any { it.startsWith("xn--") }) return null
    if (!address.rawAuthority.equals(host, ignoreCase = true) &&
        !address.rawAuthority.equals("$host:443", ignoreCase = true)
    ) {
        return null
    }
    val url = "https://$host/"
    if (!RuntimeUrlPolicy.isPublicShape(url) || url.toHttpUrlOrNull()?.topPrivateDomain() == null) return null
    return BotWebsiteOrigin(url, host)
}
