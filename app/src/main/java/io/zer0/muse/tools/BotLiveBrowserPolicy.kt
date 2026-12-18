package io.zer0.muse.tools

import io.zer0.muse.runtime.RuntimeUrlPolicy
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.nodes.Document

internal data class BotLiveBrowserBinding(
    val botId: String,
    val originSessionId: String,
    val requestMessageId: String,
    val taskId: String,
    val runId: String,
    val revision: Int,
    val spaceId: String,
    val writeGeneration: Long,
    val accountScopeId: String,
) {
    internal fun isComplete(): Boolean = revision > 0 && writeGeneration >= 0 &&
        listOf(botId, originSessionId, requestMessageId, taskId, runId, spaceId, accountScopeId).none(String::isBlank)
}

internal enum class BotLiveBrowserPermission { OPEN, AUTOMATE, VIEW, TAKE_OVER, HAND_BACK }

/** Checks the native source and live control ledger, including revocation and the current run. */
internal fun interface BotLiveBrowserAuthority {
    fun permits(binding: BotLiveBrowserBinding, permission: BotLiveBrowserPermission): Boolean
}

internal sealed interface BotLiveBrowserTarget {
    val selector: String

    data class Text(override val selector: String) : BotLiveBrowserTarget
    data class Link(override val selector: String) : BotLiveBrowserTarget
    data class Filter(
        override val selector: String,
        val destinations: Map<String, HttpUrl>,
    ) : BotLiveBrowserTarget
}

/** These selectors, routes and account markers come from native configuration and user authorization. */
internal class BotLiveBrowserGrant(
    val landing: HttpUrl,
    publicPages: Set<HttpUrl>,
    accountPages: Set<HttpUrl>,
    targets: Map<String, BotLiveBrowserTarget>,
    val expiresAtElapsedMs: Long,
    inlineLoginPaths: Set<String> = emptySet(),
    challengeSelectors: Set<String> = emptySet(),
    val accountCheck: BotLiveBrowserAccountCheck? = null,
    accountPageMarkers: Map<HttpUrl, String> = emptyMap(),
) {
    val trustedFallback: HttpUrl = landing.newBuilder().encodedPath("/").query(null).fragment(null).build()
    private val publicPages = publicPages.toSet()
    private val accountPages = accountPages.toSet()
    private val inlineLoginPaths = inlineLoginPaths.toSet()
    private val challengeSelectors = challengeSelectors.toSet()
    private val accountPageMarkers = accountPageMarkers.toMap()
    val targets = targets.mapValues { (_, target) ->
        when (target) {
            is BotLiveBrowserTarget.Text -> target
            is BotLiveBrowserTarget.Link -> target
            is BotLiveBrowserTarget.Filter -> target.copy(destinations = target.destinations.toMap())
        }
    }

    init {
        require(sameOrigin(landing) && landing.port == 443 && RuntimeUrlPolicy.isPublicShape(landing.toString()))
        require(allowsPage(landing) && this.publicPages.intersect(this.accountPages).isEmpty())
        require((this.publicPages + this.accountPages).all(::sameOrigin))
        accountCheck?.let { require(sameOrigin(it.endpoint) && !allowsPage(it.endpoint)) }
        require(this.accountPages.isEmpty() || accountCheck != null)
        require(this.accountPageMarkers.keys == this.accountPages)
        require(
            this.inlineLoginPaths.all { path ->
                path == landing.resolve(path)?.encodedPath && path.startsWith("/") && !path.startsWith("//")
            },
        )
        this.targets.values.filterIsInstance<BotLiveBrowserTarget.Filter>().forEach { filter ->
            require(filter.destinations.values.all(::allowsPage))
        }
        val emptyDocument = Document("")
        (this.targets.values.map(BotLiveBrowserTarget::selector) + this.challengeSelectors + this.accountPageMarkers.values)
            .forEach { selector ->
                require(selector.isNotBlank())
                emptyDocument.select(selector)
            }
    }

    fun sameOrigin(url: HttpUrl): Boolean = url.isHttps && url.host == landing.host && url.port == landing.port &&
        url.encodedUsername.isEmpty() && url.encodedPassword.isEmpty() && url.fragment == null

    fun allowsPage(url: HttpUrl): Boolean = url in publicPages || url in accountPages
    fun requiresAccount(url: HttpUrl): Boolean = url in accountPages

    fun allowsHumanMain(url: HttpUrl): Boolean = inlineLoginPaths.isNotEmpty() && sameOrigin(url) &&
        (url in publicPages || url in accountPages || url.encodedPath in inlineLoginPaths)

    fun allowsHumanPost(url: HttpUrl): Boolean = sameOrigin(url) && url.query == null && url.encodedPath in inlineLoginPaths

    fun needsHuman(url: HttpUrl, doc: Document): Boolean = doc.selectFirst(CHALLENGE_SELECTOR) != null ||
        challengeSelectors.any { doc.selectFirst(it) != null } ||
        accountPageMarkers[url]?.let { doc.select(it).size != 1 } == true

    private companion object {
        const val CHALLENGE_SELECTOR = "input[type=password],input[autocomplete~=one-time-code|current-password|new-password]," +
            "input[name~=(?i)^(otp|totp|captcha|passcode|verification_code)$]," +
            "iframe[src~=(?i)captcha|challenge|turnstile],[data-sitekey],meta[http-equiv=refresh]"
    }
}

/** The approved site's authenticated endpoint returns an opaque, account-bound marker in this header. */
internal class BotLiveBrowserAccountCheck(val accountScopeId: String, val endpoint: HttpUrl, val expectedMarker: String) {
    init {
        require(accountScopeId.isNotBlank() && expectedMarker.isNotBlank())
    }
    companion object {
        const val HEADER = "X-Bot-Account-Scope"
    }
}

internal sealed interface BotLiveBrowserCommand {
    data class Navigate(val url: String) : BotLiveBrowserCommand
    data class Read(val target: String) : BotLiveBrowserCommand
    data class Click(val target: String) : BotLiveBrowserCommand
    data class Fill(val target: String, val option: String) : BotLiveBrowserCommand
    data class ApplyFilter(val target: String) : BotLiveBrowserCommand
}

internal enum class BotLiveBrowserBlock {
    UNAVAILABLE,
    STALE,
    BUSY,
    NEEDS_HUMAN,
    UNVERIFIED,
    OUTSIDE_SCOPE,
    PAGE_ERROR,
}

internal sealed interface BotLiveBrowserResult {
    data class Ready(val pageGeneration: Long) : BotLiveBrowserResult
    data class UntrustedText(val pageGeneration: Long, val text: String) : BotLiveBrowserResult
    data class Blocked(val reason: BotLiveBrowserBlock) : BotLiveBrowserResult
}

internal sealed interface BotLiveBrowserHandBack {
    data class AccountVerified(val pageGeneration: Long) : BotLiveBrowserHandBack
    data class Blocked(val reason: BotLiveBrowserBlock) : BotLiveBrowserHandBack
}

internal enum class BotLiveBrowserPhase {
    AUTOMATIC,
    DRAINING,
    NEEDS_HUMAN,
    HUMAN,
    RECHECKING,
    PAUSED,
    SYSTEM_BROWSER,
    CLOSED,
}

internal data class BotLiveBrowserState(
    val phase: BotLiveBrowserPhase,
    val pageGeneration: Long,
    val host: String,
    val hasPreview: Boolean = false,
    val canResumePublic: Boolean = false,
    val humanPageCommitted: Boolean = false,
    /** 预览/接管画面的截取时刻（0 表示当前没有可展示的画面）。 */
    val previewCapturedAtMillis: Long = 0L,
)

internal fun String.botLiveBrowserUrl(): HttpUrl? = takeIf { it.length <= 2_048 && it.none(Char::isISOControl) }?.toHttpUrlOrNull()
