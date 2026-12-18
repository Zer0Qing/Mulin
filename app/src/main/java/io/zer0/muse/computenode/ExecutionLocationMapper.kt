package io.zer0.muse.computenode

import io.zer0.muse.data.computenode.ComputeNodeStatus
import io.zer0.muse.data.computenode.ExecutionAttempt
import io.zer0.muse.data.computenode.ExecutionInterruption
import io.zer0.muse.data.computenode.ExecutionPhase
import io.zer0.muse.data.computenode.ExecutionPlace
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity

enum class ExecutionReadiness {
    READY,
    OFFLINE,
    AUTHORIZATION_REQUIRED,
    UNKNOWN,
    BROWSER_ONLY,
    MISSING,
}

data class ExecutionDeviceView(
    val place: ExecutionPlace,
    val displayName: String,
    val endpoint: String,
    val shortId: String,
    val duplicateName: Boolean,
    val readiness: ExecutionReadiness,
)

sealed interface ExecutionStartDecision {
    val place: ExecutionPlace
    val readiness: ExecutionReadiness

    data class Allowed(override val place: ExecutionPlace) : ExecutionStartDecision {
        override val readiness: ExecutionReadiness = ExecutionReadiness.READY
    }

    data class Blocked(
        override val place: ExecutionPlace,
        override val readiness: ExecutionReadiness,
    ) : ExecutionStartDecision
}

/** Selection, preflight, interruption, reconnect and receipt state for one user-selected place. */
data class ExecutionLocationState(
    val selected: ExecutionPlace,
    val attempt: ExecutionAttempt? = null,
)

object ExecutionLocationMapper {
    private const val ID_TAIL_CHARS = 12

    fun catalog(
        nodes: List<RemoteComputeNodeEntity>,
        snapshots: Map<String, ComputeNodeSnapshot>,
    ): List<ExecutionDeviceView> {
        val remoteViews = nodes.map { node ->
            val snapshot = snapshots[node.nodeId]?.takeIf { it.nodeId == node.nodeId }
            remoteView(node, snapshot)
        }
        val nameCounts = remoteViews.groupingBy(ExecutionDeviceView::displayName).eachCount()
        val disambiguated = remoteViews.map { view ->
            view.copy(duplicateName = (nameCounts[view.displayName] ?: 0) > 1)
        }
        return listOf(phoneView()) + disambiguated
    }

    fun resolve(
        place: ExecutionPlace,
        catalog: List<ExecutionDeviceView>,
    ): ExecutionDeviceView = catalog.firstOrNull { it.place == place } ?: missingView(place)

    fun preflight(
        place: ExecutionPlace,
        catalog: List<ExecutionDeviceView>,
    ): ExecutionStartDecision {
        val view = resolve(place, catalog)
        return if (view.readiness == ExecutionReadiness.READY) {
            ExecutionStartDecision.Allowed(place)
        } else {
            ExecutionStartDecision.Blocked(place, view.readiness)
        }
    }

    private fun phoneView(): ExecutionDeviceView = ExecutionDeviceView(
        place = ExecutionPlace.Phone,
        displayName = "",
        endpoint = "",
        shortId = "",
        duplicateName = false,
        readiness = ExecutionReadiness.READY,
    )

    private fun remoteView(
        node: RemoteComputeNodeEntity,
        snapshot: ComputeNodeSnapshot?,
    ): ExecutionDeviceView {
        val host = node.host.trim()
        val displayName = node.name.trim().ifBlank {
            host.ifBlank { node.nodeId }
        }
        return ExecutionDeviceView(
            place = ExecutionPlace.PairedComputer(node.nodeId),
            displayName = displayName,
            endpoint = host,
            shortId = node.nodeId.takeLast(ID_TAIL_CHARS),
            duplicateName = false,
            readiness = readiness(node, snapshot),
        )
    }

    private fun missingView(place: ExecutionPlace): ExecutionDeviceView = ExecutionDeviceView(
        place = place,
        displayName = "",
        endpoint = "",
        shortId = when (place) {
            ExecutionPlace.Phone -> ""
            is ExecutionPlace.PairedComputer -> place.nodeId.takeLast(ID_TAIL_CHARS)
        },
        duplicateName = false,
        readiness = when (place) {
            ExecutionPlace.Phone -> ExecutionReadiness.READY
            is ExecutionPlace.PairedComputer -> ExecutionReadiness.MISSING
        },
    )

    private fun readiness(
        node: RemoteComputeNodeEntity,
        snapshot: ComputeNodeSnapshot?,
    ): ExecutionReadiness {
        if (node.encryptedNodeToken.isBlank()) return ExecutionReadiness.AUTHORIZATION_REQUIRED
        if (snapshot != null) {
            return when (snapshot.status) {
                ComputeNodeStatus.ONLINE -> when {
                    snapshot.health == null -> ExecutionReadiness.OFFLINE
                    snapshot.health.browserProfilesEnabled -> ExecutionReadiness.BROWSER_ONLY
                    else -> ExecutionReadiness.READY
                }
                ComputeNodeStatus.OFFLINE -> ExecutionReadiness.OFFLINE
                ComputeNodeStatus.ERROR,
                ComputeNodeStatus.BOOTSTRAPPING,
                ComputeNodeStatus.UNINITIALIZED -> ExecutionReadiness.UNKNOWN
            }
        }
        return when (ComputeNodeStatus.fromWire(node.status)) {
            ComputeNodeStatus.OFFLINE -> ExecutionReadiness.OFFLINE
            ComputeNodeStatus.ONLINE,
            ComputeNodeStatus.ERROR,
            ComputeNodeStatus.BOOTSTRAPPING,
            ComputeNodeStatus.UNINITIALIZED,
            null -> ExecutionReadiness.UNKNOWN
        }
    }
}

/** Changes the next task's device without rewriting an in-flight or completed attempt. */
fun ExecutionLocationState.choose(place: ExecutionPlace): ExecutionLocationState = copy(selected = place)

/** Starts only after the selected place is verified; the observed actual place is stored verbatim. */
fun ExecutionLocationState.start(
    actual: ExecutionPlace,
    catalog: List<ExecutionDeviceView>,
): ExecutionLocationState {
    val current = attempt
    if (current != null && current.phase != ExecutionPhase.RECEIPT) return this
    if (ExecutionLocationMapper.preflight(selected, catalog) !is ExecutionStartDecision.Allowed) return this
    return copy(attempt = ExecutionAttempt(selected = selected, actual = actual, phase = ExecutionPhase.RUNNING))
}

fun ExecutionLocationState.interrupt(reason: ExecutionInterruption): ExecutionLocationState {
    val current = attempt ?: return this
    if (current.phase != ExecutionPhase.RUNNING) return this
    return copy(attempt = current.copy(phase = ExecutionPhase.INTERRUPTED, interruption = reason))
}

/** Resumes the same actual place only when it is ready again; no other device is substituted. */
fun ExecutionLocationState.reconnect(catalog: List<ExecutionDeviceView>): ExecutionLocationState {
    val current = attempt ?: return this
    if (current.phase != ExecutionPhase.INTERRUPTED) return this
    if (ExecutionLocationMapper.preflight(current.actual, catalog) !is ExecutionStartDecision.Allowed) return this
    return copy(attempt = current.copy(phase = ExecutionPhase.RUNNING, interruption = null))
}

fun ExecutionLocationState.complete(): ExecutionLocationState {
    val current = attempt ?: return this
    if (current.phase == ExecutionPhase.RECEIPT) return this
    return copy(attempt = current.copy(phase = ExecutionPhase.RECEIPT, interruption = null))
}
