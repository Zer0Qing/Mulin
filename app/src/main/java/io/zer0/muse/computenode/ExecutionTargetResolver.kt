package io.zer0.muse.computenode

import io.zer0.muse.data.computenode.ExecutionPlace
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity

/** Resolves the stored next-task choice immediately before a task is allowed to start. */
sealed interface ExecutionTargetResolution {
    data object Auto : ExecutionTargetResolution

    data class Ready(val place: ExecutionPlace, val route: String) : ExecutionTargetResolution

    data class Blocked(
        val place: ExecutionPlace,
        val readiness: ExecutionReadiness,
    ) : ExecutionTargetResolution {
        /** 阻塞时告诉用户卡在哪一步，不暗示已核实设备身份。 */
        val failureStep: ConnectionFailureStep get() = PairedDeviceOfflineGuide.fromReadiness(readiness)
    }
}

object ExecutionTargetResolver {
    fun resolve(
        binding: TaskExecutionTargetBinding,
        nodes: List<RemoteComputeNodeEntity>,
        snapshots: Map<String, ComputeNodeSnapshot>,
    ): ExecutionTargetResolution = when (binding) {
        TaskExecutionTargetBinding.Auto -> ExecutionTargetResolution.Auto
        is TaskExecutionTargetBinding.Explicit -> {
            val catalog = ExecutionLocationMapper.catalog(nodes, snapshots)
            when (val decision = ExecutionLocationMapper.preflight(binding.place, catalog)) {
                is ExecutionStartDecision.Allowed -> ExecutionTargetResolution.Ready(
                    place = binding.place,
                    route = ExecutionTargetSelection.Explicit(binding.place).bindingValue,
                )
                is ExecutionStartDecision.Blocked -> ExecutionTargetResolution.Blocked(
                    place = binding.place,
                    readiness = decision.readiness,
                )
            }
        }
    }

    /** Decodes a persisted task binding; null is a legacy task without a binding. */
    fun resolve(
        raw: String?,
        nodes: List<RemoteComputeNodeEntity>,
        snapshots: Map<String, ComputeNodeSnapshot>,
    ): ExecutionTargetResolution = resolve(
        binding = TaskExecutionTargetBinding.decode(raw),
        nodes = nodes,
        snapshots = snapshots,
    )
}
