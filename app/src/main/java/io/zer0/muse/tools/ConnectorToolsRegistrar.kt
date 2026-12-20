package io.zer0.muse.tools

import io.zer0.ai.core.OAuthConfig
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.auth.OAuthManager
import io.zer0.muse.connector.ConnectorAccessStore
import io.zer0.muse.connector.ConnectorAuditStatus
import io.zer0.muse.connector.allowedConnectorDocument
import io.zer0.muse.connector.ConnectorConfig
import io.zer0.muse.connector.ConnectorDocumentGrant
import io.zer0.muse.connector.ConnectorOwner
import io.zer0.muse.connector.ConnectorStore
import io.zer0.muse.connector.connectorApiOrigin
import io.zer0.muse.connector.connectorRequestUrl
import io.zer0.muse.connector.validConnectorEndpoint
import io.zer0.muse.connector.validConnectorDocumentId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * v2.0: 连接器工具注册器 — 把已授权的 OAuth 连接器暴露为 LLM 工具。
 *
 *  - [TOOL_LIST_CONNECTORS] 列出已配置连接器及授权状态;
 *  - [TOOL_CALL_CONNECTOR] 以连接器凭据调用外部服务 HTTP API(HIGH,走审批):
 *    access_token 自动附带,过期时经 [OAuthManager.refreshTokenIfNeeded] 自动刷新。
 *
 * 凭据仅发送到配置绑定的 HTTPS 源。旧配置绑定 token 端点的源。
 */
class ConnectorToolsRegistrar(
    private val toolRegistry: ToolRegistry,
    private val connectorStore: ConnectorStore,
) {
    init {
        registerAll()
    }

    fun registerAll() {
        toolRegistry.registerOutcomeWithContext(
            ToolRegistry.ToolDef(
                name = TOOL_LIST_CONNECTORS,
                description = "列出已配置的连接器及本会话获准读取的文件和文档。调用前获取 connector_id 和允许的 URL。",
                parameters = emptyMap(),
                required = emptySet(),
                category = "built-in",
                riskLevel = ToolRiskLevel.SAFE,
            ),
        ) { _, execution ->
            listConnectors(execution)
        }

        toolRegistry.registerOutcomeWithContext(
            ToolRegistry.ToolDef(
                name = TOOL_CALL_CONNECTOR,
                description = "读取获准文件，或以 OAuth 调用外部 HTTPS API。先调用 connector_list 查询 id 和可访问范围。",
                parameters = mapOf(
                    "connector_id" to "连接器 id(见 connector_list)",
                    "url" to "授权 API 源下的完整 HTTPS URL。读取本机资料时省略。",
                    "method" to "HTTP 方法:GET(默认)/POST/PUT/PATCH/DELETE",
                    "body" to "请求体(JSON 文本,POST/PUT/PATCH 时使用)",
                ),
                required = setOf("connector_id"),
                category = "built-in",
                riskLevel = ToolRiskLevel.HIGH,
            ),
        ) { args, execution ->
            executeCall(args, execution)
        }
    }

    private suspend fun listConnectors(execution: ToolExecutionContext?): ToolOutcome {
        val configs = connectorStore.loadOrNull(retryCleanup = false) ?: return ToolOutcome.error("连接器配置读取失败。")
        val access = connectorStore.access
        val owner = access?.validOwner(execution)
        val lines = mutableListOf<String>()
        for (config in configs) {
            val origin = connectorApiOrigin(config.apiOrigin, config.tokenUrl)
            val status = OAuthManager.localReadback(config.credentialId) { connectorStore.isCurrent(config) }
            val authorized = status == io.zer0.muse.auth.OAuthReadback.PRESENT ||
                status == io.zer0.muse.auth.OAuthReadback.UNKNOWN_EXPIRY
            val grants = config.documentGrants
            if (grants == null) {
                lines += "${config.id} | ${config.name.ifBlank { "-" }} | " +
                    status.description + (origin?.let { " | API: $it" }.orEmpty())
            } else if (authorized && owner != null && origin != null) {
                for (grant in grants.filter { it.owner == owner && validConnectorDocumentId(it.documentId) }) {
                    val url = "${origin}open-apis/docx/v1/documents/${grant.documentId}"
                    lines += "${config.id} | ${config.name} | GET $url | GET $url/raw_content"
                }
            }
        }
        if (owner != null && access != null) {
            for (grant in access.snapshot().files.filter { it.owner == owner }) {
                lines += "${grant.id} | ${grant.name}"
            }
        }
        return ToolOutcome.ok(lines.joinToString("\n").ifEmpty { "此会话没有可用连接器。" })
    }

    private suspend fun executeCall(args: Map<String, String>, execution: ToolExecutionContext?): ToolOutcome {
        val connectorId = args["connector_id"]?.trim().orEmpty()
        val url = args["url"]?.trim().orEmpty()
        val method = args["method"]?.trim()?.uppercase().orEmpty().ifBlank { "GET" }
        val body = args["body"]
        if (connectorId.isBlank()) return ToolOutcome.error("缺少 connector_id")
        if (method !in ALLOWED_METHODS) return ToolOutcome.error("不支持的 HTTP 方法")

        val access = connectorStore.access
        if (connectorId.startsWith(ConnectorAccessStore.LOCAL_PREFIX) && access != null) {
            val owner = access.validOwner(execution)
            val outcome = if (method == "GET" && url.isEmpty() && body.isNullOrEmpty()) {
                access.readFile(connectorId, owner)
            } else {
                access.message(R.string.ui107_connectors_scope_denied) to ConnectorAuditStatus.DENIED
            }
            access.record(ConnectorAccessStore.LOCAL_AUDIT_ID, outcome.second, method, owner, localGrantId = connectorId)
            return when {
                outcome.second != ConnectorAuditStatus.SUCCESS -> ToolOutcome.error(outcome.first)
                access.isReadCurrent(connectorId, owner, execution) -> ToolOutcome.ok(outcome.first)
                else -> ToolOutcome.error(access.message(R.string.ui107_connectors_scope_denied))
            }
        }

        val configs = connectorStore.loadOrNull(retryCleanup = false) ?: return ToolOutcome.error("[未派发] 连接器配置读取失败。")
        val connector = configs.firstOrNull { it.id == connectorId } ?: return ToolOutcome.error("连接器不存在")
        val target = connectorRequestUrl(url, connectorApiOrigin(connector.apiOrigin, connector.tokenUrl))
        val grants = connector.documentGrants
        val owner = if (grants != null) access?.validOwner(execution) else null
        val document = if (grants != null && target != null) allowedConnectorDocument(grants, owner, target, method) else null
        val result = executeAuthorizedCall(connector, target, method, body, execution, owner, document)
        val status = connectorResponseAudit(result, grants != null)
        access?.record(connector.id, status, method, owner, documentId = document?.documentId)
        if (result.startsWith("HTTP ") &&
            ((grants != null && (owner == null || access?.validOwner(execution) != owner)) || !connectorStore.isCallCurrent(connector))
        ) {
            return if (method == "GET") {
                ToolOutcome.error(access?.message(R.string.ui107_connectors_scope_denied) ?: "[错误] 连接器授权已更改。")
            } else {
                ToolOutcome("[结果未知] 操作结果待核对，请先到原服务查看。", isError = true, resultUnconfirmed = true)
            }
        }
        return when (status) {
            ConnectorAuditStatus.SUCCESS -> ToolOutcome.ok(result)
            ConnectorAuditStatus.UNCONFIRMED -> ToolOutcome(result, isError = true, resultUnconfirmed = true)
            ConnectorAuditStatus.DENIED, ConnectorAuditStatus.FAILED -> ToolOutcome.error(result)
        }
    }

    private suspend fun executeAuthorizedCall(
        connector: ConnectorConfig,
        target: HttpUrl?,
        method: String,
        body: String?,
        execution: ToolExecutionContext?,
        owner: ConnectorOwner?,
        document: ConnectorDocumentGrant?,
    ): String {
        if (!validConnectorEndpoint(connector.tokenUrl)) return "拒绝: 连接器的 OAuth 端点必须使用 HTTPS"
        if (target == null) return "拒绝: 请求地址与连接器授权的 HTTPS API 源不一致"
        val scoped = connector.documentGrants != null
        val access = connectorStore.access
        val checkOwner: suspend () -> Boolean = { !scoped || (owner != null && access?.validOwner(execution) == owner) }
        val denied = access?.message(R.string.ui107_connectors_scope_denied) ?: "未授权访问该文档。"
        if (scoped && (document == null || !body.isNullOrEmpty())) {
            return "[未派发] $denied"
        }
        val oauthConfig = OAuthConfig(
            clientId = connector.clientId,
            clientSecret = connector.clientSecret.takeIf { it.isNotBlank() },
            authorizeUrl = connector.authorizeUrl,
            tokenUrl = connector.tokenUrl,
            redirectUri = "io.zer0.muse://oauth/callback",
            scope = connector.scope,
        )
        return OAuthManager.refreshTokenIfNeeded(connector.credentialId, oauthConfig).fold(
            onSuccess = { token ->
                if (!checkOwner()) "[未派发] $denied" else executeAuthorizedRequest(connector, target, method, body, token, checkOwner)
            },
            onFailure = { error ->
                if (error is CancellationException) throw error
                "[未派发] 连接器未授权或暂时无法刷新授权，请在设置中检查连接。"
            },
        )
    }

    private suspend fun executeAuthorizedRequest(
        connector: ConnectorConfig,
        target: HttpUrl,
        method: String,
        body: String?,
        token: String,
        checkOwner: suspend () -> Boolean,
    ): String {
        currentCoroutineContext().ensureActive()
        return try {
            val builder = Request.Builder()
                .url(target)
                .header("Authorization", "Bearer $token")
                .header("Accept", "application/json")
            when (method) {
                "GET" -> builder.get()
                "DELETE" -> builder.delete()
                else -> builder.method(method, (body ?: "").toRequestBody(JSON_MEDIA))
            }
            executeConnectorRequest(connectorStore, connector, HTTP.newCall(builder.build()), checkOwner)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            "[错误] 连接器请求失败，请检查连接。"
        }
    }

    companion object {
        /** 列出已配置连接器(只读)。 */
        const val TOOL_LIST_CONNECTORS = "connector_list"

        /** 以连接器凭据调用外部服务 API(审批后执行)。 */
        const val TOOL_CALL_CONNECTOR = "call_connector"

        private val ALLOWED_METHODS = setOf("GET", "POST", "PUT", "PATCH", "DELETE")

        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        private val HTTP: OkHttpClient by lazy {
            io.zer0.ai.core.ProxyProvider.applyTo(OkHttpClient.Builder())
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .callTimeout(45, TimeUnit.SECONDS)
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .build()
        }
    }
}

internal suspend fun executeConnectorRequest(
    store: ConnectorStore,
    connector: ConnectorConfig,
    call: Call,
    checkOwner: suspend () -> Boolean = { true },
): String {
    val receipt = CompletableDeferred<Result<String>>()
    val callback = object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            receipt.complete(Result.failure(e))
        }

        override fun onResponse(call: Call, response: Response) {
            receipt.complete(runCatching {
                response.use {
                    val body = if (connector.documentGrants == null) it.body else it.peekBody(MAX_DOCUMENT_RESPONSE_BYTES + 1)
                    if (connector.documentGrants != null && body.contentLength() > MAX_DOCUMENT_RESPONSE_BYTES) {
                        throw IOException("Connector document response exceeded the limit")
                    }
                    formatConnectorResponse(it.code, body.string())
                }
            })
        }
    }
    val authorizationChanged = "[未派发] 连接器授权已更改，请重新选择。"
    val unconfirmed = "[结果未知] 操作结果待核对，请先到原服务查看。"
    val readOnly = call.request().method == "GET"
    try {
        val started = resultOf { store.startCallIfCurrent(connector, call, callback, checkOwner) }
            .onError { _, error -> Logger.w("ConnectorCall", "Could not start request: ${error?.javaClass?.simpleName}") }
            .getOrNull() ?: return "[未派发] 无法核对连接器授权，请在设置中检查连接。"
        if (!started) return authorizationChanged
        val result = receipt.await()
        if (!checkOwner() || !store.isCallCurrent(connector)) {
            return if (readOnly) "[错误] 连接器授权已更改，已丢弃旧响应。" else unconfirmed
        }
        return result.getOrElse { error ->
            if (error is IOException && !readOnly) unconfirmed else throw error
        }
    } finally {
        if (!receipt.isCompleted && call.isExecuted()) call.cancel()
        store.releaseCall(connector, call)
    }
}

internal fun formatConnectorResponse(statusCode: Int, body: String): String = "HTTP $statusCode\n$body"

private const val MAX_DOCUMENT_RESPONSE_BYTES = 256L * 1024L

internal fun connectorResponseAudit(response: String, scoped: Boolean = false): ConnectorAuditStatus {
    if (response.startsWith("[结果未知]")) return ConnectorAuditStatus.UNCONFIRMED
    if (response.startsWith("[未派发]") || response.startsWith("拒绝:")) return ConnectorAuditStatus.DENIED
    val code = response.substringBefore('\n').removePrefix("HTTP ").toIntOrNull() ?: return ConnectorAuditStatus.FAILED
    if (code !in 200..299) return ConnectorAuditStatus.FAILED
    if (scoped) {
        val payload = resultOf { AppJson.parseToJsonElement(response.substringAfter('\n', "")) as? JsonObject }
            .onError { _, error -> Logger.w("ConnectorCall", "Invalid document result: ${error?.javaClass?.simpleName}") }
            .getOrNull()
        if ((payload?.get("code") as? JsonPrimitive)?.intOrNull != 0) return ConnectorAuditStatus.FAILED
    }
    return ConnectorAuditStatus.SUCCESS
}
