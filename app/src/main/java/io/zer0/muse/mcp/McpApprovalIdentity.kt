package io.zer0.muse.mcp

import java.security.MessageDigest

/**
 * MCP 服务审批身份：连接参数与认证配置的单向摘要。
 *
 * 只用于比较「当前服务还是不是批准时那个服务」；不含原始地址、命令或令牌。
 * 同名/同 id 的服务只要地址、命令、传输、认证或请求头/环境变量发生变化，摘要就不同。
 */
internal object McpApprovalIdentity {

    fun of(config: McpServerConfig): String {
        val digest = MessageDigest.getInstance("SHA-256")
        fun field(value: String) {
            val bytes = value.toByteArray(Charsets.UTF_8)
            digest.update(java.nio.ByteBuffer.allocate(Int.SIZE_BYTES).putInt(bytes.size).array())
            digest.update(bytes)
        }
        field("mulin-mcp-approval-v1")
        field(config.id)
        field(config.transportType.name)
        field(config.url.trim())
        field(config.command.trim())
        field(config.authToken)
        config.headers.toSortedMap().forEach { (key, value) ->
            field(key.lowercase())
            field(value)
        }
        config.environment.toSortedMap().forEach { (key, value) ->
            field(key)
            field(value)
        }
        val oauth = config.oauthConfig
        field(oauth.enabled.toString())
        field(oauth.clientId)
        field(oauth.redirectUri)
        field(oauth.authorizationEndpoint)
        field(oauth.tokenEndpoint)
        field(oauth.scopes)
        field(oauth.resource)
        if (oauth.issuer.isNotBlank()) {
            field(oauth.issuer)
            field(oauth.requireIssuer.toString())
        }
        field(config.feishuAuth.enabled.toString())
        field(config.feishuAuth.appId)
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun forRegistration(config: McpServerConfig, tool: McpTool, grant: String): String {
        val definition = io.zer0.common.AppJson.encodeToString(McpTool.serializer(), tool)
        val material = "${of(config)}:$grant:$definition".toByteArray(Charsets.UTF_8)
        return MessageDigest.getInstance("SHA-256").digest(material).joinToString("") { "%02x".format(it) }
    }

    fun forTool(toolName: String, servers: List<McpServerConfig>): String? {
        val server = servers.firstOrNull { McpToolName.belongsTo(toolName, it.id) } ?: return null
        return of(server)
    }
}
