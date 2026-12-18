package io.zer0.muse.computenode

import io.zer0.muse.data.computenode.ComputeNodeStatus
import io.zer0.muse.data.computenode.ExecutionPlace
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** H80 设备状态条：离线可用性、来源设备、最后同步时间与失败步骤定位。 */
class PairedDeviceOfflineGuideTest {

    private fun node(
        id: String = "pc-1",
        status: ComputeNodeStatus = ComputeNodeStatus.ONLINE,
        lastSeenAt: Long = 0L,
        updatedAt: Long = 0L,
    ) = RemoteComputeNodeEntity(
        nodeId = id,
        name = "Studio PC",
        host = "studio.example.test",
        status = status.wireValue,
        encryptedNodeToken = "encrypted-test-token",
        createdAt = 1L,
        lastSeenAt = lastSeenAt,
        updatedAt = updatedAt,
    )

    @Test
    fun offlineComputerKeepsPhoneSessionUsableAndReportsSourceAndLastSync() {
        val entity = node(status = ComputeNodeStatus.OFFLINE, lastSeenAt = 1234L, updatedAt = 4321L)
        val snapshot = ComputeNodeSnapshot("pc-1", ComputeNodeStatus.OFFLINE)
        val catalog = ExecutionLocationMapper.catalog(listOf(entity), mapOf("pc-1" to snapshot))
        val view = ExecutionLocationMapper.resolve(ExecutionPlace.PairedComputer("pc-1"), catalog)

        val summary = PairedDeviceOfflineGuide.summarize(view, entity, snapshot)

        assertEquals("Studio PC", summary.sourceDevice)
        assertFalse(summary.canSendRemote)
        assertTrue(summary.canUsePhoneSession)
        assertEquals(4321L, summary.lastSyncAt)
        assertEquals(ConnectionFailureStep.WAIT_COMPUTER_ONLINE, summary.step)
    }

    @Test
    fun onlineComputerCanSendAndNeverSyncedIsZero() {
        val entity = node(status = ComputeNodeStatus.ONLINE)
        val snapshot = ComputeNodeSnapshot("pc-1", ComputeNodeStatus.ONLINE, NodeHealth(nodeVersion = "1.4.0"))
        val catalog = ExecutionLocationMapper.catalog(listOf(entity), mapOf("pc-1" to snapshot))
        val view = ExecutionLocationMapper.resolve(ExecutionPlace.PairedComputer("pc-1"), catalog)

        val summary = PairedDeviceOfflineGuide.summarize(view, entity, snapshot)

        assertTrue(summary.canSendRemote)
        assertEquals(ConnectionFailureStep.NONE, summary.step)
        assertEquals(0L, summary.lastSyncAt)
    }

    @Test
    fun eachFailureStepIsDistinctSoNoSingleReconnectButtonCoversAll() {
        assertEquals(ConnectionFailureStep.WAIT_COMPUTER_ONLINE, PairedDeviceOfflineGuide.classify(MuseNodeError.NETWORK))
        assertEquals(ConnectionFailureStep.WAIT_COMPUTER_ONLINE, PairedDeviceOfflineGuide.classify(MuseNodeError.TUNNEL_UNAVAILABLE))
        assertEquals(ConnectionFailureStep.REAUTHORIZE_ON_COMPUTER, PairedDeviceOfflineGuide.classify(MuseNodeError.AUTH_REQUIRED))
        assertEquals(ConnectionFailureStep.HOST_MISMATCH, PairedDeviceOfflineGuide.classify(MuseNodeError.TLS_FINGERPRINT_MISMATCH))
        assertEquals(ConnectionFailureStep.ENABLE_ON_COMPUTER, PairedDeviceOfflineGuide.classify(MuseNodeError.NODE_NOT_CONFIGURED))
        assertEquals(ConnectionFailureStep.UNKNOWN, PairedDeviceOfflineGuide.classify(MuseNodeError.INVALID_RESPONSE))
    }

    @Test
    fun oldNodeVersionIsReportedAsUpdateOldSideEvenWhenNetworkIsFine() {
        val step = PairedDeviceOfflineGuide.classify(
            error = null,
            appVersion = SemanticVersion(2, 8, 0),
            nodeVersion = SemanticVersion(1, 2, 0),
        )
        assertEquals(ConnectionFailureStep.UPDATE_OLD_NODE, step)

        val current = PairedDeviceOfflineGuide.classify(
            error = null,
            appVersion = SemanticVersion(2, 8, 0),
            nodeVersion = SemanticVersion(1, 4, 0),
        )
        assertEquals(ConnectionFailureStep.UNKNOWN, current)
    }

    @Test
    fun readinessMapsToStepWithoutImplyingHostIdentity() {
        assertEquals(ConnectionFailureStep.NONE, PairedDeviceOfflineGuide.fromReadiness(ExecutionReadiness.READY))
        assertEquals(ConnectionFailureStep.REAUTHORIZE_ON_COMPUTER, PairedDeviceOfflineGuide.fromReadiness(ExecutionReadiness.AUTHORIZATION_REQUIRED))
        assertEquals(ConnectionFailureStep.HOST_MISMATCH, PairedDeviceOfflineGuide.fromReadiness(ExecutionReadiness.MISSING))
    }
}
