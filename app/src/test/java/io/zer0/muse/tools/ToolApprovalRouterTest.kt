package io.zer0.muse.tools

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolApprovalRouterTest {

    private fun scope(
        sessionId: String = "session-a",
        resourceVersion: String = "resource-1",
        permissionRevision: String = "permission-1",
    ) = ToolApprovalScope(
        assistantId = "assistant-a",
        sessionId = sessionId,
        argumentsHash = "arguments-1",
        resourceVersion = resourceVersion,
        deviceId = "device-a",
        permissionRevision = permissionRevision,
    )

    private class ScopedBridge(
        private val current: () -> Boolean,
        private val decision: ToolApprovalState,
    ) : ToolApprovalBridge {
        var scopedRequests = 0

        override suspend fun requestToolApproval(
            toolName: String,
            toolCallId: String,
            argsPreview: String,
            args: Map<String, Any?>,
        ): ToolApprovalState = ToolApprovalState.Denied("legacy path", source = DenySource.SYSTEM)

        override suspend fun requestToolApproval(
            toolName: String,
            toolCallId: String,
            argsPreview: String,
            args: Map<String, Any?>,
            scope: ToolApprovalScope,
        ): ToolApprovalState {
            scopedRequests++
            return decision
        }

        override suspend fun isToolApprovalScopeCurrent(
            toolName: String,
            toolCallId: String,
            scope: ToolApprovalScope,
        ): Boolean = current()
    }

    @Test
    fun `delegate replacement waits for an in-flight request`() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val first = object : ToolApprovalBridge {
            override suspend fun requestToolApproval(
                toolName: String,
                toolCallId: String,
                argsPreview: String,
                args: Map<String, Any?>,
            ): ToolApprovalState {
                entered.complete(Unit)
                release.await()
                return ToolApprovalState.Approved()
            }
        }
        val second = object : ToolApprovalBridge {
            override suspend fun requestToolApproval(
                toolName: String,
                toolCallId: String,
                argsPreview: String,
                args: Map<String, Any?>,
            ): ToolApprovalState = ToolApprovalState.Denied("wrong bridge", source = DenySource.SYSTEM)
        }
        val router = ToolApprovalRouter()
        router.delegate = first

        val pending = async { router.request("workspace_write", "call-1", "{}") }
        entered.await()
        router.delegate = second

        assertSame(first, router.delegate)
        release.complete(Unit)
        assertEquals(ToolApprovalState.Approved(), pending.await())
    }

    @Test
    fun `scoped approval is denied when permission changes after the decision`() = runTest {
        var checks = 0
        val bridge = ScopedBridge(
            current = { ++checks == 1 },
            decision = ToolApprovalState.Approved(),
        )
        val router = ToolApprovalRouter().also { it.delegate = bridge }

        val result = router.request(
            "workspace_write",
            "call-1",
            """{"path":"a.txt"}""",
            mapOf("path" to "a.txt"),
            scope(),
        )

        assertTrue(result is ToolApprovalState.Denied)
        assertEquals(DenySource.POLICY, (result as ToolApprovalState.Denied).source)
        assertEquals(1, bridge.scopedRequests)
        assertEquals(2, checks)
    }

    @Test
    fun `revoked scope is denied before an approval card is requested`() = runTest {
        val bridge = ScopedBridge(
            current = { false },
            decision = ToolApprovalState.Approved(),
        )
        val router = ToolApprovalRouter().also { it.delegate = bridge }

        val result = router.request(
            "workspace_write",
            "call-1",
            """{"path":"a.txt"}""",
            mapOf("path" to "a.txt"),
            scope(permissionRevision = "permission-2"),
        )

        assertTrue(result is ToolApprovalState.Denied)
        assertEquals(0, bridge.scopedRequests)
    }

    @Test
    fun `legacy bridge cannot approve a scoped request`() = runTest {
        var legacyRequests = 0
        val bridge = object : ToolApprovalBridge {
            override suspend fun requestToolApproval(
                toolName: String,
                toolCallId: String,
                argsPreview: String,
                args: Map<String, Any?>,
            ): ToolApprovalState {
                legacyRequests++
                return ToolApprovalState.Approved()
            }
        }
        val router = ToolApprovalRouter().also { it.delegate = bridge }

        val result = router.request(
            "workspace_write",
            "call-1",
            """{"path":"a.txt"}""",
            mapOf("path" to "a.txt"),
            scope(),
        )

        assertTrue(result is ToolApprovalState.Denied)
        assertEquals(0, legacyRequests)
    }

    @Test
    fun `request without a complete scope is denied`() = runTest {
        val router = ToolApprovalRouter()

        val incompleteScopes = listOf(
            scope(sessionId = ""),
            scope(resourceVersion = ""),
            scope(permissionRevision = ""),
        )

        incompleteScopes.forEach { incomplete ->
            val result = router.request(
                "workspace_write",
                "call-1",
                """{"path":"a.txt"}""",
                mapOf("path" to "a.txt"),
                incomplete,
            )
            assertTrue(result is ToolApprovalState.Denied)
        }
    }
}
