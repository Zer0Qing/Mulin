package io.zer0.muse.data.computenode

/** A user-selectable place where a task can run or its files can land. */
sealed interface ExecutionPlace {
    data object Phone : ExecutionPlace

    data class PairedComputer(val nodeId: String) : ExecutionPlace {
        init {
            require(nodeId.isNotBlank()) { "nodeId is required" }
        }
    }

    val stableKey: String
        get() = when (this) {
            Phone -> "local"
            is PairedComputer -> "node:$nodeId"
        }

    companion object {
        /** An absent stored node id is an explicit phone choice, never a fallback for a missing node. */
        fun fromPersistedComputeNodeId(raw: String): ExecutionPlace {
            val nodeId = raw.trim()
            return if (nodeId.isEmpty()) Phone else PairedComputer(nodeId)
        }
    }
}

enum class ExecutionPhase {
    RUNNING,
    INTERRUPTED,
    RECEIPT,
}

enum class ExecutionInterruption {
    CONNECTION_LOST,
    CANCELLED,
    UNKNOWN,
}

/** The selected place at start and the separately observed place of the actual run. */
data class ExecutionAttempt(
    val selected: ExecutionPlace,
    val actual: ExecutionPlace,
    val phase: ExecutionPhase,
    val interruption: ExecutionInterruption? = null,
) {
    val selectionDiffersFromActual: Boolean get() = selected != actual
}
