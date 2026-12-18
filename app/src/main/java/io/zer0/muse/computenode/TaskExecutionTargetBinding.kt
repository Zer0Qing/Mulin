package io.zer0.muse.computenode

import io.zer0.muse.data.computenode.ExecutionPlace

/**
 * The target fixed for one accepted task.
 *
 * Auto and a legacy task without a binding both keep the old routing path. Only an explicit
 * choice needs a persisted binding, so default tasks retain their existing event sequence.
 */
sealed interface TaskExecutionTargetBinding {
    data object Auto : TaskExecutionTargetBinding

    data class Explicit(val place: ExecutionPlace) : TaskExecutionTargetBinding

    val encoded: String
        get() = when (this) {
            Auto -> "auto"
            is Explicit -> ExecutionTargetSelection.Explicit(place).bindingValue
        }

    companion object {
        fun capture(preference: String): TaskExecutionTargetBinding =
            when (val selection = ExecutionTargetSelection.fromPersisted(preference)) {
                ExecutionTargetSelection.Auto -> Auto
                is ExecutionTargetSelection.Explicit -> Explicit(selection.place)
            }

        /** A blank preference predates an explicit choice and must keep the unbound legacy route. */
        fun captureForEnqueue(preference: String): String? {
            if (preference.isBlank()) return null
            return capture(preference).encoded
        }

        fun decode(raw: String?): TaskExecutionTargetBinding {
            if (raw == null) return Auto
            return when (val selection = ExecutionTargetSelection.fromBinding(raw)) {
                ExecutionTargetSelection.Auto -> Auto
                is ExecutionTargetSelection.Explicit -> Explicit(selection.place)
            }
        }

        /** A legacy task has no binding to copy; an explicit or automatic binding is copied verbatim. */
        fun inherit(sourceRaw: String?): String? = sourceRaw
    }
}
