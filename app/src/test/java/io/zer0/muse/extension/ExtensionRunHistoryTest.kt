package io.zer0.muse.extension

import android.app.Application
import io.zer0.muse.tools.ToolExecutionContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class ExtensionRunHistoryTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun keepsCompletedRunsAcrossReopenAndSeparatesSessionAndVersion() = runBlocking {
        val path = folder.root.resolve("plugin-history.json")
        val history = ExtensionRunHistory(path)
        val owner = ExtensionRunHistory.key("plugin")
        val first = ToolExecutionContext(scope = "assistant", spaceId = "private-space", assistantId = "a", sessionId = "private-session")
        val second = first.copy(sessionId = "other-session")
        assertNotEquals(ExtensionRunHistory.scopeKey(first), ExtensionRunHistory.scopeKey(second))
        assertNotEquals(ExtensionRunHistory.scopeKey(first), ExtensionRunHistory.scopeKey(first.copy(spaceId = "other-space")))
        assertNotEquals(ExtensionRunHistory.scopeKey(first), ExtensionRunHistory.scopeKey(first.copy(assistantId = "b")))

        val recording = history.start(owner, ExtensionOperation.PLUGIN_CALL, "v1", first)
        recording.step(ExtensionStage.ACCESS)
        recording.step(ExtensionStage.DISPATCH)
        recording.finish(ExtensionFailure.TIMEOUT)
        recording.finish()
        history.start(owner, ExtensionOperation.PLUGIN_CALL, "v2", second).finish()

        withTimeout(5_000) { history.state.first { it.runs.size == 2 && !it.unavailable } }
        val storedText = path.readText()
        assertFalse(storedText.contains("private-session") || storedText.contains("private-space"))
        val restored = withTimeout(5_000) { ExtensionRunHistory(path).state.first { !it.loading } }
        assertEquals(ExtensionFailure.TIMEOUT, restored.forScope(owner, "v1", ExtensionRunHistory.scopeKey(first)).single().failure)
        assertEquals(emptyList<ExtensionRun>(), restored.forScope(owner, "v1", ExtensionRunHistory.scopeKey(second)))
        assertEquals("v2", restored.forOwner(owner, "v2").single().version)
    }

    @Test
    fun restoresLegacyBackupOverTheBaseAndKeepsTheNextUpdateAcrossReopen() = runBlocking {
        val path = folder.root.resolve("legacy-history.json")
        val backup = folder.root.resolve("${path.name}.bak")
        val owner = ExtensionRunHistory.key("plugin")
        val original = ExtensionRunHistory(path)
        original.start(owner, ExtensionOperation.PLUGIN_CALL, "backed-up").finish()
        withTimeout(5_000) { original.state.first { it.runs.size == 1 && !it.unavailable } }
        val backedUp = path.readText()
        original.start(owner, ExtensionOperation.PLUGIN_CALL, "superseded").finish()
        withTimeout(5_000) { original.state.first { it.runs.size == 2 && !it.unavailable } }
        backup.writeText(backedUp)
        folder.root.resolve("${path.name}.new").writeText("incomplete update")

        val recovered = ExtensionRunHistory(path)
        val snapshot = withTimeout(5_000) { recovered.state.first { !it.loading } }
        assertFalse(snapshot.unavailable)
        assertEquals("backed-up", snapshot.runs.single().version)
        assertEquals(backedUp, path.readText())
        assertFalse(backup.exists())

        recovered.start(owner, ExtensionOperation.PLUGIN_CALL, "next").finish()
        withTimeout(5_000) { recovered.state.first { it.runs.size == 2 && !it.unavailable } }
        val reopened = withTimeout(5_000) { ExtensionRunHistory(path).state.first { !it.loading } }
        assertFalse(reopened.unavailable)
        assertEquals(setOf("backed-up", "next"), reopened.runs.map { it.version }.toSet())
    }

    @Test
    fun failedReplacementIsReportedAndThePendingHistoryCanBeSavedOnTheNextChange() = runBlocking {
        val path = folder.root.resolve("blocked-history.json")
        assertTrue(path.mkdir())
        val obstruction = path.resolve("keep.txt").also { it.writeText("still here") }
        val owner = ExtensionRunHistory.key("plugin")
        val history = ExtensionRunHistory(path)
        history.start(owner, ExtensionOperation.PLUGIN_CALL, "first").finish()

        val failed = withTimeout(5_000) { history.state.first { it.runs.size == 1 } }
        assertTrue(failed.unavailable)
        assertEquals("still here", obstruction.readText())
        assertTrue(obstruction.delete())
        assertTrue(path.delete())

        history.start(owner, ExtensionOperation.PLUGIN_CALL, "next").finish()
        withTimeout(5_000) { history.state.first { it.runs.size == 2 && !it.unavailable } }
        val reopened = withTimeout(5_000) { ExtensionRunHistory(path).state.first { !it.loading } }
        assertFalse(reopened.unavailable)
        assertEquals(setOf("first", "next"), reopened.runs.map { it.version }.toSet())
    }

    @Test
    fun successfulCheckClearsCurrentFaultAndForgettingInvalidatesOldCompletion() = runBlocking {
        val history = ExtensionRunHistory(folder.root.resolve("mcp-history.json"))
        val owner = ExtensionRunHistory.key("server")
        history.start(owner, ExtensionOperation.MCP_CALL).apply {
            step(ExtensionStage.RESPONSE)
            finish(ExtensionFailure.TIMEOUT)
        }
        val failed = withTimeout(5_000) { history.state.first { it.runs.size == 1 } }
        assertEquals(ExtensionFailure.TIMEOUT, failed.recentMcpIssue(owner))

        history.start(owner, ExtensionOperation.CONNECTION).finish()
        val checked = withTimeout(5_000) { history.state.first { it.runs.size == 2 } }
        assertNull(checked.recentMcpIssue(owner))

        val stale = history.start(owner, ExtensionOperation.MCP_CALL)
        history.forget(owner)
        stale.finish(ExtensionFailure.REMOTE_ERROR)
        history.start(owner, ExtensionOperation.CONNECTION).finish()
        val fresh = withTimeout(5_000) {
            history.state.first { it.runs.size == 1 && it.runs.single().operation == ExtensionOperation.CONNECTION }
        }
        assertEquals(1, fresh.forOwner(owner).size)
        assertNull(fresh.recentMcpIssue(owner))
    }
}
