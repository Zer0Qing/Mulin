package io.zer0.muse.data.agentbot

import io.zer0.muse.tools.BotLiveBrowserPermission

internal fun BotLiveBinding.sameWebOwner(other: BotLiveBinding): Boolean = copy(runId = other.runId) == other

internal sealed interface BotLiveWebControl {
    data class Automatic(val permit: BotLivePermit) : BotLiveWebControl
    data class Stopping(val previous: BotLivePermit) : BotLiveWebControl
    data class Taking(val previous: BotLivePermit, val sequence: Long) : BotLiveWebControl
    data class Human(val binding: BotLiveBinding, val version: Long, val sequence: Long) : BotLiveWebControl
    data class Holding(val human: Human, val sequence: Long) : BotLiveWebControl
    data class Verified(val human: Human, val actionId: String, val pageGeneration: Long) : BotLiveWebControl
    data class Returning(val verified: Verified, val sequence: Long) : BotLiveWebControl

    fun allows(permission: BotLiveBrowserPermission): Boolean = when (this) {
        is Automatic -> true
        is Human -> permission in setOf(
            BotLiveBrowserPermission.VIEW, BotLiveBrowserPermission.TAKE_OVER, BotLiveBrowserPermission.HAND_BACK,
        )
        is Stopping, is Taking, is Holding, is Verified, is Returning -> false
    }

    /** Keeps a fenced page only for the next exact command on the same authorized source. */
    fun observe(snapshot: BotLiveState): BotLiveWebControl? {
        if (snapshot.revoked || snapshot.phase.terminal) return null
        return when (this) {
            is Automatic -> when {
                snapshot.binding != permit.binding -> null
                snapshot.phase == BotLivePhase.RUNNING && snapshot.stateVersion == permit.stateVersion &&
                    snapshot.controlSequence == permit.controlSequence && !snapshot.hasPendingControl -> this
                isPendingTakeover(snapshot, permit) -> Stopping(permit)
                else -> null
            }
            is Stopping -> takeIf { isPendingTakeover(snapshot, previous) }
            is Taking -> when {
                snapshot.binding != previous.binding || snapshot.controlSequence != sequence -> null
                snapshot.phase == BotLivePhase.RUNNING && snapshot.hasPendingControl -> this
                snapshot.phase == BotLivePhase.USER_CONTROL && !snapshot.hasPendingControl ->
                    Human(snapshot.binding, snapshot.stateVersion, sequence)
                else -> null
            }
            is Human -> when {
                isPendingReturn(snapshot, this) -> Holding(this, snapshot.controlSequence)
                snapshot.binding == binding && snapshot.phase == BotLivePhase.USER_CONTROL &&
                    snapshot.stateVersion == version && snapshot.controlSequence == sequence && !snapshot.hasPendingControl -> this
                else -> null
            }
            is Holding -> when {
                isPendingReturn(snapshot, human) -> this
                else -> resumedHuman(snapshot, human.binding, sequence)
            }
            is Verified -> when {
                isPendingReturn(snapshot, human) -> this
                snapshot.binding == human.binding && snapshot.phase == BotLivePhase.USER_CONTROL &&
                    snapshot.stateVersion == human.version && snapshot.controlSequence == human.sequence && !snapshot.hasPendingControl -> this
                else -> resumedHuman(snapshot, human.binding, human.sequence + 1L)
            }
            is Returning -> when {
                !verified.human.binding.sameWebOwner(snapshot.binding) || snapshot.controlSequence != sequence -> null
                isPendingReturn(snapshot, verified.human) || readyToRebind(snapshot) -> this
                else -> resumedHuman(snapshot, verified.human.binding, sequence)
            }
        }
    }

    fun prepare(claim: BotLiveCommandClaim, snapshot: BotLiveState): BotLiveWebControl? {
        val command = claim.command
        if (claim.binding != snapshot.binding || command.status != BotLiveCommandStatus.CLAIMED ||
            command.claimToken.isNullOrBlank() || snapshot.controlSequence != command.sequence ||
            snapshot.appliedSequence + 1L != command.sequence || snapshot.revoked
        ) {
            return null
        }
        return when (command.kind) {
            BotLiveCommandKind.TAKEOVER -> when (this) {
                is Automatic -> if (isPendingTakeover(snapshot, permit)) Taking(permit, command.sequence) else null
                is Stopping -> if (isPendingTakeover(snapshot, previous)) Taking(previous, command.sequence) else null
                is Taking -> takeIf { observe(snapshot) != null && sequence == command.sequence }
                else -> null
            }
            BotLiveCommandKind.RETURN -> when (this) {
                is Verified -> if (isPendingReturn(snapshot, human) && command.sourceId == "ui:$actionId") {
                    Returning(this, command.sequence)
                } else {
                    null
                }
                is Returning -> takeIf { observe(snapshot) != null && command.sourceId == "ui:${verified.actionId}" }
                else -> null
            }
            else -> null
        }
    }

    private fun Returning.readyToRebind(snapshot: BotLiveState): Boolean = !snapshot.hasPendingControl &&
        snapshot.appliedSequence == sequence && snapshot.phase in setOf(BotLivePhase.QUEUED, BotLivePhase.RUNNING)

    fun canRebind(permit: BotLivePermit, snapshot: BotLiveState): Boolean = this is Returning &&
        readyToRebind(snapshot) && snapshot.phase == BotLivePhase.RUNNING &&
        verified.human.binding.sameWebOwner(permit.binding) && snapshot.binding == permit.binding &&
        permit.controlSequence == sequence && permit.stateVersion == snapshot.stateVersion

    private fun isPendingTakeover(snapshot: BotLiveState, permit: BotLivePermit): Boolean =
        snapshot.binding == permit.binding && snapshot.phase == BotLivePhase.RUNNING && snapshot.hasPendingControl &&
            snapshot.appliedSequence == permit.controlSequence && snapshot.controlSequence == permit.controlSequence + 1L

    private fun isPendingReturn(snapshot: BotLiveState, human: Human): Boolean =
        snapshot.binding == human.binding && snapshot.phase == BotLivePhase.USER_CONTROL && snapshot.hasPendingControl &&
            snapshot.appliedSequence == human.sequence && snapshot.controlSequence == human.sequence + 1L

    private fun resumedHuman(snapshot: BotLiveState, binding: BotLiveBinding, sequence: Long): Human? =
        if (snapshot.binding == binding && snapshot.phase == BotLivePhase.USER_CONTROL && !snapshot.hasPendingControl &&
            snapshot.controlSequence == sequence && snapshot.appliedSequence == sequence
        ) {
            Human(binding, snapshot.stateVersion, sequence)
        } else {
            null
        }
}
