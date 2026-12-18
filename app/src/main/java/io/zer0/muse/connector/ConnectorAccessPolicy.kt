package io.zer0.muse.connector

import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.tools.DelegationOrigin
import io.zer0.muse.tools.ToolExecutionContext
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl

@Serializable
data class ConnectorOwner(
    val spaceId: String,
    val sessionId: String,
    val assistantId: String,
    val sessionCreatedAt: Long? = null,
) {
    internal fun matches(session: SessionEntity?): Boolean =
        session != null && session.id == sessionId && session.assistantId == assistantId &&
            session.deletedAt == null && !session.archived && !session.externalA2aSession &&
            (sessionCreatedAt == null || session.createdAt == sessionCreatedAt)

    companion object {
        internal fun fromExecution(execution: ToolExecutionContext?): ConnectorOwner? {
            val origin = execution?.delegationOrigin ?: return null
            val sessionId = execution.sessionId?.takeIf(String::isNotBlank) ?: return null
            val assistantId = execution.assistantId?.ifBlank { "default" } ?: "default"
            if (execution.spaceId.isBlank() || execution.isSubagentContext || origin.surface != DelegationOrigin.Surface.CHAT ||
                origin.sessionId != sessionId || (origin.assistantId ?: "default") != assistantId
            ) return null
            return ConnectorOwner(execution.spaceId, sessionId, assistantId)
        }
    }
}

@Serializable
data class ConnectorDocumentGrant(
    val id: String,
    val documentId: String,
    val owner: ConnectorOwner,
)

internal fun isFeishuDocumentOrigin(origin: HttpUrl?): Boolean =
    origin != null && origin.isHttps && origin.port == 443 && origin.host in setOf("open.feishu.cn", "open.larksuite.com")

internal fun validConnectorDocumentId(id: String): Boolean = id.matches(Regex("[A-Za-z0-9]{8,128}"))

internal fun allowedConnectorDocument(
    grants: List<ConnectorDocumentGrant>,
    owner: ConnectorOwner?,
    target: HttpUrl,
    method: String,
): ConnectorDocumentGrant? {
    if (owner == null || method != "GET" || !isFeishuDocumentOrigin(target) ||
        target.encodedQuery != null || target.fragment != null
    ) return null
    val segments = target.encodedPathSegments
    if (segments.take(3) != listOf("open-apis", "docx", "v1") || segments.getOrNull(3) != "documents") return null
    if (segments.size != 5 && !(segments.size == 6 && segments[5] == "raw_content")) return null
    return grants.firstOrNull { it.owner == owner && it.documentId == segments[4] && validConnectorDocumentId(it.documentId) }
}
