package io.zer0.muse.ui.agentbot

import io.zer0.muse.R
import io.zer0.muse.data.agentbot.LiveMissionProgressBus.ActiveVirtualDisplay
import io.zer0.muse.data.computenode.ComputeNodeStatus
import io.zer0.muse.runtime.RuntimeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentProfileStateTest {
    @Test
    fun localStageReflectsCurrentRuntimeState() {
        fun status(runtime: RuntimeState?, installing: Boolean = false) =
            agentProfileEnvironment(runtime, installing, "", null, null, false).status

        assertEquals(R.string.agent_profile_local_checking, status(null).label)
        assertEquals(R.string.agent_profile_local_missing, status(RuntimeState.NotInstalled).label)
        assertEquals(R.string.agent_profile_local_broken, status(RuntimeState.Broken("missing")).label)
        assertEquals(R.string.agent_profile_local_installing, status(RuntimeState.NotInstalled, true).label)
        assertTrue(status(RuntimeState.Ready("1", 1)).ready)
    }

    @Test
    fun stageDistinguishesLiveDisplayFromCloudConnectivity() {
        val local = RuntimeState.Ready("1", 1)
        val waking = agentProfileEnvironment(local, false, "Node", ComputeNodeStatus.BOOTSTRAPPING, null, true)
        assertEquals(R.string.agent_profile_local_and_cloud, waking.badge)
        assertEquals(R.string.agent_profile_cloud_waking, waking.status.label)
        assertFalse(waking.live)

        val online = agentProfileEnvironment(local, false, "Node", ComputeNodeStatus.ONLINE, null, true)
        assertEquals(R.string.agent_profile_cloud_live, online.status.label)
        assertTrue(online.live)

        val offline = agentProfileEnvironment(local, false, "Node", ComputeNodeStatus.OFFLINE, null, true)
        assertEquals(R.string.compute_node_status_offline, offline.status.label)
        assertFalse(offline.status.ready)

        val live = ActiveVirtualDisplay(1, "test.app", action = "Reviewing")
        val preview = agentProfileEnvironment(local, false, "Node", ComputeNodeStatus.OFFLINE, live, true)
        assertTrue(preview.live)
        assertEquals("Reviewing", preview.status.detail)
        assertEquals(R.string.agent_profile_live_display, preview.status.label)
    }

    @Test
    fun actualModelLabelIsIndependentOfAvailability() {
        val ready = AgentForegroundStatus(AgentForegroundAvailability.Ready(false), "Configured model").toProfileStatus()
        assertTrue(ready.ready)
        assertEquals("Configured model", ready.detail)
        val needsSetup = AgentForegroundStatus(AgentForegroundAvailability.NeedsSetup()).toProfileStatus()
        assertFalse(needsSetup.ready)
        assertEquals(R.string.agent_profile_model_setup, needsSetup.label)
    }
}
