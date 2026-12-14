package io.zer0.muse.data.plugin

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicLong

class ToolPkgTerminalTest {
    @get:Rule val temp = TemporaryFolder()
    private val epoch = ToolPkgTerminalEpoch(1, PluginCapabilityGrant(allowed = true), null)

    @Test fun declarationReviewDoesNotConsentToAnyOfTheDedicatedCapabilities() {
        val ledger = PluginCapabilityGateway(temp.root.resolve("permissions.json"))
        val packageId = "toolpkg-terminal-fixture"
        val terminal = ToolPkgTerminal.CAPABILITY
        val bluetooth = ToolPkgBluetoothBridge.CAPABILITY
        val declared = listOf(terminal, bluetooth, ToolPkgMemoryPolicy.READ, ToolPkgMemoryPolicy.WRITE, "resource.read")
        ledger.approveDeclaration(packageId, declared)
        assertEquals(setOf("resource.read"), ledger.grantedCapabilities(packageId, declared))
        ledger.grant(packageId, terminal, true, declared)
        val approved = ledger.permissionView(packageId).grants[terminal]
        ledger.grant(packageId, bluetooth, true, declared)
        ledger.grant(packageId, bluetooth, false, declared)
        assertEquals(approved, ledger.permissionView(packageId).grants[terminal])
        assertEquals(setOf(terminal, "resource.read"), ledger.grantedCapabilities(packageId, declared))
    }
    private val owner = ToolPkgIdentity("fixture", "signature")

    @Test fun approvedCommandsReadWriteAndProcessRealWorkspaceFiles() = runBlocking {
        val fixture = Fixture()
        val id = fixture.open(this)
        assertEquals(id, fixture.open(this, approved = false))
        val write = fixture.start(this, id, "write notes zebra")
        assertEquals("start", fixture.next(id, write).string("type"))
        val volume = fixture.root.toFile().listFiles().orEmpty().single()
        assertTrue(!volume.resolve("notes").exists())
        assertEquals(0, fixture.finish(id, write).int("exitCode"))
        assertEquals("zebra\n", volume.resolve("notes").readText())
        assertEquals("notes", fixture.run(this, id, "ls").string("output"))
        assertEquals("zebra\n", fixture.run(this, id, "cat notes").string("output"))
        assertEquals("1 1 6", fixture.run(this, id, "wc notes").string("output"))
        assertEquals("zebra", fixture.run(this, id, "grep notes zebra").string("output"))
        assertEquals(1, fixture.run(this, id, "grep notes absent").int("exitCode"))
        assertEquals(1, fixture.run(this, id, "cat absent").int("exitCode"))
        assertTrue(fixture.call("close", id).bool("success"))
        fixture.cleanup()
        assertDenied(ToolPkgTerminalDenial.MISSING) { fixture.call("screen", id) }
    }

    @Test fun interactiveInputStreamsAndCommitsOnlyOnApprovedEndOfInput() = runBlocking {
        val fixture = Fixture()
        val id = fixture.open(this)
        val work = fixture.start(this, id, "collect log")
        assertEquals("start", fixture.next(id, work, call = "next-click").string("type"))
        assertEquals("waiting", fixture.next(id, work).string("type"))
        val lineOne = "z".repeat(230)
        val lineTwo = "a".repeat(230)
        fixture.confirm(this, "input", id, input = lineOne, control = "enter")
        fixture.confirm(this, "input", id, input = lineTwo)
        val first = fixture.next(id, work)
        val second = fixture.next(id, work)
        assertEquals(0, first.int("chunkIndex"))
        assertEquals(1, second.int("chunkIndex"))
        assertEquals("${lineOne}\n${lineTwo}\n", first.string("chunk").orEmpty() + second.string("chunk").orEmpty())
        assertEquals("input", fixture.call("status", id).string("state"))
        assertTrue(fixture.root.toFile().listFiles().orEmpty().single().listFiles().orEmpty().isEmpty())
        fixture.confirm(this, "input", id, input = "d", control = "ctrl")
        assertEquals(0, fixture.finish(id, work).int("exitCode"))
        assertEquals("${lineTwo}\n${lineOne}\n", fixture.run(this, id, "sort log").string("output"))
        fixture.terminal.stop(id)
        fixture.cleanup()
    }

    @Test fun deadlinesAndCancellationLeaveTheSessionAvailable() = runBlocking {
        val fixture = Fixture()
        val id = fixture.open(this)
        val expired = fixture.start(this, id, "collect expired", timeout = 10)
        fixture.now.addAndGet(10)
        val timeout = fixture.finish(id, expired)
        assertTrue(timeout.bool("timedOut"))
        assertTrue(timeout.bool("sessionAlive"))
        assertEquals(124, timeout.int("exitCode"))
        val interrupted = fixture.start(this, id, "collect stopped")
        fixture.confirm(this, "input", id, input = "synthetic")
        fixture.confirm(this, "input", id, input = "c", control = "ctrl")
        assertEquals(130, fixture.finish(id, interrupted).int("exitCode"))
        val pending = fixture.start(this, id, "write nofile ignored")
        fixture.terminal.endInvocation("click")
        assertEquals(130, fixture.finish(id, pending).int("exitCode"))
        assertEquals("", fixture.run(this, id, "ls").string("output"))
        fixture.terminal.setResumed(false)
        fixture.cleanup()
    }

    @Test fun originActionAndApprovalRemainBoundToTheCurrentForegroundPage() = runBlocking {
        val fixture = Fixture()
        val id = fixture.open(this)
        val other = Fixture()
        assertDenied(ToolPkgTerminalDenial.MISSING) { other.call("screen", id) }
        assertDenied(ToolPkgTerminalDenial.FOREGROUND) { other.call("screen", id, origin = fixture.source) }
        assertDenied(ToolPkgTerminalDenial.UNSUPPORTED) { fixture.call("hiddenExec", id) }
        assertDenied(ToolPkgTerminalDenial.UNSUPPORTED) { fixture.call("start", id, command = "fixture-unknown") }
        assertDenied(ToolPkgTerminalDenial.INVALID) { fixture.call("start", id, command = "cat nested/name") }
        assertDenied(ToolPkgTerminalDenial.NOT_READY) { fixture.call("input", id, input = "ignored") }
        val refused = async(start = CoroutineStart.UNDISPATCHED) {
            assertDenied(ToolPkgTerminalDenial.CANCELLED) { fixture.call("start", id, command = "write refused data") }
        }
        fixture.terminal.answer(requireNotNull(fixture.terminal.request.value), accepted = false)
        refused.await()
        assertEquals("", fixture.run(this, id, "ls").string("output"))
        val work = fixture.start(this, id, "write held data")
        assertDenied(ToolPkgTerminalDenial.MISSING) { fixture.next(id, work, call = "other-click") }
        fixture.terminal.cancelJob(id)
        val abandoned = async(start = CoroutineStart.UNDISPATCHED) { fixture.call("start", id, command = "write stale data") }
        val stale = requireNotNull(fixture.terminal.request.value)
        abandoned.cancelAndJoin()
        fixture.terminal.answer(stale, accepted = true)
        assertNull(fixture.terminal.request.value)
        val request = async(start = CoroutineStart.UNDISPATCHED) {
            assertDenied(ToolPkgTerminalDenial.CHANGED) { fixture.call("start", id, command = "write revoked data") }
        }
        fixture.terminal.invalidate(epoch.copy(terminal = PluginCapabilityGrant(allowed = false)), enabled = true)
        request.await()
        fixture.cleanup()
        assertTrue(fixture.terminal.sessions.value.isEmpty())
    }

    @Test fun authorizationIsRecheckedBeforeWorkAndMissingStorageReturnsNotReady() = runBlocking {
        val fixture = Fixture()
        val id = fixture.open(this)
        val job = fixture.start(this, id, "write revoked data")
        assertEquals("start", fixture.next(id, job).string("type"))
        assertDenied(ToolPkgTerminalDenial.PERMISSION) {
            fixture.call("next", id, jobId = job, live = { ToolPkgTerminal.deny(ToolPkgTerminalDenial.PERMISSION) })
        }
        assertEquals("", fixture.run(this, id, "ls").string("output"))
        fixture.terminal.stop(id)
        fixture.cleanup()

        val unavailable = Fixture(temp.root.toPath().resolve("absent-workspace"))
        val request = async(start = CoroutineStart.UNDISPATCHED) {
            assertDenied(ToolPkgTerminalDenial.NOT_READY) { unavailable.call("create") }
        }
        unavailable.terminal.answer(requireNotNull(unavailable.terminal.request.value), accepted = true)
        request.await()
        assertTrue(unavailable.terminal.sessions.value.isEmpty())
    }

    private inner class Fixture(val root: Path = temp.newFolder().toPath()) {
        val now = AtomicLong()
        val terminal = ToolPkgTerminal(owner, now::get) { ToolPkgTerminalWorkspace(root) }
        val source = terminal.run {
            setResumed(true)
            requireNotNull(origin())
        }

        suspend fun open(scope: CoroutineScope, approved: Boolean = true): String {
            val reply = if (approved) confirm(scope, "create") else call("create")
            return requireNotNull(reply.string("sessionId"))
        }

        suspend fun start(scope: CoroutineScope, id: String, command: String, timeout: Long? = null): String =
            requireNotNull(confirm(scope, "start", id, command, timeout = timeout).string("jobId"))

        suspend fun run(scope: CoroutineScope, id: String, command: String) = finish(id, start(scope, id, command))

        suspend fun finish(id: String, job: String): JsonObject = withTimeout(2_000) {
            var packet = next(id, job)
            while (packet.string("type") != "done") packet = next(id, job)
            packet.getValue("value").jsonObject
        }

        suspend fun next(id: String, job: String, call: String = "click") = call("next", id, jobId = job, call = call)

        suspend fun confirm(
            scope: CoroutineScope,
            op: String,
            id: String? = null,
            command: String? = null,
            input: String? = null,
            control: String? = null,
            timeout: Long? = null,
        ): JsonObject {
            val result = scope.async(start = CoroutineStart.UNDISPATCHED) {
                call(op, id, command, input = input, control = control, timeout = timeout)
            }
            terminal.answer(withTimeout(2_000) { terminal.request.filterNotNull().first() }, accepted = true)
            return result.await()
        }

        suspend fun call(
            op: String,
            id: String? = null,
            command: String? = null,
            jobId: String? = null,
            input: String? = null,
            control: String? = null,
            origin: ToolPkgTerminalOrigin = source,
            call: String = "click",
            timeout: Long? = null,
            live: () -> Unit = {},
        ): JsonObject {
            val value = terminal.handle(
                origin,
                epoch,
                buildJsonObject {
                    put("op", op)
                    put("interactive", true)
                    id?.let { put("sessionId", it) }
                    command?.let { put("command", it) }
                    jobId?.let { put("jobId", it) }
                    input?.let { put("input", it) }
                    control?.let { put("control", it) }
                    timeout?.let { put("timeoutMs", it) }
                },
                call,
                live,
            ) {}
            return value as? JsonObject ?: buildJsonObject { put("inputReceipt", value) }
        }

        suspend fun cleanup() = withTimeout(2_000) {
            while (Files.list(root).use { it.findAny().isPresent }) delay(10)
        }
    }

    private suspend fun assertDenied(reason: ToolPkgTerminalDenial, block: suspend () -> Unit) {
        val rejected = runCatching { block() }.exceptionOrNull()
        assertEquals(reason, (rejected as? ToolPkgTerminalRejected)?.reason)
    }
}
