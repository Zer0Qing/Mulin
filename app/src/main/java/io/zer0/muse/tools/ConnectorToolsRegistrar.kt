package io.zer0.muse.tools

import io.zer0.ai.core.OAuthConfig
import io.zer0.muse.auth.OAuthManager
import io.zer0.muse.connector.ConnectorStore
import io.zer0.muse.connector.connectorApiOrigin
import io.zer0.muse.connector.connectorRequestUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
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
import kotlin.coroutines.resumeWithException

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
        toolRegistry.register(
            ToolRegistry.ToolDef(
                name = TOOL_LIST_CONNECTORS,
                description = "列出已配置的 OAuth 连接器(外部服务授权)及其 id / 名称 / 是否已授权。" +
                    "调用外部服务前先用本工具获取 connector_id。",
                parameters = emptyMap(),
                required = emptySet(),
                category = "built-in",
                riskLevel = ToolRiskLevel.SAFE,
            ),
        ) {
            runBlocking {
                val connectors = connectorStore.load()
                if (connectors.isEmpty()) {
                    "尚未配置任何连接器。"
                } else {
                    val lines = mutableListOf<String>()
                    for (c in connectors) {
                        val authorized = OAuthManager.getStoredToken("connector_${c.id}") != null
                        lines += "${c.id} | ${c.name.ifBlank { "-" }} | " +
                            (if (authorized) "已授权" else "未授权") +
                            (connectorApiOrigin(c.apiOrigin, c.tokenUrl)?.let { " | API: $it" }.orEmpty())
                    }
                    lines.joinToString("\n")
                }
            }
        }

        toolRegistry.register(
            ToolRegistry.ToolDef(
                name = TOOL_CALL_CONNECTOR,
                description = "用已授权的连接器凭据调用外部服务 HTTP API(自动附带 Bearer token,过期自动刷新)。" +
                    "先用 connector_list 查询可用连接器 id;url 必须匹配列出的 HTTPS API 源。",
                parameters = mapOf(
                    "connector_id" to "连接器 id(见 connector_list)",
                    "url" to "授权 API 源下的完整 HTTPS 请求 URL",
                    "method" to "HTTP 方法:GET(默认)/POST/PUT/PATCH/DELETE",
                    "body" to "请求体(JSON 文本,POST/PUT/PATCH 时使用)",
                ),
                required = setOf("connector_id", "url"),
                category = "built-in",
                riskLevel = ToolRiskLevel.HIGH,
            ),
        ) { args ->
            runBlocking { executeCall(args) }
        }
    }

    private suspend fun executeCall(args: Map<String, String>): String {
        val connectorId = args["connector_id"]?.trim().orEmpty()
        val url = args["url"]?.trim().orEmpty()
        val method = args["method"]?.trim()?.uppercase().orEmpty().ifBlank { "GET" }
        val body = args["body"]
        return when {
            connectorId.isBlank() -> "缺少 connector_id"
            url.isBlank() -> "缺少 url"
            method !in ALLOWED_METHODS -> "不支持的方法: $method"
            else -> executeAuthorizedCall(connectorId, url, method, body)
        }
    }

    private suspend fun executeAuthorizedCall(connectorId: String, url: String, method: String, body: String?): String {
        val connector = connectorStore.load().firstOrNull { it.id == connectorId }
            ?: return "连接器不存在: $connectorId"
        if (connectorApiOrigin("", connector.tokenUrl) == null) return "拒绝: 连接器的 OAuth 端点必须使用 HTTPS"
        val approvedOrigin = connectorApiOrigin(connector.apiOrigin, connector.tokenUrl)
        val target = connectorRequestUrl(url, approvedOrigin)
            ?: return "拒绝: 请求地址与连接器授权的 HTTPS API 源不一致"
        val oauthConfig = OAuthConfig(
            clientId = connector.clientId,
            clientSecret = connector.clientSecret.takeIf { it.isNotBlank() },
            authorizeUrl = connector.authorizeUrl,
            tokenUrl = connector.tokenUrl,
            redirectUri = "io.zer0.muse://oauth/callback",
            scope = connector.scope,
        )
        return OAuthManager.refreshTokenIfNeeded("connector_${connector.id}", oauthConfig).fold(
            onSuccess = { token -> executeAuthorizedRequest(target, method, body, token) },
            onFailure = { e -> "连接器未授权或 token 刷新失败: ${e.message}(请先在 设置-连接器 完成授权)" },
        )
    }

    private suspend fun executeAuthorizedRequest(target: HttpUrl, method: String, body: String?, token: String): String {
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
            executeRequest(builder.build())
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            "请求失败: ${e.message}"
        }
    }

    private suspend fun executeRequest(request: Request): String = suspendCancellableCoroutine { continuation ->
        val call = HTTP.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    response.use { formatConnectorResponse(it.code, it.body.string()) }
                }
                continuation.resumeWith(result)
            }
        })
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

internal fun formatConnectorResponse(statusCode: Int, body: String): String = "HTTP $statusCode\n$body"
