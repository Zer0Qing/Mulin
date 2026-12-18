package io.zer0.muse.computenode

import io.zer0.muse.data.computenode.ComputeNodeStatus
import io.zer0.muse.data.computenode.ExecutionPlace
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TaskExecutionTargetBindingTest {

    @Test
    fun autoPreferenceDecodesToAutoRoute() {
        val blank = TaskExecutionTargetBinding.capture("")
        val explicitAuto = TaskExecutionTargetBinding.capture("auto")

        assertEquals(TaskExecutionTargetBinding.Auto, blank)
        assertEquals(TaskExecutionTargetBinding.Auto, explicitAuto)
        assertEquals("auto", blank.encoded)
        assertEquals("auto", explicitAuto.encoded)
        assertEquals(blank, TaskExecutionTargetBinding.decode(blank.encoded))
        assertNull(TaskExecutionTargetBinding.captureForEnqueue(""))
        assertEquals("auto", TaskExecutionTargetBinding.captureForEnqueue("auto"))
    }

    @Test
    fun queuedTaskKeepsItsTargetAfterTheNextSelectionChanges() {
        val queued = TaskExecutionTargetBinding.capture("node:node-a")
        val next = TaskExecutionTargetBinding.capture("node:node-b")

        assertEquals(TaskExecutionTargetBinding.Explicit(ExecutionPlace.PairedComputer("node-a")), queued)
        assertEquals(TaskExecutionTargetBinding.Explicit(ExecutionPlace.PairedComputer("node-b")), next)
        assertEquals("node:node-a", queued.encoded)
        assertNotEquals(queued, next)
    }

    @Test
    fun restartDecodesThePersistedTaskBinding() {
        val queued = TaskExecutionTargetBinding.capture("node:node-a")

        val afterRestart = TaskExecutionTargetBinding.decode(queued.encoded)

        assertEquals(queued, afterRestart)
        assertEquals("node:node-a", afterRestart.encoded)
    }

    @Test
    fun retryKeepsTheOriginalBindingInsteadOfTheNextPreference() {
        val sourceRaw = TaskExecutionTargetBinding.capture("node:node-a").encoded
        val nextPreference = TaskExecutionTargetBinding.capture("node:node-b")

        val inherited = TaskExecutionTargetBinding.inherit(sourceRaw)
        val retry = TaskExecutionTargetBinding.decode(inherited)

        assertEquals(TaskExecutionTargetBinding.Explicit(ExecutionPlace.PairedComputer("node-a")), retry)
        assertEquals("node:node-a", retry.encoded)
        assertNotEquals(nextPreference, retry)
    }

    @Test
    fun retryOfLegacyTaskKeepsNoBinding() {
        val inherited = TaskExecutionTargetBinding.inherit(null)

        assertNull(inherited)
        assertEquals(TaskExecutionTargetBinding.Auto, TaskExecutionTargetBinding.decode(inherited))
    }

    @Test
    fun offlineBoundNodeBlocksWithoutFallback() {
        val place = ExecutionPlace.PairedComputer("node-offline")
        val resolution = ExecutionTargetResolver.resolve(
            binding = TaskExecutionTargetBinding.Explicit(place),
            nodes = listOf(
                RemoteComputeNodeEntity(
                    nodeId = "node-offline",
                    name = "node-offline",
                    host = "node-offline.example.test",
                    status = ComputeNodeStatus.OFFLINE.wireValue,
                    encryptedNodeToken = "encrypted-test-token",
                ),
            ),
            snapshots = mapOf("node-offline" to ComputeNodeSnapshot("node-offline", ComputeNodeStatus.OFFLINE)),
        )

        assertEquals(ExecutionTargetResolution.Blocked(place, ExecutionReadiness.OFFLINE), resolution)
    }

    @Test
    fun legacyTaskWithoutBindingKeepsTheOldAutoRoute() {
        val binding = TaskExecutionTargetBinding.decode(null)
        val resolution = ExecutionTargetResolver.resolve(
            binding = binding,
            nodes = emptyList(),
            snapshots = emptyMap(),
        )

        assertEquals(TaskExecutionTargetBinding.Auto, binding)
        assertEquals(ExecutionTargetResolution.Auto, resolution)
    }

    @Test
    fun invalidBindingDoesNotFallbackToAuto() {
        val binding = TaskExecutionTargetBinding.decode("not-a-target")
        val resolution = ExecutionTargetResolver.resolve(
            binding = binding,
            nodes = emptyList(),
            snapshots = emptyMap(),
        )

        assertEquals(
            TaskExecutionTargetBinding.Explicit(ExecutionPlace.PairedComputer("invalid-binding:not-a-target")),
            binding,
        )
        assertEquals(
            ExecutionTargetResolution.Blocked(
                ExecutionPlace.PairedComputer("invalid-binding:not-a-target"),
                ExecutionReadiness.MISSING,
            ),
            resolution,
        )
    }

    @Test
    fun modelCannotNameAnUnselectedNode() {
        assertNull(ComputeTargetRouter.normalizeTarget("node:node-a", allowNode = false))
    }
}
