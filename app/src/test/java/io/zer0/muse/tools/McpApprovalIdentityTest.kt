package io.zer0.muse.tools

import io.zer0.muse.mcp.McpToolName
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class McpApprovalIdentityTest {

    private val mcpName = "mcp_fixture__shared"

    private fun withIdentity(identity: String?, block: () -> Unit) {
        val previous = ToolIdentityBinding.mcpIdentityResolver
        ToolIdentityBinding.mcpIdentityResolver = { identity }
        try {
            block()
        } finally {
            ToolIdentityBinding.mcpIdentityResolver = previous
        }
    }

    @Test
    fun `non-mcp policy is not identity bound`() {
        val raw = updateToolPolicy(null, "calculator", ToolApprovalPolicy.ALWAYS_ALLOW)
        withIdentity("identity-a") {
            assertEquals(ToolApprovalPolicy.ALWAYS_ALLOW, readToolPolicies(raw)["calculator"])
        }
        assertTrue(!raw.contains("mcpApprovalBindings"))
    }

    @Test
    fun `mcp approval is invalidated when service identity changes`() {
        val saved = withIdentityReturning("identity-a") {
            updateToolPolicy(null, mcpName, ToolApprovalPolicy.ALWAYS_ALLOW)
        }
        withIdentity("identity-a") {
            assertEquals(ToolApprovalPolicy.ALWAYS_ALLOW, readToolPolicies(saved)[mcpName])
        }
        withIdentity("identity-b") {
            assertNull("服务身份变化后必须重新批准", readToolPolicies(saved)[mcpName])
        }
        val reapproved = withIdentityReturning("identity-b") {
            updateToolPolicy(saved, mcpName, ToolApprovalPolicy.ALWAYS_ALLOW)
        }
        withIdentity("identity-b") {
            assertEquals(ToolApprovalPolicy.ALWAYS_ALLOW, readToolPolicies(reapproved)[mcpName])
        }
    }

    @Test
    fun `mcp approval written without current identity is never honored`() {
        val raw = updateToolPolicy(null, mcpName, ToolApprovalPolicy.ALWAYS_ALLOW)
        withIdentity(null) {
            assertNull(readToolPolicies(raw)[mcpName])
        }
        withIdentity("identity-a") {
            assertNull("未绑定身份的 MCP 审批不能复用", readToolPolicies(raw)[mcpName])
        }
    }

    @Test
    fun `legacy unbound allow is not honored and returns to approval`() {
        val legacy = """{"policies":{"$mcpName":"ALWAYS_ALLOW"}}"""
        withIdentity("identity-a") {
            val policy = readToolPolicies(legacy)[mcpName]
            assertNull("旧版本无身份绑定的放行不能在重连后继续生效", policy)
            assertEquals(
                ToolApprovalState.Pending,
                ToolPermissionResolver.resolve(
                    toolName = mcpName,
                    risk = ToolRiskLevel.NORMAL,
                    mode = SessionPermissionMode.ASK,
                    perToolPolicy = policy,
                ),
            )
        }
        withIdentity(null) {
            assertNull("身份未知时同样回到未配置", readToolPolicies(legacy)[mcpName])
        }
    }

    @Test
    fun `legacy unbound deny is preserved across unknown and changed identity`() {
        val legacy = """{"policies":{"$mcpName":"ALWAYS_DENY"}}"""
        for (identity in listOf(null, "identity-a", "identity-b")) {
            withIdentity(identity) {
                val policy = readToolPolicies(legacy)[mcpName]
                assertEquals("拒绝必须保留", ToolApprovalPolicy.ALWAYS_DENY, policy)
                assertTrue(
                    ToolPermissionResolver.resolve(
                        toolName = mcpName,
                        risk = ToolRiskLevel.NORMAL,
                        mode = SessionPermissionMode.ASK,
                        perToolPolicy = policy,
                    ) is ToolApprovalState.Denied,
                )
            }
        }
        val boundDeny = withIdentityReturning("identity-a") {
            updateToolPolicy(null, mcpName, ToolApprovalPolicy.ALWAYS_DENY)
        }
        withIdentity("identity-b") {
            assertEquals(
                "服务身份变化不解除显式拒绝",
                ToolApprovalPolicy.ALWAYS_DENY,
                readToolPolicies(boundDeny)[mcpName],
            )
        }
    }

    @Test
    fun `changed or unknown identity allow returns to approval`() {
        val saved = withIdentityReturning("identity-a") {
            updateToolPolicy(null, mcpName, ToolApprovalPolicy.ALWAYS_ALLOW)
        }
        for (identity in listOf("identity-b", null)) {
            withIdentity(identity) {
                val policy = readToolPolicies(saved)[mcpName]
                assertNull(policy)
                assertEquals(
                    ToolApprovalState.Pending,
                    ToolPermissionResolver.resolve(
                        toolName = mcpName,
                        risk = ToolRiskLevel.NORMAL,
                        mode = SessionPermissionMode.ASK,
                        perToolPolicy = policy,
                    ),
                )
            }
        }
    }

    @Test
    fun `revoking server grants removes approvals but preserves explicit deny`() {
        val serverId = "fixture"
        val allowName = McpToolName.registeredName(serverId, "write")
        val askName = McpToolName.registeredName(serverId, "ask")
        val denyName = McpToolName.registeredName(serverId, "deny")
        val otherName = McpToolName.registeredName("other", "read")
        var raw = withIdentityReturning("identity-a") {
            updateToolPolicy(null, allowName, ToolApprovalPolicy.ALWAYS_ALLOW)
        }
        raw = withIdentityReturning("identity-a") {
            updateToolPolicy(raw, askName, ToolApprovalPolicy.ASK_EVERY_TIME)
        }
        raw = withIdentityReturning("identity-a") {
            updateToolPolicy(raw, denyName, ToolApprovalPolicy.ALWAYS_DENY)
        }
        raw = withIdentityReturning("identity-a") {
            updateToolPolicy(raw, otherName, ToolApprovalPolicy.ALWAYS_ALLOW)
        }

        val revoked = revokeMcpPolicies(raw, listOf(serverId))
        withResolver(
            resolver = { name ->
                when {
                    McpToolName.belongsTo(name, serverId) -> "identity-b"
                    McpToolName.belongsTo(name, "other") -> "identity-a"
                    else -> null
                }
            },
        ) {
            val policies = readToolPolicies(revoked)
            assertNull(policies[allowName])
            assertNull(policies[askName])
            assertEquals(ToolApprovalPolicy.ALWAYS_DENY, policies[denyName])
            assertEquals(ToolApprovalPolicy.ALWAYS_ALLOW, policies[otherName])
        }
        assertTrue(!revoked.contains(allowName) && !revoked.contains(askName))
        assertTrue(revoked.contains(denyName))
    }

    @Test
    fun `revoked server allow does not revive when identity returns`() {
        val serverId = "fixture"
        val allowName = McpToolName.registeredName(serverId, "shared")
        val saved = withIdentityReturning("identity-a") {
            updateToolPolicy(null, allowName, ToolApprovalPolicy.ALWAYS_ALLOW)
        }
        val revoked = revokeMcpPolicies(saved, listOf(serverId))
        withIdentity("identity-a") {
            assertNull("作废后即使配置改回也不复用旧授权", readToolPolicies(revoked)[allowName])
        }
    }

    @Test
    fun `clearing mcp policy also clears its identity binding`() {
        val saved = withIdentityReturning("identity-a") {
            updateToolPolicy(null, mcpName, ToolApprovalPolicy.ALWAYS_ALLOW)
        }
        val cleared = withIdentityReturning("identity-a") {
            updateToolPolicy(saved, mcpName, null)
        }
        assertTrue(!cleared.contains("mcpApprovalBindings"))
        withIdentity("identity-a") {
            assertNull(readToolPolicies(cleared)[mcpName])
        }
    }

    @Test
    fun `mcp approval scope tracks current service identity`() = runBlocking {
        val versionA = withIdentityReturning("identity-a") {
            runBlocking {
                ToolApprovalScopeFactory.resourceVersion("session", mcpName, emptyMap()) { error("unused") }
            }
        }
        val sameA = withIdentityReturning("identity-a") {
            runBlocking {
                ToolApprovalScopeFactory.resourceVersion("session", mcpName, emptyMap()) { error("unused") }
            }
        }
        val versionB = withIdentityReturning("identity-b") {
            runBlocking {
                ToolApprovalScopeFactory.resourceVersion("session", mcpName, emptyMap()) { error("unused") }
            }
        }
        val unavailable = withIdentityReturning(null) {
            runBlocking {
                ToolApprovalScopeFactory.resourceVersion("session", mcpName, emptyMap()) { error("unused") }
            }
        }
        assertEquals(versionA, sameA)
        assertNotEquals(versionA, versionB)
        assertNotEquals(versionA, unavailable)
        assertTrue(versionA != null && unavailable != null)
    }

    private fun <T> withIdentityReturning(identity: String?, block: () -> T): T {
        val previous = ToolIdentityBinding.mcpIdentityResolver
        ToolIdentityBinding.mcpIdentityResolver = { identity }
        return try {
            block()
        } finally {
            ToolIdentityBinding.mcpIdentityResolver = previous
        }
    }

    private fun <T> withResolver(resolver: (String) -> String?, block: () -> T): T {
        val previous = ToolIdentityBinding.mcpIdentityResolver
        ToolIdentityBinding.mcpIdentityResolver = resolver
        return try {
            block()
        } finally {
            ToolIdentityBinding.mcpIdentityResolver = previous
        }
    }
}
