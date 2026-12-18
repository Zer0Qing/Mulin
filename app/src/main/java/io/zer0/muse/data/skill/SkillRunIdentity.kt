package io.zer0.muse.data.skill

import io.zer0.muse.extension.ExtensionRunHistory

internal fun SkillEntity.runHistoryOwner(): String = ExtensionRunHistory.key(id, ownerAssistantId, ownerSpaceId)

internal fun SkillEntity.runHistoryVersion(): String =
    ExtensionRunHistory.key(createdAt.toString(), implementationKotlin, parametersJson, requiredJson)
