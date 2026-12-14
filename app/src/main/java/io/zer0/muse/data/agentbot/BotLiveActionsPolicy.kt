package io.zer0.muse.data.agentbot

import io.zer0.common.Hashing
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.time.Clock
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

internal enum class BotLiveActionRoute { READ, WEB_READ, WEB_DOWNLOAD, TERMINAL_WITH_APPROVAL, BLOCKED }

internal data class BotLiveActionSource(val text: String, val createdAt: Long, val activeScope: Boolean = true)

internal object BotLiveActionsPolicy {
    private val localReads = setOf("find_tools", "calculator")

    // These commands must reach the isolated bridge, which only exposes granted reads and filters.
    private val webReads = setOf(
        "browser_navigate",
        "browser_click",
        "browser_type",
        "browser_extract",
        "browser_snapshot",
        "browser_scroll_bottom",
        "browser_get_html",
        "browser_screenshot",
    )

    fun route(name: String, local: Boolean): BotLiveActionRoute = when {
        !local -> BotLiveActionRoute.BLOCKED
        name in localReads -> BotLiveActionRoute.READ
        name in webReads -> BotLiveActionRoute.WEB_READ
        name == "browser_download" -> BotLiveActionRoute.WEB_DOWNLOAD
        name == BOT_LIVE_TERMINAL_START -> BotLiveActionRoute.TERMINAL_WITH_APPROVAL
        else -> BotLiveActionRoute.BLOCKED
    }

    fun matchesUserTerminalCommand(originalRequest: String, rawArguments: String): Boolean {
        val args = arguments(rawArguments) ?: return false
        val proposed = args["command"] as? JsonPrimitive ?: return false
        if (!proposed.isString || proposed.content.length !in 1..MAX_TERMINAL_COMMAND_LENGTH) return false
        return userTerminalCommand(originalRequest) == proposed.content.trim()
    }

    fun userTerminalCommand(originalRequest: String): String? =
        exactUserCommand.findAll(originalRequest).take(2).toList().singleOrNull()?.groupValues?.get(1)
            ?.trim()?.takeIf { it.length in 1..MAX_TERMINAL_COMMAND_LENGTH }

    private val exactUserCommand = Regex("(?m)^```(?:sh|bash|shell)[ \\t]*\\r?\\n([^\\r\\n]+)\\r?\\n```[ \\t]*$")
    private const val MAX_TERMINAL_COMMAND_LENGTH = 512

    fun arguments(raw: String): JsonObject? {
        if (raw.length > MAX_ARGUMENT_LENGTH || !boundedDepth(raw)) return null
        return runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonObject
    }

    fun downloadSpec(origin: String, month: YearMonth, region: String): BotLiveActionSpec {
        // Call and page IDs can change across retries of the same requested effect at this site.
        val identity = JsonArray(listOf(JsonPrimitive(origin), JsonPrimitive(month.toString()), JsonPrimitive(region)))
        val digest = Hashing.sha256Hex(identity.toString())
        return BotLiveActionSpec("effect-$digest", BotLiveActionKind.DOWNLOAD, digest)
    }

    fun permits(
        kind: BotLiveActionKind,
        sources: List<BotLiveActionSource>,
        arguments: JsonObject,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Boolean {
        if (sources.isEmpty()) return false
        val intents = sources.map { BotLiveIntents.parse(it.text, emptyList()) }
        if (kind != BotLiveActionKind.DOWNLOAD) {
            return intents.none { it.blockSubmission } && sources.none { noSubmission.containsMatchIn(it.text) }
        }
        if (intents.any { it.blockDownload } || sources.any { noDownload.containsMatchIn(it.text) }) return false
        return matchesDownloadScope(sources, intents, arguments, zone)
    }

    fun permitsDownloadConfirmation(sources: List<BotLiveActionSource>, arguments: JsonObject): Boolean {
        val original = sources.firstOrNull() ?: return false
        val intents = sources.map { BotLiveIntents.parse(it.text, emptyList()) }
        if (intents.first().blockDownload || noDownload.containsMatchIn(original.text)) return false
        return matchesDownloadScope(sources, intents, arguments, ZoneId.systemDefault())
    }

    private fun matchesDownloadScope(
        sources: List<BotLiveActionSource>,
        intents: List<BotLiveIntent>,
        arguments: JsonObject,
        zone: ZoneId,
    ): Boolean {
        val amendments = sources.zip(intents)
            .filter { (source, _) -> source.activeScope }
            .flatMap { (_, intent) -> intent.scopeChanges }
            .associate { it.field to it.value }
        val region = amendments[BotLiveScopeField.REGION]
        if (region != null && comparableRegion(region) != comparableRegion(arguments.string("region"))) return false
        val month = downloadMonth(arguments) ?: return false
        val period = sources.zip(intents).mapIndexedNotNull { index, (source, intent) ->
            if (!source.activeScope) return@mapIndexedNotNull null
            val clock = Clock.fixed(Instant.ofEpochMilli(source.createdAt), zone)
            val amended = intent.scopeChanges.lastOrNull { it.field == BotLiveScopeField.PERIOD }
            if (amended != null) {
                val relative = BotLivePeriods.recognize(amended.value) ?: return false
                BotLivePeriods.resolve(relative, clock, zone)
            } else if (index == 0) {
                BotLivePeriods.parse(source.text, clock, zone)
            } else {
                null
            }
        }.lastOrNull()
        return period == null || (
            period.startInclusive == month.atDay(1) &&
                period.endExclusive == month.plusMonths(1).atDay(1)
            )
    }

    private fun boundedDepth(raw: String): Boolean {
        var depth = 0
        var quoted = false
        var escaped = false
        for (char in raw) {
            if (quoted) {
                when {
                    escaped -> escaped = false
                    char == '\\' -> escaped = true
                    char == '"' -> quoted = false
                }
            } else {
                when (char) {
                    '"' -> quoted = true
                    '{', '[' -> if (++depth > MAX_DEPTH) return false
                    '}', ']' -> if (--depth < 0) return false
                }
            }
        }
        return !quoted && depth == 0
    }

    fun downloadMonth(arguments: JsonObject): YearMonth? = arguments.string("month")?.let { month ->
        if (!month.matches(monthPattern)) return@let null
        runCatching { YearMonth.parse(month) }.getOrNull()?.takeIf { it.year > 0 }
    }

    fun displayRegion(arguments: JsonObject): String? = arguments.string("region")?.let(::comparableRegion)
        ?.takeIf { it in displayRegions }

    fun comparableRegion(value: String?): String? = value?.let { raw ->
        val normalized = normalizeBotLiveText(raw).lowercase()
        regionAliases[normalized] ?: normalized
    }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)
        ?.takeIf { it.isString }?.content

    fun downloadPage(arguments: JsonObject): Long? {
        if (arguments.keys != setOf("region", "month", "pageGeneration")) return null
        return (arguments["pageGeneration"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
            ?.takeIf { it > 0 }
    }

    private const val MAX_ARGUMENT_LENGTH = 65_536
    private const val MAX_DEPTH = 32
    private val monthPattern = Regex("[0-9]{4}-[0-9]{2}")
    private val regionAliases = mapOf(
        "華東" to "华东", "east china" to "华东", "華南" to "华南", "south china" to "华南",
        "華北" to "华北", "north china" to "华北", "華中" to "华中", "central china" to "华中",
        "southwest china" to "西南", "northwest china" to "西北", "東北" to "东北",
        "northeast china" to "东北", "全國" to "全国", "nationwide" to "全国",
    )
    private val displayRegions = BotReportRegion.entries.mapTo(hashSetOf(), BotReportRegion::canonical)
    private val noDownload = Regex(
        "(?:不要|先别|先別|别|別|先不|不必|禁止|不准|停止|暂不)(?:再|去|自动)?(?:下载|下載)|" +
            "\\b(?:do not|don't|never|without|avoid|no|hold off on|stop)\\s+(?:automatically\\s+)?download(?:ing|s)?\\b|" +
            "ダウンロードしない|다운로드하지\\s*마|не\\s+скачива|no\\s+descarg|não\\s+(?:baixe|baixar)",
        RegexOption.IGNORE_CASE,
    )
    private val noSubmission = Regex(
        "(?:不要|先别|先別|别|別|先不|不必|禁止|不准|停止|暂不)(?:再|去|自动)?(?:提交|外发|外發|发送|發送|上传|上傳|删除|刪除)|" +
            "\\b(?:do not|don't|never|without|avoid|no|hold off on|stop)\\s+(?:automatically\\s+)?" +
            "(?:submit(?:ting)?|send(?:ing)?|upload(?:ing)?|delet(?:e|ing)|publish(?:ing)?)\\b|" +
            "送信しない|제출하지\\s*마|не\\s+отправля|no\\s+env[ií]|não\\s+envi",
        RegexOption.IGNORE_CASE,
    )
}

internal enum class BotReportRegion(val canonical: String) {
    EAST_CHINA("华东"),
    SOUTH_CHINA("华南"),
    NORTH_CHINA("华北"),
    CENTRAL_CHINA("华中"),
    SOUTHWEST_CHINA("西南"),
    NORTHWEST_CHINA("西北"),
    NORTHEAST_CHINA("东北"),
    NATIONWIDE("全国"),
}
