package io.zer0.muse.data.assistant

internal class HomeVisibilitySnapshot private constructor(
    private val resolved: Set<AssistantOpeningOwner>,
    private val overrides: Map<AssistantOpeningOwner, Boolean>,
) {
    constructor() : this(emptySet(), emptyMap())

    fun withRead(owners: Set<AssistantOpeningOwner>, values: Map<AssistantOpeningOwner, Boolean>) =
        HomeVisibilitySnapshot(owners, (overrides - owners) + values.filterKeys { it in owners })

    fun withFailure(owners: Set<AssistantOpeningOwner>) = HomeVisibilitySnapshot(owners, overrides)

    fun isResolved(owner: AssistantOpeningOwner): Boolean = owner in resolved

    fun overrideFor(owner: AssistantOpeningOwner): Boolean? = if (isResolved(owner)) overrides[owner] else null
}
