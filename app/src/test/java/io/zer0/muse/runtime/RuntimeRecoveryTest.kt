package io.zer0.muse.runtime

import io.zer0.common.AppJson
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RuntimeRecoveryTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `backoff grows exponentially and stays capped`() {
        assertEquals(0L, RuntimeRecoveryPolicy.backoffMs(0))
        assertEquals(30_000L, RuntimeRecoveryPolicy.backoffMs(1))
        assertEquals(60_000L, RuntimeRecoveryPolicy.backoffMs(2))
        assertEquals(120_000L, RuntimeRecoveryPolicy.backoffMs(3))
        assertEquals(RuntimeRecoveryPolicy.MAX_BACKOFF_MS, RuntimeRecoveryPolicy.backoffMs(20))
        assertFalse(RuntimeRecoveryPolicy.shouldEnterSafeMode(2))
        assertTrue(RuntimeRecoveryPolicy.shouldEnterSafeMode(3))
    }

    @Test
    fun `startup failures are classified by stage and issue`() {
        assertEquals(
            StartupFailureKind.RUNTIME_NOT_INSTALLED,
            RuntimeRecoveryPolicy.classify(StartupStage.MCP, issue = "RUNTIME_REQUIRED"),
        )
        assertEquals(
            StartupFailureKind.TIMEOUT,
            RuntimeRecoveryPolicy.classify(StartupStage.MCP, issue = "TIMED_OUT"),
        )
        assertEquals(
            StartupFailureKind.STORAGE_FULL,
            RuntimeRecoveryPolicy.classify(StartupStage.RUNTIME, detail = "No space left on device"),
        )
        assertEquals(
            StartupFailureKind.WORKSPACE_PERMISSION,
            RuntimeRecoveryPolicy.classify(StartupStage.OTHER, detail = "EACCES 授权已失效"),
        )
        assertEquals(
            StartupFailureKind.CONNECTION_LOST,
            RuntimeRecoveryPolicy.classify(StartupStage.MCP, issue = "DnsFailed"),
        )
        assertEquals(
            StartupFailureKind.EXTENSION_PLUGIN_FAILED,
            RuntimeRecoveryPolicy.classify(StartupStage.PLUGIN, detail = "plugin-1"),
        )
        assertEquals(
            StartupFailureKind.EXTENSION_MCP_FAILED,
            RuntimeRecoveryPolicy.classify(StartupStage.MCP, issue = "HANDSHAKE_FAILED"),
        )
        assertEquals(
            StartupFailureKind.RUNTIME_BROKEN,
            RuntimeRecoveryPolicy.classify(StartupStage.RUNTIME, detail = "运行环境损坏"),
        )
        assertEquals(
            StartupFailureKind.UNKNOWN,
            RuntimeRecoveryPolicy.classify(StartupStage.OTHER),
        )
    }

    @Test
    fun `failure detail is flattened clipped and strips url query`() {
        val detail = RuntimeRecoveryPolicy.sanitizeDetail(
            "连接失败 https://example.invalid/mcp?token=secret-value&x=1\n第二行",
        )
        assertFalse(detail.contains("token=secret-value"))
        assertFalse(detail.contains("\n"))
        assertTrue(detail.startsWith("连接失败 [url]"))
        assertEquals(160, RuntimeRecoveryPolicy.sanitizeDetail("x".repeat(500)).length)
        assertEquals("", RuntimeRecoveryPolicy.sanitizeDetail("  \n "))
        // 路径与令牌同样不应进入状态/日志。
        val pathDetail = RuntimeRecoveryPolicy.sanitizeDetail("打开 /data/user/0/io.zer0.muse/files/secret.txt 失败 token=abc123")
        assertFalse(pathDetail.contains("/data/user"))
        assertFalse(pathDetail.contains("abc123"))
        assertTrue(pathDetail.contains("[path]"))
        assertTrue(pathDetail.contains("token=[redacted]"))
        // 身份摘要：只存哈希，不存原始地址/命令。
        val a = McpIdentity.fingerprint("STREAMABLE_HTTP", "https://example.invalid/mcp/", "")
        val b = McpIdentity.fingerprint("STREAMABLE_HTTP", "https://example.invalid/mcp", "")
        assertEquals(64, a.length)
        assertEquals(a, b)
        assertTrue(a != McpIdentity.fingerprint("STREAMABLE_HTTP", "https://other.invalid/mcp", ""))
        assertEquals("", McpIdentity.fingerprint("STDIO", "", ""))
        assertFalse(a.contains("example"))
        assertTrue(RuntimeRecoveryPolicy.pluginIdentityConfirmed("1.0", "h", "1.0", "h"))
        assertFalse(RuntimeRecoveryPolicy.pluginIdentityConfirmed("1.0", "h", "1.1", "h"))
        assertFalse(RuntimeRecoveryPolicy.pluginIdentityConfirmed("1.0", "", "1.0", ""))
        assertTrue(RuntimeRecoveryPolicy.mcpIdentityConfirmed("SSE", "id", "SSE", "id"))
        assertFalse(RuntimeRecoveryPolicy.mcpIdentityConfirmed("SSE", "id", "STDIO", "id"))
        assertFalse(RuntimeRecoveryPolicy.mcpIdentityConfirmed("SSE", "", "SSE", ""))
    }

    @Test
    fun `peak rss reader parses vmhwm and reports unknown when missing`() {
        val folder = temporaryFolder.newFolder("proc-status")
        val status = File(folder, "status").apply {
            writeText("Name:\tmuse\nVmPeak:\t  900000 kB\nVmHWM:\t  123456 kB\nVmRSS:\t   80000 kB\n")
        }
        assertEquals(123456L, RuntimeRecovery.readPeakRssKb(status))
        status.writeText("Name:\tmuse\n")
        assertNull(RuntimeRecovery.readPeakRssKb(status))
        assertNull(RuntimeRecovery.readPeakRssKb(File(folder, "absent")))
    }

    @Test
    fun `store persists state atomically and recovers from corrupt file`() {
        val folder = temporaryFolder.newFolder("recovery-store")
        val store = RuntimeRecoveryStore(folder)
        assertEquals(RuntimeRecoveryState(), store.load())

        store.update { state ->
            state.copy(
                consecutiveFailures = 2,
                nextAutoRetryAtMs = 1234L,
                lastFailure = StartupFailureRecord(
                    stage = StartupStage.MCP,
                    kind = StartupFailureKind.CONNECTION_LOST,
                    detail = "server-a / DnsFailed",
                    atMs = 777L,
                ),
                safeMode = SafeModeRecord(active = false),
            )
        }
        val reloaded = RuntimeRecoveryStore(folder).load()
        assertEquals(2, reloaded.consecutiveFailures)
        assertEquals(1234L, reloaded.nextAutoRetryAtMs)
        assertEquals("server-a / DnsFailed", reloaded.lastFailure?.detail)

        File(folder, RuntimeRecoveryStore.STATE_FILE).writeText("{not-json")
        val recovered = RuntimeRecoveryStore(folder).load()
        assertEquals(RuntimeRecoveryState(), recovered)
    }

    @Test
    fun `last known good manifest stores only non secret fingerprints`() {
        val state = RuntimeRecoveryState(
            lastGood = LastKnownGoodManifest(
                recordedAtMs = 100L,
                runtimeRevision = "r2",
                runtimeReady = true,
                plugins = listOf(PluginFingerprint("p1", "1.0.0", "abc123", "tool", enabled = true)),
                mcpServers = listOf(McpFingerprint("m1", "Server One", "STREAMABLE_HTTP", enabled = true)),
            ),
        )
        val encoded = AppJson.encodeToString(state)
        assertTrue(encoded.contains("p1"))
        assertTrue(encoded.contains("abc123"))
        assertTrue(encoded.contains("Server One"))
        listOf("token", "headers", "authToken", "environment", "example.invalid", "command=").forEach { marker ->
            assertFalse("清单不应包含 $marker", encoded.contains(marker, ignoreCase = true))
        }
        val decoded = AppJson.decodeFromString<RuntimeRecoveryState>(encoded)
        assertEquals(state.lastGood, decoded.lastGood)
    }

    @Test
    fun `config diff previews isolation changes and additions without a baseline`() {
        val current = LastKnownGoodManifest(
            runtimeRevision = "r2",
            runtimeReady = true,
            plugins = listOf(
                PluginFingerprint("p1", "2.0.0", "new-hash", "tool", enabled = true),
                PluginFingerprint("p2", "1.0.0", "hash-2", "tool", enabled = true),
                PluginFingerprint("p3", "1.0.0", "hash-3", "tool", enabled = false),
            ),
            mcpServers = listOf(
                McpFingerprint("m1", "One", "SSE", enabled = true),
                McpFingerprint("m2", "Two", "STDIO", enabled = false),
            ),
        )
        val noBaseline = RuntimeRecoveryDiff.compute(null, current)
        assertFalse(noBaseline.hasBaseline)
        assertEquals(listOf("p1", "p2"), noBaseline.wouldIsolatePlugins)
        assertEquals(listOf("m1"), noBaseline.wouldIsolateMcp)
        assertFalse(noBaseline.hasChanges)

        val lastGood = LastKnownGoodManifest(
            runtimeRevision = "r1",
            runtimeReady = true,
            plugins = listOf(
                PluginFingerprint("p1", "1.0.0", "old-hash", "tool", enabled = true),
                PluginFingerprint("gone", "1.0.0", "hash-gone", "tool", enabled = true),
            ),
            mcpServers = listOf(
                McpFingerprint("m1", "One", "STREAMABLE_HTTP", enabled = true),
                McpFingerprint("gone-mcp", "Gone", "SSE", enabled = true),
            ),
        )
        val diff = RuntimeRecoveryDiff.compute(lastGood, current)
        assertTrue(diff.hasBaseline)
        assertTrue(diff.hasChanges)
        assertEquals(listOf("gone@1.0.0"), diff.pluginMissingSinceLastGood)
        assertEquals(listOf("p2@1.0.0"), diff.pluginAddedSinceLastGood)
        assertEquals(listOf("p1@2.0.0"), diff.pluginChangedSinceLastGood)
        assertEquals(listOf("Gone"), diff.mcpMissingSinceLastGood)
        assertTrue(diff.mcpChangedSinceLastGood.contains("One"))
        assertFalse(diff.isEmpty)
    }

    @Test
    fun `diff is empty when current matches last known good`() {
        val manifest = LastKnownGoodManifest(
            runtimeRevision = "r2",
            runtimeReady = true,
            plugins = listOf(PluginFingerprint("p1", "1.0.0", "hash", "tool", enabled = true)),
            mcpServers = listOf(McpFingerprint("m1", "One", "SSE", enabled = true)),
        )
        val diff = RuntimeRecoveryDiff.compute(manifest, manifest)
        assertTrue(diff.hasBaseline)
        assertFalse(diff.hasChanges)
        assertEquals(listOf("p1"), diff.wouldIsolatePlugins)
        assertEquals(listOf("m1"), diff.wouldIsolateMcp)
        assertFalse(diff.isEmpty)
    }

    @Test
    fun `safe mode record keeps isolation lists and stays serializable`() {
        val record = SafeModeRecord(
            active = true,
            enteredAtMs = 42L,
            reason = "EXTENSION_MCP_FAILED: m1 / TIMED_OUT",
            trigger = RuntimeRecoveryPolicy.TRIGGER_AUTO,
            isolatedPluginIds = listOf("p1"),
            isolatedMcpIds = listOf("m1"),
        )
        val encoded = AppJson.encodeToString(record)
        val decoded = AppJson.decodeFromString<SafeModeRecord>(encoded)
        assertEquals(record, decoded)
        assertTrue(decoded.active)
        assertNull(RuntimeRecoveryState().lastFailure)
        assertNotNull(decoded.isolatedMcpIds)
    }
}
