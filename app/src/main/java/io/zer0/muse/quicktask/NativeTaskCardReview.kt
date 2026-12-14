package io.zer0.muse.quicktask

import java.util.UUID

internal class NativeTaskCardChanged : IllegalStateException("Task card changed during review")

internal sealed interface NativeTaskDestination {
    val id: String

    data class Material(override val id: String) : NativeTaskDestination
    data class Receipt(override val id: String) : NativeTaskDestination
}

internal data class NativeTaskCardReview(
    val proposal: NativeTaskProposal,
    val origin: QuickTaskCardOrigin,
    val sessionId: String,
) {
    fun latestRevision(library: QuickTaskLibrary): String? =
        library.materials.firstOrNull { it.chatSessionId == sessionId && it.card?.key == origin.key }?.card?.revision

    fun savedDestination(library: QuickTaskLibrary): NativeTaskDestination? {
        val material = library.materials.firstOrNull { it.chatSessionId == sessionId && it.card == origin }
            ?: return null
        val action = proposal.kind.action ?: return NativeTaskDestination.Material(material.id)
        val receipt = library.receiptForMaterial(material, action)
        return receipt?.let { NativeTaskDestination.Receipt(it.id) }
    }

    fun save(library: QuickTaskLibrary, seenRevision: String?, now: Long): Pair<QuickTaskLibrary, NativeTaskDestination> {
        savedDestination(library)?.let { return library to it }
        if (latestRevision(library) != seenRevision) throw NativeTaskCardChanged()
        val material = checkNotNull(
            QuickTaskInboxMaterial.capture(
                QuickTaskInput.Content(proposal.materialText),
                now,
                chatSessionId = sessionId,
                card = origin,
            ),
        )
        val next = library.receiveMaterial(material)
        val action = proposal.kind.action ?: return next to NativeTaskDestination.Material(material.id)
        val lead = library.calendarLead?.takeIf { action == QuickTaskAction.CALENDAR && it in QuickTaskDrafts.reminderOptions }
        val receipt = QuickTaskReceipt(
            id = UUID.randomUUID().toString(),
            action = action,
            source = material.text,
            draft = proposal.draft,
            reminderMinutes = lead ?: QuickTaskDrafts.DEFAULT_LEAD,
            savedRuleApplied = lead != null,
        )
        val (updated, receiptId) = next.openOrAddMaterialReceipt(receipt, material.id)
        return updated to NativeTaskDestination.Receipt(receiptId)
    }
}
