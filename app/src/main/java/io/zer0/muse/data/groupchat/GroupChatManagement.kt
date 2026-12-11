package io.zer0.muse.data.groupchat

internal fun groupDiscussionMinimumMembers(mode: String): Int =
    if (mode == "host" || mode == "debate") 2 else 1

internal fun groupSpeakingMemberIds(memberIds: List<String>, observerIds: Collection<String>): List<String> =
    memberIds.distinct().filterNot { it in observerIds }

internal enum class GroupArchiveResult { CHANGED, UNCHANGED, FAILED }
