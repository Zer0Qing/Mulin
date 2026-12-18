package io.zer0.muse.data.session

internal const val LEGACY_MINI_FAVORITE_PREFIX = "legacy-mini-favorite:"

internal fun SessionEntity.isLegacyMiniFavoriteContainer(): Boolean =
    folderId == CARD_FAVORITE_SESSION_MARKER && archived && deletedAt == null && !isMiniPhone &&
        !isAgentSession && !externalA2aSession && assistantId == "default" && ignoreMemory && title.isEmpty() && lastMessagePreview.isEmpty() &&
        inputDraft.isEmpty() && id.startsWith(LEGACY_MINI_FAVORITE_PREFIX) && id.length > LEGACY_MINI_FAVORITE_PREFIX.length

internal fun SessionEntity.acceptsRetainedFavorites(): Boolean =
    if (id.startsWith(LEGACY_MINI_FAVORITE_PREFIX)) {
        isLegacyMiniFavoriteContainer()
    } else {
        isAgentSession && deletedAt == null && !isMiniPhone && !externalA2aSession && folderId != CARD_FAVORITE_SESSION_MARKER
    }

internal fun SessionEntity.isFavoriteSnapshotContainer(): Boolean =
    if (id.startsWith(LEGACY_MINI_FAVORITE_PREFIX)) {
        isLegacyMiniFavoriteContainer()
    } else {
        folderId == CARD_FAVORITE_SESSION_MARKER && archived && deletedAt == null && !isMiniPhone &&
            !isAgentSession && !externalA2aSession
    }
