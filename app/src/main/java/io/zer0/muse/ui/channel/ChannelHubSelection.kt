package io.zer0.muse.ui.channel

internal const val CHANNEL_RECOVERY_SCOPE = "channel_owner_recovery"

/** A directed entry must never silently open a different assistant. Null default means still loading. */
internal fun channelHubSelection(
    explicitId: String?,
    defaultId: String?,
    activeIds: Set<String>,
    hasUnassignedChannels: Boolean,
    initialAssistantId: String? = null,
    lastAssistantId: String? = null,
    initialOwnerMatches: Boolean = true,
): String? = when {
    explicitId == CHANNEL_RECOVERY_SCOPE && hasUnassignedChannels -> explicitId
    explicitId != null && explicitId in activeIds -> explicitId
    initialAssistantId != null -> initialAssistantId.takeIf { initialOwnerMatches && it in activeIds }
    lastAssistantId != null && lastAssistantId in activeIds -> lastAssistantId
    defaultId == null -> null
    defaultId in activeIds -> defaultId
    else -> activeIds.firstOrNull()
}
