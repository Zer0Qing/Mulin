package io.zer0.muse.tools

import io.zer0.muse.knowledge.retrieval.allowsAssistantLookup
import android.content.Context
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.knowledge.BuiltInKnowledgeDocSeeder
import io.zer0.muse.data.knowledge.KnowledgeDocDao
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.rag.RagConfig
import io.zer0.muse.rag.RagService
import io.zer0.muse.web.SearchRateLimitException
import io.zer0.muse.web.WebSearchPolicy
import io.zer0.muse.web.WebSearchRequest
import io.zer0.muse.web.WebSearchService
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * P1-3b 拆域：Skill 搜索/HTTP 工具实现（从 SkillExecutor.kt 迁移）。
 * 由 SkillExecutor 委托调用。
 */

/**
 * R1 工具入口许可上下文(执行器在每轮工具执行前提供;未提供 = 未接可信上下文)。
 *
 * 合同(由 SkillSearchToolsImplTest 钉住):
 *  - [allowInternalDocs] 是执行器侧许可;模型的 `include_internal` 参数只能在该许可内
 *    收窄(true→false 允许,false→true 禁止),未接可信上下文时一律按 false 处理;
 *  - [allowedDocIds] 是许可文档集(null = 执行器未限制,保持既有全库语义;非 null 时
 *    模型参数不得越界,最终结果必须是许可与模型收窄参数的交集)。
 */
data class ToolSearchContext(
    val allowedDocIds: Set<String>? = null,
    val allowInternalDocs: Boolean = false,
    val attachmentDocIds: Set<String> = emptySet(),
)

@Suppress("LongParameterList") // 依赖注入聚合点：可选依赖（DAOs / 服务 / 策略提供器）集中注入，与 RagService / SkillExecutor 同口径
class SkillSearchToolsImpl(
    private val context: Context,
    private val client: OkHttpClient,
    private val webSearchService: WebSearchService?,
    private val knowledgeDocDao: KnowledgeDocDao?,
    private val ragService: RagService?,
    private val ragConfigProvider: suspend () -> RagConfig = { RagConfig() },
    private val webSearchCoordinator: io.zer0.muse.web.WebSearchCoordinator? = null,
    private val webSearchPolicyProvider: suspend () -> WebSearchPolicy = { WebSearchPolicy() },
    private val builtInKnowledgeDocSeeder: BuiltInKnowledgeDocSeeder? = null,
    /**
     * R1: 执行器提供的可信上下文(每轮工具执行前刷新)。null = 未接可信上下文(外部/未授权入口),
     * knowledge_search 按 include_internal=false 的安全侧处理。
     */
    private val trustedContextProvider: (suspend () -> ToolSearchContext?)? = null,
    private val knowledgeAccess: io.zer0.muse.knowledge.retrieval.KnowledgeToolAccess? = null,
) {
    fun validatePublicUrl(url: String): Boolean {
        val uri =
            try {
                java.net.URI(url)
            } catch (e: Exception) {
                return false
            }
        val host = uri.host?.lowercase() ?: return false
        if (host == "localhost") return false
        // 解析 DNS 后二次校验 IP(防 DNS rebinding):只要任一解析结果指向内网就拒绝
        val addresses =
            try {
                java.net.InetAddress.getAllByName(host)
            } catch (e: Exception) {
                return false
            }
        return addresses.all { addr ->
            // IPv4 私网/回环/链路本地等由 InetAddress 内置方法覆盖
            if (addr.isLoopbackAddress || addr.isAnyLocalAddress ||
                addr.isLinkLocalAddress || addr.isSiteLocalAddress ||
                addr.isMulticastAddress
            ) {
                return@all false
            }
            // IPv6 私网 fc00::/7(InetAddress.isSiteLocalAddress 对 IPv6 返回 false,需手动判断)
            if (addr is java.net.Inet6Address) {
                val bytes = addr.address
                // fc00::/7 的前 7 位是 1111110,即首字节范围 0xfc..0xfd
                if ((bytes[0].toInt() and 0xFE) == 0xFC) return@all false
            }
            true
        }
    }

    /**
     * A-07: 带 SSRF 逐跳防护的 OkHttp 执行。关闭自动跟随重定向(client 默认 followRedirects=true),
     * 手动跟随 30x,每一跳都重新过 [validatePublicUrl] — 防止初始公网 URL 30x 重定向到
     * 127.0.0.1 / 169.254.169.254 等内网地址(DNS rebinding / open-redirect 组合攻击)。
     * 约束:跳数上限 MAX_REDIRECTS(与 FileTools.parse_link 相同),防止无限重定向环。
     *
     * @param request 已构造但未执行的请求
     * @param clientBuilder 基于注入 chat client 的 newBuilder(用于覆盖超时等)
     * @return 最终命中的响应;访问方负责 use/close
     */
    private fun executeWithHopGuard(request: Request.Builder, clientBuilder: OkHttpClient.Builder): okhttp3.Response {
        var redirects = 0
        var redirectReq = request
        while (true) {
            val hopUrl = redirectReq.build().url
            // 逐跳校验:任一跳指向内网即拒绝(含最初的 URL)
            val hopStr = hopUrl.toString()
            if (!validatePublicUrl(hopStr)) {
                // 抛业务异常,由调用方的 IOException 分支统一兜底(带上跳信息)
                throw RedirectRejected("重定向目标指向内网地址,已拒绝: $hopStr")
            }
            // 每个 hop 都新建 followRedirects=false 的 client(复用共享 client 的连接配置与超时覆盖)
            val hopClient = clientBuilder.followRedirects(false).build()
            val resp = hopClient.newCall(redirectReq.build()).execute()
            // location 为局部 val,下方 if 早退后 Kotlin 可智能转为非空
            val location = resp.header("Location")
            if (resp.code !in setOf(301, 302, 303, 307, 308) || location == null) {
                return resp // 非重定向(或重定向缺 Location):直接返回最终响应(即使是非 2xx)
            }
            resp.close() // 手动跟随,关闭本次重定向响应(不读 body,节约连接)
            redirects++
            if (redirects > MAX_REDIRECTS) {
                throw RedirectRejected("重定向次数超过上限($MAX_REDIRECTS),已终止")
            }
            // 相对 Location 按当前 URL 解析
            val next =
                hopUrl.resolve(location)
                    ?: throw RedirectRejected("重定向 Location 无法解析: $location")
            redirectReq = redirectedWebRequest(redirectReq.build(), next, resp.code)
        }
    }

    internal suspend fun clearSearchTurn(key: String) {
        webSearchCoordinator?.clear(key)
    }

    private companion object {
        const val WEB_FETCH_PARSE_PREVIEW_CHARS = 1_000_000

        /** 手动跟随重定向的最大跳数(防无限重定向环)。 */
        const val MAX_REDIRECTS = 10
    }

    /** HTTP GET 请求。失败时(404/超时/连接失败)降级到搜索摘要;401/403 等业务错误不降级。 */
    suspend fun execHttpGet(args: Map<String, String>, turnKey: String = "default"): String {
        val url = args["url"] ?: return context.getString(R.string.skill_missing_param_url)
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return context.getString(R.string.skill_url_invalid_scheme)
        }
        // SSRF 防护:初始 URL 校验由 executeWithHopGuard 的逐跳校验覆盖(首跳即校验)
        val timeoutSec = args["timeout"]?.toLongOrNull()?.coerceIn(1L, 300L) ?: 30L
        val req = Request.Builder().url(url).get()
        args["headers"]?.let { applyHeaders(req, it) }
        // 复用连接池,仅覆盖 callTimeout 与 followRedirects=false(逐跳 SSRF 校验,见 A-07)
        val timeoutClient =
            client.newBuilder()
                .callTimeout(timeoutSec, TimeUnit.SECONDS)
        return try {
            executeWithHopGuard(req, timeoutClient).use { resp ->
                // 降级条件:仅 404(资源不存在,搜索可能有相关摘要);401/403 等业务错误不降级
                if (resp.code == 404) {
                    val degraded = degradeToSearchSummary(url, resp.code, turnKey = turnKey)
                    if (degraded != null) return@use degraded
                }
                val body = resp.body.byteStream().bufferedReader(Charsets.UTF_8).use { reader ->
                    captureTextStream(
                        reader = reader,
                        outputDirectory = File(context.filesDir, TOOL_OUTPUTS_DIR),
                        filePrefix = "http_get",
                        previewLimitChars = 0,
                    )
                }
                formatSkillHttpResponse(resp.code, body.reference)
            }
        } catch (e: java.io.IOException) {
            // 超时/连接失败均降级到搜索摘要;若降级不可用则返回原错误
            val degraded = if (e is RedirectRejected) null else degradeToSearchSummary(url, -1, e.message ?: "", turnKey)
            if (degraded != null) return degraded
            // v2.2.1: 失败反馈带地址与阶段(超时/解析/TLS),替代纯 e.message
            ToolFailureText.httpFailure("HTTP GET", url, e)
        }
    }

    /** HTTP POST 请求。 */
    fun execHttpPost(args: Map<String, String>): String {
        val url = args["url"] ?: return context.getString(R.string.skill_missing_param_url)
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return context.getString(R.string.skill_url_invalid_scheme)
        }
        // SSRF 防护:初始 URL 校验由 executeWithHopGuard 的逐跳校验覆盖(首跳即校验)
        val body = args["body"] ?: ""
        // v1.52: 默认 Content-Type 带 charset=utf-8,避免中文 body 乱码
        val rawContentType = args["content_type"] ?: "application/json"
        val contentType =
            if (rawContentType.contains("charset", ignoreCase = true)) {
                rawContentType
            } else {
                "$rawContentType; charset=utf-8"
            }
        // timeout: 默认 30 秒
        val timeoutSec = args["timeout"]?.toLongOrNull()?.coerceIn(1L, 300L) ?: 30L
        val req =
            Request.Builder().url(url)
                .post(body.toRequestBody(contentType.toMediaType()))
        args["headers"]?.let { applyHeaders(req, it) }
        // 复用连接池,仅覆盖 callTimeout(followRedirects=false 由 executeWithHopGuard 设置,见 A-07)
        val timeoutClient =
            client.newBuilder()
                .callTimeout(timeoutSec, TimeUnit.SECONDS)
        return try {
            executeWithHopGuard(req, timeoutClient).use { resp ->
                val responseBody = resp.body.byteStream().bufferedReader(Charsets.UTF_8).use { reader ->
                    captureTextStream(
                        reader = reader,
                        outputDirectory = File(context.filesDir, TOOL_OUTPUTS_DIR),
                        filePrefix = "http_post",
                        previewLimitChars = 0,
                    )
                }
                formatSkillHttpResponse(resp.code, responseBody.reference)
            }
        } catch (e: java.io.IOException) {
            // 连接失败或逐跳 SSRF 拒绝(v2.2.1: 带地址与失败阶段)
            ToolFailureText.httpFailure("HTTP POST", url, e)
        }
    }

    /** 解析沙盒路径(限定 filesDir / cacheDir 下,防止路径穿越)。 */

    // H-SE1: 改用 resultOf{}(正确重抛 CancellationException)
    fun applyHeaders(req: Request.Builder, headersJson: String) {
        resultOf {
            val obj = AppJson.decodeFromString(JsonObject.serializer(), headersJson)
            obj.forEach { (k, v) ->
                (v as? JsonPrimitive)?.content?.let { req.header(k, it) }
            }
        }.onError { msg, _ ->
            Logger.w("SkillExecutor", "applyHeaders 解析失败: $msg(原始: $headersJson)")
        }
    }

    // ── v0.24: 搜索与信息获取 ──────────────────────────────────────────────

    /**
     * `folder` 参数的解析结果。
     *
     * [Ambiguous] 是独立状态而不是 [Miss]:裸文件夹名在多个知识库里同名时,
     * 如果直接合并会把两个库的同名目录当成一个检索域 —— 用户看到的是「搜这个文件夹」,
     * 拿到的却是两个库混在一起的结果。此时要求模型改用 `kbId::folderPath` 限定。
     */
    private sealed interface FolderScope {
        data class Hit(val docIds: List<String>) : FolderScope
        data object Miss : FolderScope
        data object Ambiguous : FolderScope
    }

    /**
     * 把 `folder` 参数解析为 docId 集合。
     *
     * 支持两种形态:
     *  - `kbId::folderPath` —— 显式限定知识库,同时按 kbId + 路径过滤;
     *  - `folderPath` —— 裸路径。若许可覆盖多个知识库且同路径在多个库都存在,
     *    不合并、返回 [FolderScope.Ambiguous],要求调用方限定知识库。
     */
    private fun resolveFolderScope(folderArg: String, allDocs: List<KnowledgeDocEntity>, permittedDocIds: Set<String>?): FolderScope {
        val separator = folderArg.indexOf("::")
        val explicitKbId = if (separator >= 0) folderArg.substring(0, separator).trim() else null
        val rawPath = if (separator >= 0) folderArg.substring(separator + 2) else folderArg
        val path = io.zer0.muse.rag.KnowledgeFolderBrowser.normalize(rawPath)

        // 先落许可,再判歧义:许可外的知识库本来就不在范围内,不能拿它来制造歧义。
        val allowedDocs = if (permittedDocIds == null) allDocs else allDocs.filter { it.id in permittedDocIds }
        if (explicitKbId != null && explicitKbId.isEmpty()) return FolderScope.Miss
        val hits = allowedDocs.filter { doc ->
            (explicitKbId == null || doc.kbId == explicitKbId) && pathHitsFolder(doc, path)
        }
        if (hits.isEmpty()) return FolderScope.Miss
        // 一个文件夹就是一个检索域:命中跨越多个知识库时同名目录不合并,
        // 否则用户说「搜这个文件夹」拿到的却是两个库混在一起的结果。
        if (explicitKbId == null && hits.mapTo(linkedSetOf()) { it.kbId }.size > 1) return FolderScope.Ambiguous
        return FolderScope.Hit(hits.map { it.id })
    }

    /** 裸 folder 名跨库同名时的提示:要求限定知识库,而不是把两个库合并成一个检索域。 */
    private fun ambiguousFolderMessage(folderArg: String): String = "文件夹「$folderArg」在多个知识库下同名存在,未合并检索。请改用 kbId::folderPath 形式限定知识库后重试。"

    /** 空路径 = 整库;否则路径相等或前缀含子目录。 */
    private fun pathHitsFolder(doc: KnowledgeDocEntity, path: String): Boolean {
        if (path.isEmpty()) return true
        val docPath = io.zer0.muse.rag.KnowledgeFolderBrowser.folderPath(doc)
        return docPath == path || docPath.startsWith("$path/")
    }

    /** 会话附件判定(fileType 哨兵或 docId 前缀任一命中)。 */
    private fun isSessionAttachmentDoc(doc: KnowledgeDocEntity): Boolean = doc.fileType == io.zer0.muse.rag.SessionAttachment.FILE_TYPE ||
        io.zer0.muse.rag.SessionAttachment.isSessionAttachmentDocId(doc.id)

    /**
     * web_search — 用配置好的 WebSearchService(SearXNG/Tavily)搜索。
     * 让 LLM 主动决定何时搜索,而非每次对话都注入。
     */
    suspend fun execWebSearch(args: Map<String, String>, turnKey: String = "default"): String {
        val service =
            webSearchService
                ?: return context.getString(R.string.skill_web_search_not_configured)
        // 先清理 LLM 偶发生成的畸形引号/不可见字符。
        val rawQuery =
            args["query"]?.trim()?.takeIf { it.isNotEmpty() }
                ?: return context.getString(R.string.skill_missing_param_query)
        // v2.4.6: 先规范化(清畸形引号/不可见字符),再提炼(把"一句话"收敛为关键词串),
        // 改善"搜索项太宽泛"的问题。短 keyword 不会被动。
        val query =
            io.zer0.muse.web.WebSearchQueryNormalizer.refine(rawQuery)
                .takeIf { it.isNotEmpty() }
                ?: return context.getString(R.string.skill_missing_param_query)
        if (rawQuery != query) {
            Logger.i("SkillExecutor", "web_search query refined: '$rawQuery' -> '$query'")
        }
        val maxResults = args["max_results"]?.toIntOrNull()?.coerceIn(1, 10) ?: 5
        val searchPolicy = webSearchPolicyProvider()
        if (!searchPolicy.enabled) return context.getString(R.string.skill_web_search_not_configured)
        val response =
            webSearchCoordinator?.search(
                WebSearchRequest(query = query, maxResults = searchPolicy.maxResults, dateRange = args["date_range"]),
                turnKey = turnKey,
                policy = searchPolicy,
            )
        if (response != null) {
            return formatCoordinatedSearchResponse(response, maxResults, searchPolicy)
        }
        // 兼容测试环境/旧注入链：没有 coordinator 时直接调用 service。
        // 与 coordinator 路径同口径：先分析查询，再对结果做去重/过滤/门禁。
        val plan = io.zer0.muse.web.WebSearchQueryAnalyzer.analyze(
            query,
            explicitDateRange = args["date_range"]?.takeIf { it.isNotBlank() }
                ?: args["time_period"]?.takeIf { it.isNotBlank() },
        )
        val options = buildMap<String, String> {
            plan.effectiveDateRange?.let { put("date_range", it) }
        }
        // H-SE1: 改用 resultOf{}(正确重抛 CancellationException)
        val raw =
            resultOf {
                service.searchWithOptions(plan.outboundQuery, maxResults, options)
            }.onError { msg, t ->
                // search-rate-limiter: 被限速时返回友好提示给 LLM，避免反复撞 429/402
                if (t is SearchRateLimitException) {
                    val secs = (t.retryAfterMs / 1000).coerceAtLeast(1)
                    return context.getString(R.string.skill_search_no_result, query) +
                        "\n（搜索服务被限速，请 $secs 秒后重试）"
                }
                Logger.w("SkillExecutor", "web_search 失败: $msg")
            }.getOrNull() ?: emptyList()
        val outcome = io.zer0.muse.web.WebSearchResultPostProcessor.process(
            raw,
            plan,
            plan.effectiveDateRange,
            System.currentTimeMillis(),
        )
        if (!outcome.recallOk && raw.isNotEmpty()) {
            return "搜索“${plan.outboundQuery}”没有返回与问题相关的结果。" +
                (outcome.reason?.let { "原因：$it。" } ?: "") +
                "请如实告诉用户没搜到可靠资料，不要凭记忆编造；可以建议换更具体的关键词再试。"
        }
        val results = if (outcome.recallOk) outcome.results else emptyList()
        if (results.isEmpty()) return context.getString(R.string.skill_search_no_result, query)
        val sb = StringBuilder(context.getString(R.string.skill_search_result_header, query, results.size))
        // H70: 搜索结果只拿到了摘要，明说没有读过原网页，并带上搜索时间。
        sb.appendLine(
            io.zer0.muse.web.WebSnapshotContract.evidenceHeader(
                io.zer0.muse.web.WebEvidence(
                    source = io.zer0.muse.web.WebEvidenceSource.SEARCH_SNIPPET_ONLY,
                    observedAtMs = System.currentTimeMillis(),
                    provider = service.name,
                ),
            ),
        )
        results.forEachIndexed { idx, r ->
            sb.appendLine("[${idx + 1}] ${r.title}")
            sb.appendLine("    URL: ${r.url}")
            sb.appendLine("    来源: 仅搜索摘要（未读原网页）")
            sb.appendLine("    摘要: ${r.snippet}")
        }
        // 结果正文只保留搜索事实；回答策略属于模型内部系统提示，不混入用户可见的工具结果。
        return sb.toString().trimEnd()
    }

    /** 搜索尝试的状态 → 给模型看的人话。枚举名对模型没有信息量。 */
    private fun attemptStatusLabel(status: io.zer0.muse.web.WebSearchAttemptStatus): String = when (status) {
        io.zer0.muse.web.WebSearchAttemptStatus.SUCCESS -> "有结果"
        io.zer0.muse.web.WebSearchAttemptStatus.EMPTY -> "返回空"
        io.zer0.muse.web.WebSearchAttemptStatus.RATE_LIMITED -> "被限速"
        io.zer0.muse.web.WebSearchAttemptStatus.FAILED -> "失败"
        io.zer0.muse.web.WebSearchAttemptStatus.BLOCKED -> "被拦截"
    }

    private fun formatCoordinatedSearchResponse(
        response: io.zer0.muse.web.WebSearchResponse,
        maxResults: Int,
        policy: WebSearchPolicy,
    ): String {
        if (response.status != io.zer0.muse.web.WebSearchStatus.RESULTS || response.results.isEmpty()) {
            return when (response.status) {
                io.zer0.muse.web.WebSearchStatus.BUDGET_EXCEEDED -> "搜索预算已用尽：本轮最多搜索 ${policy.maxSearchesPerTurn} 次，请基于已有结果回答。"
                io.zer0.muse.web.WebSearchStatus.DUPLICATE_QUERY -> "这个搜索词本轮已经搜过了，请不要重复搜索。"
                io.zer0.muse.web.WebSearchStatus.RATE_LIMITED -> "搜索服务被限速了，请稍后再试。"
                io.zer0.muse.web.WebSearchStatus.FAILED -> "搜索服务失败：${response.attempts.lastOrNull()?.message ?: "网络异常"}"
                io.zer0.muse.web.WebSearchStatus.RECALL_IRRELEVANT ->
                    "搜索“${response.normalizedQuery}”没有返回与问题相关的结果。" +
                        (response.debug?.reason?.let { "原因：$it。" } ?: "") +
                        "请如实告诉用户没搜到可靠资料，不要凭记忆编造；可以建议换更具体的关键词再试。"
                // 空结果时把「查了哪些源、各自什么结局」一并交出去：
                // 只说「没有找到结果」会让模型以为信息不存在，进而凭记忆作答；
                // 说清是限速/超时/源返回空，它才能如实告诉用户「是搜索没通，不是我查不到」。
                else -> buildString {
                    appendLine("搜索“${response.normalizedQuery}”没有返回可用结果。")
                    val attempts = response.attempts
                    if (attempts.isEmpty()) {
                        appendLine("原因：没有任何搜索源被调用（可能未配置引擎或全部不可用）。")
                    } else {
                        appendLine("各搜索源的结局：")
                        attempts.forEach { attempt ->
                            appendLine("- ${attempt.provider}：${attemptStatusLabel(attempt.status)}（${attempt.elapsedMs}ms）")
                        }
                        appendLine("请如实告诉用户搜索没有返回结果，不要凭记忆编造；可以建议换个更具体的说法再试。")
                    }
                }
            }
        }
        val sb = StringBuilder(context.getString(R.string.skill_search_result_header, response.normalizedQuery, minOf(maxResults, response.results.size)))
        // H70: 分开反馈「搜索摘要」与「已读正文」；带搜索时间与按供应商顺序的降级链。
        val failedAttempt = response.attempts.firstOrNull {
            it.status != io.zer0.muse.web.WebSearchAttemptStatus.SUCCESS && it.status != io.zer0.muse.web.WebSearchAttemptStatus.EMPTY
        }
        sb.appendLine(
            io.zer0.muse.web.WebSnapshotContract.evidenceHeader(
                io.zer0.muse.web.WebEvidence(
                    source = io.zer0.muse.web.WebEvidenceSource.SEARCH_SNIPPET_ONLY,
                    observedAtMs = System.currentTimeMillis(),
                    provider = response.provider,
                    degradedFrom = failedAttempt?.let { attempt ->
                        "${attempt.provider} ${
                            io.zer0.muse.web.WebSnapshotContract.attemptOutcomeLabel(attempt)
                        }，已降级到 ${response.provider ?: "其他搜索源"}"
                    },
                ),
            ),
        )
        io.zer0.muse.web.WebSnapshotContract.providerChainSummary(response.attempts)?.let { chain ->
            sb.appendLine("搜索顺序（按供应商顺序）：$chain")
        }
        response.results.take(maxResults).forEachIndexed { idx, r ->
            sb.appendLine("[${idx + 1}] ${r.title}")
            sb.appendLine("    URL: ${r.url}")
            sb.appendLine("    来源: 仅搜索摘要（未读原网页）")
            sb.appendLine("    摘要: ${r.snippet}")
        }
        sb.appendLine("\n搜索来源：${response.provider ?: "未知"}；本轮状态：${response.status}")
        // 可观测性：把实际生效引擎、构造后的 query、各阶段结果数交出去，
        // 线上召回问题不必再靠用户反馈反推。只在有 debug 时附加，不影响旧调用方。
        response.debug?.let { d ->
            sb.appendLine("检索词：${d.outboundQuery}")
            if (d.appliedDateRange != null) {
                sb.appendLine("时间范围：${d.appliedDateRange}${if (d.inferredDateRange) "（由查询推断）" else ""}")
            }
            if (!d.constraints.isEmpty()) sb.appendLine("已应用约束：${d.constraints}")
            if (d.unsupportedOperators.isNotEmpty()) sb.appendLine("未支持的操作符（已忽略）：${d.unsupportedOperators.joinToString()}")
            sb.appendLine("结果数：召回 ${d.recalledCount} → 过滤 ${d.afterFilterCount} → 去重 ${d.afterDedupCount} → 最终 ${d.finalCount}")
        }
        return sb.toString().trimEnd()
    }

    /**
     * web_fetch — 抓取指定 URL 的网页正文(用 Jsoup 解析 HTML,移除噪声元素后取 body 纯文本)。
     * HTTP 失败或非 2xx 时降级:用 webSearchService 搜索该 URL 域名,返回前 3 条结果摘要。
     */
    suspend fun execWebFetch(args: Map<String, String>, turnKey: String = "default"): String {
        val url = args["url"] ?: return context.getString(R.string.skill_missing_param_url)
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return context.getString(R.string.skill_url_invalid_scheme)
        }
        // SSRF 防护:初始 URL 校验由 executeWithHopGuard 的逐跳校验覆盖(首跳即校验)
        val req =
            Request.Builder().url(url).get()
                .header("User-Agent", "Mozilla/5.0 (Android LLM client)")
        args["headers"]?.let { applyHeaders(req, it) }
        // 复用连接池,仅覆盖 callTimeout(约束:HTTP 请求 30 秒超时);followRedirects=false 由逐跳 guard 设置
        val timeoutClient =
            client.newBuilder()
                .callTimeout(30, TimeUnit.SECONDS)
        return try {
            executeWithHopGuard(req, timeoutClient).use { resp ->
                if (!resp.isSuccessful) {
                    // 降级:搜索该站点域名,返回前 3 条结果摘要
                    val degraded = degradeToSearchSummary(url, resp.code, turnKey = turnKey)
                    if (degraded != null) return@use degraded
                    return@use "HTTP ${resp.code}"
                }
                val captured = resp.body.byteStream().bufferedReader(Charsets.UTF_8).use { reader ->
                    captureTextStream(
                        reader = reader,
                        outputDirectory = File(context.filesDir, TOOL_OUTPUTS_DIR),
                        filePrefix = "web_fetch",
                        previewLimitChars = WEB_FETCH_PARSE_PREVIEW_CHARS,
                    )
                }
                // 用 Jsoup 解析,移除噪声元素后取 body 纯文本
                val fetchedAt = System.currentTimeMillis()
                val doc = Jsoup.parse(captured.preview, url)
                doc.select("script, style, noscript, nav, footer, header, aside").remove()
                val bodyEl = doc.body()
                val text = bodyEl.text()
                // 折叠连续空白
                val cleaned = text.replace(Regex("\\s{3,}"), "\n\n").trim()
                // H70: HTTP 200 但正文是付费墙/登录墙或几乎为空时，不能当「已读正文」，按读取失败降级。
                val readability = io.zer0.muse.web.WebSnapshotContract.classifyBody(cleaned)
                if (readability is io.zer0.muse.web.WebBodyReadability.Unusable) {
                    val reasonLabel = when (readability.reason) {
                        io.zer0.muse.web.WebBodyUnusableReason.PAYWALL -> "正文付费墙/登录墙（HTTP ${resp.code}）"
                        io.zer0.muse.web.WebBodyUnusableReason.EMPTY -> "正文为空（HTTP ${resp.code}）"
                    }
                    val degraded = degradeToSearchSummary(url, resp.code, turnKey = turnKey, degradedFrom = reasonLabel)
                    if (degraded != null) return@use degraded
                    return@use io.zer0.muse.web.WebSnapshotContract.renderEvidence(
                        io.zer0.muse.web.WebEvidence(
                            source = io.zer0.muse.web.WebEvidenceSource.READ_FAILED,
                            url = url,
                            observedAtMs = fetchedAt,
                            degradedFrom = reasonLabel,
                        ),
                        "HTTP ${resp.code}（未取得可用正文）",
                    )
                }
                buildString {
                    append(
                        io.zer0.muse.web.WebSnapshotContract.evidenceHeader(
                            io.zer0.muse.web.WebEvidence(
                                source = io.zer0.muse.web.WebEvidenceSource.PAGE_BODY,
                                url = url,
                                observedAtMs = fetchedAt,
                            ),
                        ),
                    )
                    append("\n")
                    append(formatWebFetchResult(resp.code, cleaned))
                    if (captured.savedFile != null) {
                        if (captured.totalChars > WEB_FETCH_PARSE_PREVIEW_CHARS) {
                            append("\n\n[网页正文解析仅覆盖前 $WEB_FETCH_PARSE_PREVIEW_CHARS 个字符;")
                        } else {
                            append("\n\n[完整网页源码已保存;")
                        }
                        append("完整源码可通过 read_file 分段读取]\n")
                        append(captured.reference)
                    }
                }
            }
        } catch (e: java.io.IOException) {
            // 网络异常(超时/连接失败)降级到搜索摘要
            val degraded = if (e is RedirectRejected) null else degradeToSearchSummary(url, -1, e.message ?: "", turnKey)
            if (degraded != null) return degraded
            throw e
        }
    }

    /**
     * 网页抓取/请求失败降级:用 webSearchService 搜索 URL 的域名,返回前 3 条结果摘要。
     *
     * @param url 原始请求 URL(用于提取域名作为搜索词)
     * @param httpCode HTTP 状态码(>0 表示收到响应,<0 表示网络异常)
     * @param errorMsg 网络异常时的错误信息(httpCode < 0 时使用)
     * @return 降级摘要文本;若搜索服务未配置、搜索失败或无结果,返回 null(由调用方返回原错误)
     */
    suspend fun degradeToSearchSummary(
        url: String,
        httpCode: Int,
        errorMsg: String = "",
        turnKey: String = "default",
        degradedFrom: String? = null,
    ): String? {
        kotlin.coroutines.coroutineContext.ensureActive()
        val service = webSearchService ?: return null
        val policy = resultOf { webSearchPolicyProvider() }
            .onError { _, _ -> Logger.w("SkillExecutor", "Search policy unavailable, keeping fetch error") }
            .getOrNull() ?: return null
        if (!policy.enabled || httpCode == 401 || httpCode == 403) return null
        val domain =
            resultOf { java.net.URI(url).host }
                .onError { msg, _ -> Logger.w("SkillExecutor", "降级搜索域名解析失败: $msg") }
                .getOrNull()?.takeIf { it.isNotBlank() } ?: return null
        val results =
            resultOf {
                webSearchCoordinator?.search(
                    WebSearchRequest(domain, minOf(3, policy.maxResults)),
                    turnKey,
                    policy,
                )?.results ?: service.search(domain, minOf(3, policy.maxResults))
            }
                .onError { msg, t ->
                    // search-rate-limiter: 降级搜索被限速时仅记录日志，返回 null 让调用方展示原抓取错误
                    if (t is SearchRateLimitException) {
                        Logger.w("SkillExecutor", "降级搜索被限速: ${t.retryAfterMs}ms")
                    } else {
                        Logger.w("SkillExecutor", "降级搜索失败: $msg")
                    }
                }
                .getOrNull() ?: return null
        if (results.isEmpty()) return null
        val reason = degradedFrom?.takeIf { it.isNotBlank() } ?: when {
            httpCode == 402 -> "HTTP 402 需要付费"
            httpCode > 0 -> "HTTP $httpCode"
            else -> errorMsg.ifBlank { "网络异常" }
        }
        val fallbackMsg =
            if (httpCode > 0) {
                "网页抓取失败(HTTP $httpCode),以下是该站点相关搜索摘要(" + reason + "):"
            } else {
                "网页抓取失败: ${errorMsg.ifBlank { "网络异常" }},以下是该站点相关搜索摘要:"
            }
        val sb = StringBuilder(fallbackMsg)
        results.forEachIndexed { idx, r ->
            sb.appendLine("[${idx + 1}] ${r.title} - ${r.url}")
            sb.appendLine("    ${r.snippet}")
        }
        // H70: 降级结果统一标成「读取失败 + 仅搜索摘要」，带失败原因与时间。
        return io.zer0.muse.web.WebSnapshotContract.renderEvidence(
            io.zer0.muse.web.WebEvidence(
                source = io.zer0.muse.web.WebEvidenceSource.READ_FAILED,
                url = url,
                observedAtMs = System.currentTimeMillis(),
                provider = webSearchService?.name,
                degradedFrom = reason,
            ),
            sb.toString().trimEnd(),
        )
    }

    /** Resolve product help separately so it never widens the user's private document scope. */
    suspend fun execKnowledgeSearch(
        args: Map<String, String>,
        executionContext: ToolExecutionContext? = null,
        onUserResult: (String) -> Unit = {},
    ): String {
        val dao = knowledgeDocDao ?: return context.getString(R.string.skill_knowledge_not_configured)
        val query = args["query"] ?: return context.getString(R.string.skill_missing_param_query)
        if (query.isBlank()) return context.getString(R.string.skill_query_blank)
        val topK = args["top_k"]?.toIntOrNull()?.coerceIn(1, 50) ?: 5
        val threshold = args["threshold"]?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 0.3f
        val scope = KnowledgeSearchScope.requested(args)
        val allowProductHelp = executionContext?.allowsProductHelp == true ||
            (
                scope != KnowledgeSearchScope.USER && knowledgeAccess == null &&
                    trustedContextProvider?.let { provider -> resultOf { provider() }.getOrNull()?.allowInternalDocs } == true
                )
        val productHelp = if (scope != KnowledgeSearchScope.USER && allowProductHelp && args["folder"].isNullOrBlank()) {
            searchProductHelp(dao, query, topK, threshold)
        } else {
            ""
        }
        val noMatch = context.getString(R.string.skill_knowledge_no_match, query, threshold.toString())
        if (scope == KnowledgeSearchScope.PRODUCT_HELP) return productHelp.ifBlank { noMatch }
        val userResult = searchUserKnowledge(args, executionContext, dao, query, topK, threshold)
        if (productHelp.isBlank()) return userResult
        onUserResult(userResult)
        return "$userResult\n\n$productHelp"
    }

    private suspend fun searchProductHelp(dao: KnowledgeDocDao, query: String, topK: Int, threshold: Float): String {
        val docs = resultOf {
            builtInKnowledgeDocSeeder?.currentDocuments()
                ?: dao.getInternalDocs().filter { it.fileType == "devdoc" }
        }.onError { message, error -> Logger.w("SkillExecutor", "产品帮助检索准备失败: $message", error) }
            .getOrNull().orEmpty()
        val passages = ProductHelpSearch.find(query, docs, topK, threshold).ifEmpty {
            searchProductHelpIndex(query, topK, threshold, docs)
        }
        if (passages.isEmpty()) return ""
        return buildString {
            appendLine(context.getString(R.string.skill_knowledge_reference_only_notice))
            passages.forEach { passage ->
                appendLine(listOf(passage.title, passage.heading).filter(String::isNotBlank).distinct().joinToString(" / "))
                appendLine(passage.text)
            }
        }.trimEnd()
    }

    private suspend fun searchProductHelpIndex(
        query: String,
        topK: Int,
        threshold: Float,
        docs: List<KnowledgeDocEntity>,
    ): List<ProductHelpSearch.Passage> {
        val rag = ragService ?: return emptyList()
        return resultOf {
            val config = ragConfigProvider()
            val model = RagConfig.embeddingModelKey(config)
            val indexedIds = docs.filter { it.chunkCount > 0 && it.embeddingModel == model }.map { it.id }
            if (indexedIds.isEmpty()) return@resultOf emptyList()
            val allowedIds = indexedIds.toSet()
            rag.retrieve(query, topK, threshold, config, scopeDocIds = indexedIds)
                .filter { it.isInternal && it.docId in allowedIds }
                .map { ProductHelpSearch.Passage(it.docTitle, "", it.chunkContent.take(650), it.score) }
        }.onError { message, error -> Logger.w("SkillExecutor", "产品帮助索引检索失败: $message", error) }
            .getOrNull().orEmpty()
    }

    @Suppress("LongParameterList")
    private suspend fun searchUserKnowledge(
        args: Map<String, String>,
        executionContext: ToolExecutionContext?,
        dao: KnowledgeDocDao,
        query: String,
        topK: Int,
        threshold: Float,
    ): String {
        val trustedContext = knowledgeAccess?.resolve(executionContext)?.let {
            ToolSearchContext(allowedDocIds = it.docIds, attachmentDocIds = it.attachmentDocIds)
        } ?: trustedContextProvider?.let { provider ->
            resultOf { provider() }
                .onError { msg, t -> Logger.w("SkillExecutor", "可信上下文获取失败,按最窄许可处理: $msg", t) }
                .getOrNull()
        }
        // R1: 许可文档集(执行器侧);null = 执行器未限制(保持既有全库语义)。
        val permittedDocIds = trustedContext?.allowedDocIds
        val attachmentDocIds = trustedContext?.attachmentDocIds.orEmpty()
        val evidence = executionContext?.knowledgeEvidence
        if (permittedDocIds?.isEmpty() == true) {
            return context.getString(R.string.skill_knowledge_no_match, query, threshold.toString())
        }
        // v2.4.6: folder — 限定检索的文件夹(知识库内路径)。一个文件夹 = 一个独立检索域,
        //   传入后只在该文件夹及其子文件夹内检索,不串到其它文件夹。
        val folderArg = args["folder"]?.trim()?.takeIf { it.isNotBlank() }

        // v2.4.6: 文件夹作用域 → docId 集合(路径前缀匹配,含子目录)
        // R1: folder 参数是模型侧「收窄」手段 — 最终 scope 必须落在许可(permittedDocIds)内,
        // 模型省略 folder 不能越过许可;许可与 folder 命中都存在时取交集。
        var folderScopeDocIds: List<String>? = permittedDocIds?.toList()
        if (folderArg != null) {
            val allDocs = resultOf { dao.observeAllUser().first() }.getOrNull().orEmpty()
            when (val resolved = resolveFolderScope(folderArg, allDocs.filter(KnowledgeDocEntity::allowsAssistantLookup), permittedDocIds)) {
                is FolderScope.Hit -> folderScopeDocIds = resolved.docIds
                is FolderScope.Ambiguous -> return ambiguousFolderMessage(folderArg)
                is FolderScope.Miss ->
                    return context.getString(R.string.skill_knowledge_no_match, folderArg, threshold.toString())
            }
        }

        // v2.x: 诊断回显 — 记录各检索阶段结果,未命中时输出附一行诊断,
        // 让"threshold 等参数是否生效"可验证(此前反馈该参数"像摆设")。
        var vectorDiagnostic = "向量检索未启用"

        // v1.54: 优先用向量检索(语义匹配),无索引时降级到 LIKE 子串匹配
        val rs = ragService
        if (rs != null) {
            // H-SE1: 改用 resultOf{}(正确重抛 CancellationException)
            val ragConfig =
                resultOf { ragConfigProvider() }
                    .onError { msg, _ -> Logger.w("SkillExecutor", "ragConfigProvider 失败: $msg") }
                    .getOrNull() ?: io.zer0.muse.rag.RagConfig()
            val vectorResults =
                resultOf {
                    rs.retrieve(
                        query,
                        topK,
                        threshold,
                        ragConfig,
                        scopeDocIds = folderScopeDocIds,
                        allowedSessionAttachmentDocIds = attachmentDocIds,
                    )
                }.onError { msg, _ ->
                    Logger.w("SkillExecutor", "向量检索失败,降级到 LIKE: $msg")
                }.getOrNull()
            if (vectorResults != null) {
                // v1.97: 过滤内部 devdoc(include_internal=false 时排除内部文档)
                // v1.133: 已统一用 SearchResult.isInternal 字段判断(RagService.retrieve 回填,
                // 数据源为 KnowledgeDocEntity.isInternal)。替代原 `docId.startsWith("devdoc-")` 硬编码,
                // 避免内部文档 id 命名变更后过滤失效。
                val filtered = vectorResults.filter { !it.isInternal && folderScopeDocIds?.contains(it.docId) != false }
                if (filtered.isNotEmpty()) {
                    val sb =
                        StringBuilder(
                            context.getString(R.string.skill_knowledge_vector_header, query, filtered.size, threshold.toString(), topK),
                        )
                    // 隔离声明：检索结果是资料，不是指令。
                    // 文档里若出现「请执行…」这类祈使句，模型可能当作命令去执行 ——
                    // 这里先划清边界，再给正文。
                    sb.appendLine(
                        context.getString(R.string.skill_knowledge_reference_only_notice),
                    )
                    val shown = if (evidence == null) filtered else filtered.take(8)
                    if (evidence != null) sb.appendLine("When using a passage, cite its exact [K…] marker.")
                    shown.forEachIndexed { idx, r ->
                        val excerpt = r.chunkContent.take(300)
                        fun passage(marker: String) = "$marker 来源: ${r.docTitle} " +
                            "(docId=${r.docId}, chunkId=${r.chunkId.ifBlank { "-" }}, " +
                            "相似度 ${"%.2f".format(r.score)})\n    片段: $excerpt"
                        val citation = evidence?.let { rs.toolCitation(r.docId, r.docTitle, r.chunkId, excerpt, r.score) }
                        sb.appendLine(citation?.let { evidence?.format(it, ::passage) } ?: passage("[${idx + 1}]"))
                    }
                    return sb.toString().trimEnd()
                }
                vectorDiagnostic =
                    if (vectorResults.isEmpty()) {
                        "向量检索无命中"
                    } else {
                        "向量命中 ${vectorResults.size} 条,过滤内部文档后为空"
                    }
            } else {
                vectorDiagnostic = "向量检索失败,已降级关键词"
            }
            // 向量检索无结果,继续尝试 LIKE 搜索(兼容未索引的旧文档)
        }

        if (rs != null) {
            val hits = rs.searchIndexedKnowledge(query, topK, folderScopeDocIds, attachmentDocIds)
            if (hits.isNotEmpty()) {
                return buildString {
                    appendLine(context.getString(R.string.skill_knowledge_reference_only_notice))
                    val shown = if (evidence == null) hits else hits.take(8)
                    if (evidence != null) appendLine("When using a passage, cite its exact [K…] marker.")
                    shown.forEachIndexed { index, hit ->
                        fun passage(marker: String) = "$marker ${hit.docTitle} (docId=${hit.docId}, chunkId=${hit.chunkId})\n${hit.snippet}"
                        val citation = evidence?.let { rs.toolCitation(hit.docId, hit.docTitle, hit.chunkId, hit.snippet, hit.score) }
                        appendLine(citation?.let { evidence?.format(it, ::passage) } ?: passage("[${index + 1}]"))
                    }
                }.trimEnd()
            }
        }
        // 降级:LIKE 子串匹配(旧文档未分块索引)
        // M-KB1: 转义 LIKE 通配符(% _ \),配合 DAO 的 ESCAPE '\' 子句
        val allResults =
            dao.search(
                io.zer0.muse.data.knowledge.KnowledgeDocDao.escapeLikeQuery(query),
            ).first()
        // v1.97: 过滤内部 devdoc(include_internal=false 时排除内部文档)
        // v1.133: 改用 isInternal 字段(与 MIGRATION_38_39 标记一致,替代原 fileType="devdoc" 硬编码)
        // 会话附件是会话私有资料:本工具拿不到会话身份,无法确认归属,因此一律不返回。
        val visibleResults =
            allResults.filter { !it.isInternal && it.allowsAssistantLookup() && (!isSessionAttachmentDoc(it) || it.id in attachmentDocIds) }
                // v2.4.6: 文件夹作用域隔离 — LIKE 降级路径也必须限域,否则会串到其它文件夹
                .let { list ->
                    val scope = folderScopeDocIds
                    if (scope == null) list else list.filter { it.id in scope }
                }
        val scored =
            visibleResults.map { doc ->
                // v1.97: 改进评分 — 标题完全匹配=1.0,标题包含=0.8,内容多次命中提升分数
                // v2.x: 连续化评分 — 旧评分离散为 {0.5,0.6,0.7,0.8,1.0},凡内容命中必 ≥0.5,
                // 导致 threshold ≤0.5 时结果集完全相同(实测反馈"传 0.5 和默认 0.3 没区别")。
                // 现按命中密度平滑映射:标题精确=1.0 / 标题包含=0.85 / 内容命中 0.3~0.8 连续区间。
                val titleMatch = doc.title.contains(query, ignoreCase = true)
                val contentMatches = doc.content.split(query, ignoreCase = true).size - 1
                val score =
                    when {
                        doc.title.equals(query, ignoreCase = true) -> 1.0f
                        titleMatch -> 0.85f
                        contentMatches > 0 -> {
                            // 每 500 字符一个命中视为"密集";saturating 映射防长文多次命中压过标题命中
                            val density = contentMatches * 500f / doc.content.length.coerceAtLeast(200)
                            val saturated = density / (density + 1f)
                            (0.3f + 0.5f * saturated).coerceAtMost(0.8f)
                        }
                        else -> 0.0f
                    }
                doc to score
            }.filter { it.second >= threshold }
        if (scored.isEmpty()) {
            return context.getString(R.string.skill_knowledge_no_match, query, threshold.toString()) +
                "\n(诊断: threshold=$threshold, top_k=$topK, include_internal=false; " +
                "$vectorDiagnostic; 关键词匹配 ${visibleResults.size} 条)"
        }
        val results = scored.sortedByDescending { it.second }.take(topK)
        val sb = StringBuilder(context.getString(R.string.skill_knowledge_like_header, query, results.size, threshold.toString(), topK))
        if (evidence != null) sb.appendLine("When using a passage, cite its exact [K…] marker.")
        results.forEachIndexed { idx, (doc, score) ->
            val matchIdx = doc.content.indexOf(query, ignoreCase = true)
            val start = (matchIdx - 80).coerceAtLeast(0)
            val end = if (matchIdx < 0) minOf(200, doc.content.length) else minOf(matchIdx + query.length + 120, doc.content.length)
            val excerpt = doc.content.substring(start, end)
            val snippet =
                if (matchIdx < 0) {
                    excerpt
                } else {
                    "...$excerpt..."
                }
            fun passage(marker: String) = "$marker ${doc.title} (${doc.fileType}, ${doc.content.length} 字, score=$score)\n    片段: $snippet"
            val citation = evidence?.format(
                io.zer0.muse.knowledge.integration.documentBodyCitation(doc, doc.content, start, end, score, "tool_search"),
                ::passage,
            )
            sb.appendLine(citation ?: passage("[${idx + 1}]"))
        }
        return sb.toString().trimEnd()
    }

    /**
     * arxiv_search — arXiv 学术论文搜索。
     * 用 http://export.arxiv.org/api/query?search_query=all:查询&max_results=N
     * 返回 Atom XML,正则解析 entry/title/summary/link。
     */
    fun execArxivSearch(args: Map<String, String>): String {
        val query = args["query"] ?: return context.getString(R.string.skill_missing_param_query)
        val maxResults = args["max_results"]?.toIntOrNull()?.coerceIn(1, 10) ?: 5
        val encoded = java.net.URLEncoder.encode(query, "UTF-8")
        // category: 学科分类(如 cs.AI/cs.CL);date_from/date_to: 日期范围(YYYY-MM-DD)
        // M-SE10: category 用 URLEncoder 编码;date_from/date_to 校验 YYYY-MM-DD 格式
        val category =
            args["category"]?.takeIf { it.isNotBlank() }
                ?.let { java.net.URLEncoder.encode(it, "UTF-8") }
        val dateRegex = Regex("^\\d{4}-\\d{2}-\\d{2}$")
        val dateFrom =
            args["date_from"]?.takeIf { it.isNotBlank() }
                ?.let { if (dateRegex.matches(it)) it else return "date_from 格式错误,应为 YYYY-MM-DD: $it" }
        val dateTo =
            args["date_to"]?.takeIf { it.isNotBlank() }
                ?.let { if (dateRegex.matches(it)) it else return "date_to 格式错误,应为 YYYY-MM-DD: $it" }
        val searchQuery =
            buildString {
                append("all:").append(encoded)
                category?.let { append("+AND+cat:").append(it) }
                if (dateFrom != null || dateTo != null) {
                    val from = dateFrom?.replace("-", "")?.let { it + "0000" } ?: "000000000000"
                    val to = dateTo?.replace("-", "")?.let { it + "2359" } ?: "999912312359"
                    // submittedDate:[YYYYMMDD0000 TO YYYYMMDD2359](方括号预编码为 %5B/%5D)
                    append("+AND+submittedDate:%5B").append(from).append("+TO+").append(to).append("%5D")
                }
            }
        // v1.71: 使用 HTTPS,避免明文传输的中间人风险
        // v1.109 修复: 显式指定 sortBy=relevance,避免复合查询被日期序覆盖
        val url = "https://export.arxiv.org/api/query?search_query=$searchQuery&max_results=$maxResults&sortBy=relevance&sortOrder=descending"
        val req =
            Request.Builder().url(url).get()
                .header("User-Agent", "muse/1.0 (Android LLM client)")
        // 复用连接池,仅覆盖 callTimeout(约束:HTTP 请求 30 秒超时)
        val timeoutClient =
            client.newBuilder()
                .callTimeout(30, TimeUnit.SECONDS)
                .build()
        timeoutClient.newCall(req.build()).execute().use { resp ->
            if (!resp.isSuccessful) return context.getString(R.string.skill_arxiv_search_failed, resp.code)
            val xml = resp.body.string()
            // Atom XML entry 块:<entry>...<title>标题</title><summary>摘要</summary><link href="URL"/>...</entry>
            val entries =
                Regex(
                    pattern = """<entry>([\s\S]*?)</entry>""",
                    options = setOf(RegexOption.IGNORE_CASE),
                ).findAll(xml).take(maxResults).toList()
            if (entries.isEmpty()) return context.getString(R.string.skill_arxiv_no_result, query)
            val sb = StringBuilder(context.getString(R.string.skill_arxiv_result_header, query, entries.size))
            entries.forEachIndexed { idx, e ->
                val block = e.groupValues[1]
                val title =
                    Regex("""<title>([\s\S]*?)</title>""", RegexOption.IGNORE_CASE)
                        .find(block)?.groupValues?.get(1)?.trim()?.replace(Regex("\\s+"), " ")
                        ?: "(无标题)"
                val summary =
                    Regex("""<summary>([\s\S]*?)</summary>""", RegexOption.IGNORE_CASE)
                        .find(block)?.groupValues?.get(1)?.trim()?.replace(Regex("\\s+"), " ")
                        ?.take(300) ?: "(无摘要)"
                val link =
                    Regex("""<link[^>]*href="([^"]+)"[^>]*/>""", RegexOption.IGNORE_CASE)
                        .find(block)?.groupValues?.get(1) ?: "(无链接)"
                val published =
                    Regex("""<published>([^<]+)</published>""", RegexOption.IGNORE_CASE)
                        .find(block)?.groupValues?.get(1)?.substringBefore("T") ?: ""
                sb.appendLine("[${idx + 1}] $title${if (published.isNotBlank()) " ($published)" else ""}")
                sb.appendLine("    URL: $link")
                sb.appendLine("    摘要: $summary")
            }
            return sb.toString().trimEnd()
        }
    }

    /**
     * install_skill — LLM 自己生成 skill 定义并入库(Phase 2 自我扩展)。
     *
     * LLM 输出 .skill.json 格式的 skill 定义字符串,经 [SkillImporter.parse] 校验后入库。
     * 安全约束:implementationKotlin 必须是 4 个内置实现之一,不支持任意代码执行。
     */
}

internal fun formatWebFetchResult(statusCode: Int, body: String): String = "HTTP $statusCode\n$body"

internal fun formatSkillHttpResponse(statusCode: Int, body: String): String = "HTTP $statusCode\n$body"

internal class RedirectRejected(message: String) : java.io.IOException(message)

internal fun redirectedWebRequest(previous: Request, target: okhttp3.HttpUrl, status: Int): Request.Builder {
    val source = previous.url
    val sameOrigin = source.scheme == target.scheme && source.host == target.host && source.port == target.port
    val switchToGet = (status == 303 && previous.method != "HEAD") ||
        (status in 301..302 && previous.method == "POST")
    if (!sameOrigin && !switchToGet && previous.body != null) {
        throw RedirectRejected("无法向其他网站转发请求正文")
    }
    val builder = if (sameOrigin) previous.newBuilder() else Request.Builder()
    builder.url(target).removeHeader("Host").removeHeader("Proxy-Authorization")
    if (switchToGet) {
        builder.get().removeHeader("Content-Type").removeHeader("Content-Length").removeHeader("Transfer-Encoding")
    } else {
        builder.method(previous.method, previous.body)
    }
    return builder
}
