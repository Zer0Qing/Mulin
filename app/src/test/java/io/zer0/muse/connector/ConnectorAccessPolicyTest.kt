package io.zer0.muse.connector

import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.tools.ConnectorToolsRegistrar
import io.zer0.muse.tools.DelegationOrigin
import io.zer0.muse.tools.ToolExecutionContext
import io.zer0.muse.tools.connectorResponseAudit
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectorAccessPolicyTest {
    private val owner = ConnectorOwner("space-a", "session-a", "assistant-a")
    private val origin = DelegationOrigin(DelegationOrigin.Surface.CHAT, owner.sessionId, owner.assistantId, "turn", "anchor", "run")
    private val execution = ToolExecutionContext("chat", owner.spaceId, owner.assistantId, owner.sessionId, delegationOrigin = origin)
    private val document = ConnectorDocumentGrant("grant", "testdoc123", owner)

    @Test
    fun documentReadRequiresExactOwnerMethodAndPath() {
        val target = "https://open.feishu.cn/open-apis/docx/v1/documents/testdoc123"
        fun allowed(url: String, caller: ConnectorOwner? = owner, method: String = "GET") =
            allowedConnectorDocument(listOf(document), caller, url.toHttpUrl(), method)
        assertEquals(document, allowed(target))
        assertEquals(document, allowed("$target/raw_content"))
        assertNull(allowed(target, owner.copy(spaceId = "space-b")))
        assertNull(allowed(target, owner.copy(sessionId = "session-b")))
        assertNull(allowed(target, owner.copy(assistantId = "assistant-b")))
        assertNull(allowed(target, null))
        assertNull(allowed(target, method = "POST"))
        assertNull(allowed("$target/raw_content?document_revision_id=42"))
        assertNull(allowed("$target/raw_content#fragment"))
        assertNull(allowed("$target/blocks"))
        assertNull(allowed(target.replace("testdoc123", "another123")))
        assertNull(allowed(target.replace("open.feishu.cn", "example.test")))
        assertNull(allowedConnectorDocument(emptyList(), owner, target.toHttpUrl(), "GET"))
    }

    @Test
    fun ownerMustBeCurrentLocalConversation() {
        assertEquals(owner, ConnectorOwner.fromExecution(execution))
        assertNull(ConnectorOwner.fromExecution(execution.copy(isSubagentContext = true)))
        assertNull(ConnectorOwner.fromExecution(execution.copy(delegationOrigin = origin.copy(surface = DelegationOrigin.Surface.GROUP))))
        assertNull(ConnectorOwner.fromExecution(execution.copy(delegationOrigin = origin.copy(sessionId = "other"))))
        val session = SessionEntity(owner.sessionId, "Fixture", 1L, 1L, assistantId = owner.assistantId)
        assertTrue(owner.matches(session))
        assertFalse(owner.matches(session.copy(deletedAt = 2L)))
        assertFalse(owner.matches(session.copy(externalA2aSession = true)))
        assertFalse(owner.matches(session.copy(assistantId = "assistant-b")))
        assertFalse(owner.copy(sessionCreatedAt = 2L).matches(session))
    }

    @Test
    fun auditUsesHttpAndProviderOutcomes() {
        assertEquals("call_connector", ConnectorToolsRegistrar.TOOL_CALL_CONNECTOR)
        assertEquals(ConnectorAuditStatus.SUCCESS, connectorResponseAudit("""HTTP 200
            |{"code":0,"data":{}}""".trimMargin(), scoped = true))
        assertEquals(ConnectorAuditStatus.FAILED, connectorResponseAudit("""HTTP 200
            |{"code":403}""".trimMargin(), scoped = true))
        assertEquals(ConnectorAuditStatus.SUCCESS, connectorResponseAudit("HTTP 204\n"))
        assertEquals(ConnectorAuditStatus.FAILED, connectorResponseAudit("HTTP 403\n"))
        assertEquals(ConnectorAuditStatus.DENIED, connectorResponseAudit("[未派发]"))
        assertEquals(ConnectorAuditStatus.UNCONFIRMED, connectorResponseAudit("[结果未知]"))
    }
}
