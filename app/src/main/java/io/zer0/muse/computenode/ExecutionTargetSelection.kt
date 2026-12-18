package io.zer0.muse.computenode

import io.zer0.muse.data.computenode.ExecutionPlace

/** The next task's execution choice; Auto keeps the existing model-selected routing behavior. */
sealed interface ExecutionTargetSelection {
    data object Auto : ExecutionTargetSelection

    data class Explicit(val place: ExecutionPlace) : ExecutionTargetSelection

    val bindingValue: String
        get() = when (this) {
            Auto -> "auto"
            is Explicit -> when (val target = place) {
                ExecutionPlace.Phone -> ComputeTargetRouter.TARGET_LOCAL
                is ExecutionPlace.PairedComputer -> ComputeTargetRouter.nodeTarget(target.nodeId)
            }
        }

    val stableKey: String get() = bindingValue

    val persistedValue: String
        get() = when (this) {
            Auto -> bindingValue
            is Explicit -> bindingValue
        }

    companion object {
        fun fromPersisted(raw: String): ExecutionTargetSelection {
            val value = raw.trim()
            if (value.isEmpty() || value.equals("auto", ignoreCase = true)) return Auto
            if (value.equals(ComputeTargetRouter.TARGET_LOCAL, ignoreCase = true)) {
                return Explicit(ExecutionPlace.Phone)
            }
            if (value.startsWith(ComputeTargetRouter.TARGET_NODE_PREFIX, ignoreCase = true)) {
                val nodeId = value.substring(ComputeTargetRouter.TARGET_NODE_PREFIX.length).trim()
                return Explicit(ExecutionPlace.PairedComputer(nodeId.ifEmpty { value }))
            }
            return Explicit(ExecutionPlace.PairedComputer(value))
        }

        fun fromBinding(raw: String): ExecutionTargetSelection {
            val value = raw.trim()
            if (value.equals("auto", ignoreCase = true)) return Auto
            if (value.equals(ComputeTargetRouter.TARGET_LOCAL, ignoreCase = true)) {
                return Explicit(ExecutionPlace.Phone)
            }
            if (value.startsWith(ComputeTargetRouter.TARGET_NODE_PREFIX, ignoreCase = true)) {
                val nodeId = value.substring(ComputeTargetRouter.TARGET_NODE_PREFIX.length).trim()
                if (nodeId.isNotEmpty()) return Explicit(ExecutionPlace.PairedComputer(nodeId))
            }
            return Explicit(ExecutionPlace.PairedComputer("invalid-binding:" + value))
        }
    }
}
