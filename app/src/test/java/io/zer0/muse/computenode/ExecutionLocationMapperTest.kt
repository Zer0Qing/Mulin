package io.zer0.muse.computenode

import io.zer0.muse.data.computenode.ComputeNodeStatus
import io.zer0.muse.data.computenode.ExecutionInterruption
import io.zer0.muse.data.computenode.ExecutionPhase
import io.zer0.muse.data.computenode.ExecutionPlace
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExecutionLocationMapperTest {

    @Test
    fun persistedSelectionKeepsExactNodeAndBlankMeansPhone() {
        assertEquals(ExecutionPlace.Phone, ExecutionPlace.fromPersistedComputeNodeId("  "))
        assertEquals(
            ExecutionPlace.PairedComputer("node-build"),
            ExecutionPlace.fromPersistedComputeNodeId(" node-build "),
        )
    }

    @Test
    fun offlineComputerBlocksWithoutPhoneFallback() {
        val computer = ExecutionPlace.PairedComputer("node-offline")
        val nodes = listOf(node("node-offline", status = ComputeNodeStatus.OFFLINE))
        val catalog = catalog(nodes, mapOf("node-offline" to snapshot("node-offline", ComputeNodeStatus.OFFLINE)))

        val decision = ExecutionLocationMapper.preflight(computer, catalog)

        assertEquals(ExecutionStartDecision.Blocked(computer, ExecutionReadiness.OFFLINE), decision)
        assertNotEquals(ExecutionStartDecision.Allowed(ExecutionPlace.Phone), decision)
    }

    @Test
    fun authorizationUnknownAndBrowserOnlyHaveDistinctStates() {
        val pending = ExecutionPlace.PairedComputer("node-pending")
        val unknown = ExecutionPlace.PairedComputer("node-unknown")
        val browser = ExecutionPlace.PairedComputer("node-browser")
        val nodes = listOf(
            node("node-pending", token = ""),
            node("node-unknown", status = ComputeNodeStatus.ONLINE),
            node("node-browser"),
        )
        val snapshots = mapOf(
            "node-pending" to snapshot("node-pending", ComputeNodeStatus.ONLINE, readyHealth()),
            "node-browser" to snapshot(
                "node-browser",
                ComputeNodeStatus.ONLINE,
                NodeHealth(browserProfilesEnabled = true),
            ),
        )
        val catalog = catalog(nodes, snapshots)

        assertEquals(ExecutionReadiness.AUTHORIZATION_REQUIRED, ExecutionLocationMapper.resolve(pending, catalog).readiness)
        assertEquals(ExecutionReadiness.UNKNOWN, ExecutionLocationMapper.resolve(unknown, catalog).readiness)
        assertEquals(ExecutionReadiness.BROWSER_ONLY, ExecutionLocationMapper.resolve(browser, catalog).readiness)
    }

    @Test
    fun duplicateNamesKeepSeparateStableIdentities() {
        val first = ExecutionPlace.PairedComputer("node-alpha")
        val second = ExecutionPlace.PairedComputer("node-beta")
        val catalog = catalog(
            listOf(
                node("node-alpha", name = "Studio"),
                node("node-beta", name = "Studio"),
            ),
            readySnapshots("node-alpha", "node-beta"),
        )

        val firstView = ExecutionLocationMapper.resolve(first, catalog)
        val secondView = ExecutionLocationMapper.resolve(second, catalog)

        assertTrue(firstView.duplicateName)
        assertTrue(secondView.duplicateName)
        assertEquals("node-alpha", firstView.shortId)
        assertEquals("node-beta", secondView.shortId)
        assertNotEquals(first.stableKey, second.stableKey)
        assertEquals(ExecutionStartDecision.Allowed(second), ExecutionLocationMapper.preflight(second, catalog))
    }

    @Test
    fun missingPairedComputerRemainsBlocked() {
        val missing = ExecutionPlace.PairedComputer("node-missing")
        val catalog = catalog(emptyList())

        val decision = ExecutionLocationMapper.preflight(missing, catalog)

        assertEquals(ExecutionStartDecision.Blocked(missing, ExecutionReadiness.MISSING), decision)
        assertEquals(ExecutionReadiness.MISSING, ExecutionLocationMapper.resolve(missing, catalog).readiness)
    }

    @Test
    fun offlinePreflightDoesNotCreateAnAttempt() {
        val computer = ExecutionPlace.PairedComputer("node-offline")
        val offlineCatalog = catalog(
            listOf(node("node-offline", status = ComputeNodeStatus.OFFLINE)),
            mapOf("node-offline" to snapshot("node-offline", ComputeNodeStatus.OFFLINE)),
        )
        val state = ExecutionLocationState(selected = computer).start(computer, offlineCatalog)

        assertEquals(null, state.attempt)
    }

    @Test
    fun selectionChangeDuringAttemptOnlyAffectsNextTask() {
        val first = ExecutionPlace.PairedComputer("node-first")
        val second = ExecutionPlace.PairedComputer("node-second")
        val catalog = catalog(
            listOf(node("node-first"), node("node-second")),
            readySnapshots("node-first", "node-second"),
        )
        val running = ExecutionLocationState(selected = first).start(actual = first, catalog)

        val changed = running.choose(second)

        assertEquals(second, changed.selected)
        assertEquals(first, changed.attempt?.selected)
        assertEquals(first, changed.attempt?.actual)
        assertEquals(ExecutionPhase.RUNNING, changed.attempt?.phase)
        assertFalse(changed.attempt?.selectionDiffersFromActual == true)
    }

    @Test
    fun actualPlaceIsStoredSeparatelyFromSelection() {
        val selected = ExecutionPlace.PairedComputer("node-build")
        val catalog = catalog(listOf(node("node-build")), readySnapshots("node-build"))

        val attempt = ExecutionLocationState(selected = selected)
            .start(actual = ExecutionPlace.Phone, catalog = catalog)
            .attempt

        assertEquals(selected, attempt?.selected)
        assertEquals(ExecutionPlace.Phone, attempt?.actual)
        assertTrue(attempt?.selectionDiffersFromActual == true)
    }

    @Test
    fun reconnectKeepsTheSameComputerAndWaitsForReadiness() {
        val computer = ExecutionPlace.PairedComputer("node-build")
        val online = catalog(listOf(node("node-build")), readySnapshots("node-build"))
        val offline = catalog(
            listOf(node("node-build", status = ComputeNodeStatus.OFFLINE)),
            mapOf("node-build" to snapshot("node-build", ComputeNodeStatus.OFFLINE)),
        )
        val interrupted = ExecutionLocationState(selected = computer)
            .start(actual = computer, catalog = online)
            .interrupt(ExecutionInterruption.CONNECTION_LOST)

        val stillOffline = interrupted.reconnect(offline)
        val reconnected = interrupted.reconnect(online)

        assertEquals(ExecutionPhase.INTERRUPTED, stillOffline.attempt?.phase)
        assertEquals(computer, stillOffline.attempt?.actual)
        assertEquals(ExecutionPhase.RUNNING, reconnected.attempt?.phase)
        assertEquals(computer, reconnected.attempt?.selected)
        assertEquals(computer, reconnected.attempt?.actual)
        assertEquals(null, reconnected.attempt?.interruption)
    }

    @Test
    fun receiptKeepsActualPlaceAfterSelectionAndCatalogChange() {
        val actual = ExecutionPlace.PairedComputer("node-build")
        val next = ExecutionPlace.PairedComputer("node-next")
        val catalog = catalog(
            listOf(node("node-build"), node("node-next")),
            readySnapshots("node-build", "node-next"),
        )
        val receipt = ExecutionLocationState(selected = actual)
            .start(actual = actual, catalog = catalog)
            .complete()
            .choose(next)

        assertEquals(ExecutionPhase.RECEIPT, receipt.attempt?.phase)
        assertEquals(actual, receipt.attempt?.actual)
        assertEquals(next, receipt.selected)
        assertEquals(
            ExecutionReadiness.MISSING,
            ExecutionLocationMapper.resolve(actual, catalog(emptyList())).readiness,
        )
    }

    @Test
    fun autoSelectionKeepsExistingRoutingWithoutPinningADevice() {
        val resolution = ExecutionTargetResolver.resolve(
            raw = null,
            nodes = listOf(node("node-offline", status = ComputeNodeStatus.OFFLINE)),
            snapshots = mapOf("node-offline" to snapshot("node-offline", ComputeNodeStatus.OFFLINE)),
        )

        assertEquals(ExecutionTargetResolution.Auto, resolution)
    }

    @Test
    fun explicitOfflineSelectionBlocksWithoutAutoFallback() {
        val place = ExecutionPlace.PairedComputer("node-offline")
        val resolution = ExecutionTargetResolver.resolve(
            raw = "node:node-offline",
            nodes = listOf(node("node-offline", status = ComputeNodeStatus.OFFLINE)),
            snapshots = mapOf("node-offline" to snapshot("node-offline", ComputeNodeStatus.OFFLINE)),
        )

        assertEquals(ExecutionTargetResolution.Blocked(place, ExecutionReadiness.OFFLINE), resolution)
    }

    @Test
    fun explicitReadySelectionKeepsTheExactNodeRoute() {
        val place = ExecutionPlace.PairedComputer("node-ready")
        val resolution = ExecutionTargetResolver.resolve(
            raw = "node:node-ready",
            nodes = listOf(node("node-ready")),
            snapshots = readySnapshots("node-ready"),
        )

        assertEquals(ExecutionTargetResolution.Ready(place, "node:node-ready"), resolution)
    }

    @Test
    fun explicitPhoneSelectionStaysLocal() {
        val resolution = ExecutionTargetResolver.resolve(
            raw = "local",
            nodes = emptyList(),
            snapshots = emptyMap(),
        )

        assertEquals(ExecutionTargetResolution.Ready(ExecutionPlace.Phone, "local"), resolution)
    }

    private fun catalog(
        nodes: List<RemoteComputeNodeEntity>,
        snapshots: Map<String, ComputeNodeSnapshot> = emptyMap(),
    ): List<ExecutionDeviceView> = ExecutionLocationMapper.catalog(nodes, snapshots)

    private fun node(
        id: String,
        name: String = id,
        status: ComputeNodeStatus = ComputeNodeStatus.ONLINE,
        token: String = "encrypted-test-token",
    ): RemoteComputeNodeEntity = RemoteComputeNodeEntity(
        nodeId = id,
        name = name,
        host = "$id.example.test",
        status = status.wireValue,
        encryptedNodeToken = token,
    )

    private fun snapshot(
        id: String,
        status: ComputeNodeStatus,
        health: NodeHealth? = null,
    ): ComputeNodeSnapshot = ComputeNodeSnapshot(
        nodeId = id,
        status = status,
        health = health,
    )

    private fun readyHealth(): NodeHealth = NodeHealth(
        nodeVersion = "v22.0.0",
        pythonVersion = "3.12.0",
        packs = listOf("core"),
    )

    private fun readySnapshots(vararg ids: String): Map<String, ComputeNodeSnapshot> =
        ids.associateWith { snapshot(it, ComputeNodeStatus.ONLINE, readyHealth()) }
}
