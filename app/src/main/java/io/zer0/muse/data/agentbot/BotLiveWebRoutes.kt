package io.zer0.muse.data.agentbot

import io.zer0.muse.runtime.RuntimeUrlPolicy
import io.zer0.muse.tools.BotLiveBrowserAccountCheck
import io.zer0.muse.tools.BotLiveBrowserCommand
import io.zer0.muse.tools.BotLiveBrowserGrant
import io.zer0.muse.tools.BotLiveBrowserTarget
import io.zer0.muse.tools.BrowserAutomationTool
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URI
import java.net.URISyntaxException

/** A site contract supplied by a native integration after independent account enrollment. */
internal class BotLiveWebRegisteredSite(
    val botId: String,
    val spaceId: String,
    val landing: HttpUrl,
    private val account: BotLiveBrowserAccountCheck?,
    publicPages: Set<HttpUrl>,
    accountPageMarkers: Map<HttpUrl, String>,
    targets: Map<String, BotLiveBrowserTarget>,
    loginPaths: Set<String>,
    challengeSelectors: Set<String> = emptySet(),
    publicReports: Set<BotLiveWebPublicReport> = emptySet(),
) {
    private val publicPages = publicPages.toSet()
    private val accountPages = accountPageMarkers.toMap()
    private val targets = targets.mapValues { (_, target) ->
        when (target) {
            is BotLiveBrowserTarget.Text -> target
            is BotLiveBrowserTarget.Link -> target
            is BotLiveBrowserTarget.Filter -> target.copy(destinations = target.destinations.toMap())
        }
    }
    private val loginPaths = loginPaths.toSet()
    private val challenges = challengeSelectors.toSet()
    val publicReports = publicReports.toSet()

    init {
        require(botId.isNotBlank() && spaceId.isNotBlank())
        require(BotLiveWebRoutes.safeUrl(landing.toString()) == landing)
        require(
            (this.publicPages + accountPages.keys + listOfNotNull(account?.endpoint)).all {
                RuntimeUrlPolicy.isPublicShape(it.toString())
            },
        )
        require(this.targets.keys.all(BotLiveWebRoutes::isTarget))
        val grant = grant(Long.MAX_VALUE)
        require(
            this.publicReports.all { report ->
                report.page in this.publicPages && BotLiveWebRoutes.safeUrl(report.page.toString()) == report.page &&
                    grant.sameOrigin(report.url) && !grant.requiresAccount(report.url) &&
                    BotLiveWebRoutes.safeUrl(report.url.toString()) == report.url && report.sales.valid() &&
                    report.format in setOf(BotLiveDeliveryFormat.CSV, BotLiveDeliveryFormat.TSV) &&
                    report.url.encodedPath.endsWith(".${report.format.extension}", ignoreCase = true)
            },
        )
    }

    fun grant(expiry: Long) = BotLiveBrowserGrant(
        landing, publicPages, accountPages.keys, targets, expiry, loginPaths, challenges, account, accountPages,
    )
}

internal data class BotLiveWebPublicReport(
    val page: HttpUrl,
    val url: HttpUrl,
    val sales: BotLiveDeliverySalesScope,
    val format: BotLiveDeliveryFormat,
)

internal object BotLiveWebRoutes {
    private val urls = Regex("(?i)(?<![\\p{L}\\p{N}:/])https?://[^\\s<>\\[\\]{}()\\\"`，。；、！？]+")
    private val targetId = Regex("[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,63}")
    private val publicName = Regex("(?i)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z][a-z0-9-]{1,62}")

    fun sourceUrl(text: String): HttpUrl? {
        if (text.length > 32_768) return null
        val urlsInMessage = urls.findAll(text).map { it.value.trimEnd('.', ',', ';', '!', '?', '\'') }.distinct()
        return urlsInMessage.singleOrNull()?.let(::safeUrl)
    }

    fun safeUrl(raw: String): HttpUrl? {
        if (raw.length !in 1..2_048 || !RuntimeUrlPolicy.isPublicShape(raw)) return null
        val parsed = try {
            URI(raw)
        } catch (_: URISyntaxException) {
            return null
        }
        val host = parsed.host ?: return null
        if (!parsed.scheme.equals("https", ignoreCase = true) || !publicName.matches(host) ||
            parsed.rawUserInfo != null || parsed.rawQuery != null || parsed.rawFragment != null ||
            parsed.port !in setOf(-1, 443)
        ) {
            return null
        }
        return raw.toHttpUrlOrNull()?.takeIf { it.host.equals(host, ignoreCase = true) }
    }

    fun publicGrant(url: HttpUrl, expiry: Long) = BotLiveBrowserGrant(
        landing = url,
        publicPages = setOf(url),
        accountPages = emptySet(),
        targets = mapOf(
            "title" to BotLiveBrowserTarget.Text("title"),
            "content" to BotLiveBrowserTarget.Text("body"),
        ),
        expiresAtElapsedMs = expiry,
    )

    fun isTarget(value: String): Boolean = targetId.matches(value)

    fun command(name: String, arguments: String): BotLiveBrowserCommand? {
        if (arguments.length > 4_096) return null
        val args = BotLiveActionsPolicy.arguments(arguments) ?: return null
        fun field(name: String) = (args[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
        fun target() = field("selector")?.takeIf(::isTarget)
        fun hasOnly(vararg names: String) = args.keys == names.toSet()
        return when (name) {
            BrowserAutomationTool.TOOL_NAVIGATE -> field("url")?.takeIf {
                hasOnly("url") && it.length <= 2_048
            }?.let { BotLiveBrowserCommand.Navigate(it) }
            BrowserAutomationTool.TOOL_EXTRACT -> target()?.takeIf { hasOnly("selector") }?.let { BotLiveBrowserCommand.Read(it) }
            BrowserAutomationTool.TOOL_CLICK -> target()?.takeIf { hasOnly("selector") }?.let { BotLiveBrowserCommand.Click(it) }
            BrowserAutomationTool.TOOL_TYPE -> {
                val option = field("text")?.takeIf(::isTarget)
                target()?.takeIf { option != null && hasOnly("selector", "text") }?.let {
                    BotLiveBrowserCommand.Fill(it, requireNotNull(option))
                }
            }
            else -> null // Full HTML, screenshots, downloads and arbitrary page input cannot be delegated here.
        }
    }
}
