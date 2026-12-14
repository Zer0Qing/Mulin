package io.zer0.muse.schedule

import io.zer0.muse.ui.common.chat.VisibleReplyPolicy

internal enum class GroupReplyCompletion {
    REPLY,
    SKIP,
    MISSING,
}

internal fun groupReplyRequestText(text: String, memberId: String, memberNames: List<String>): String {
    val addresses = (memberNames.filter(String::isNotBlank).map { "@$it" } + listOf("@[$memberId]", "@$memberId"))
        .sortedByDescending(String::length)
    fun Char.isAddressSeparator() = isWhitespace() || this in ",，:："
    var request = text.trimStart()
    while (request.startsWith('@')) {
        val address = addresses.firstOrNull {
            request.startsWith(it, ignoreCase = true) && request.getOrNull(it.length)?.isAddressSeparator() != false
        } ?: break
        request = request.substring(address.length).trimStart { it.isAddressSeparator() }
    }
    return request
}

internal fun classifyGroupReply(
    text: String,
    userText: String,
    expectedAnswer: Boolean,
    passed: Boolean = false,
    hasReaction: Boolean = false,
    hasVisiblePayload: Boolean = false,
): GroupReplyCompletion {
    if (hasVisiblePayload) return GroupReplyCompletion.REPLY
    val explicitPass = passed || text == "[PASS]"
    if (explicitPass) return GroupReplyCompletion.SKIP
    if (expectedAnswer && VisibleReplyPolicy.needsAnswer(text, userText, hasReaction)) {
        return GroupReplyCompletion.MISSING
    }
    return if (VisibleReplyPolicy.hasText(text)) GroupReplyCompletion.REPLY else GroupReplyCompletion.SKIP
}
