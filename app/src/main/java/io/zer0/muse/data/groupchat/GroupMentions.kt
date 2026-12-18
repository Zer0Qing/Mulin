package io.zer0.muse.data.groupchat

import io.zer0.muse.data.assistant.AssistantEntity

private fun Char.endsMention() = isWhitespace() || this in "@,，。.!！?？:：;；()（）[]【】"

internal fun groupMemberLabel(member: AssistantEntity, members: List<AssistantEntity>): String =
    if (members.any { it.id != member.id && it.name.equals(member.name, ignoreCase = true) }) {
        "${member.name} (${member.id})"
    } else {
        member.name
    }

internal fun groupMention(member: AssistantEntity, members: List<AssistantEntity>): String {
    val name = member.name
    val ambiguous = name.isBlank() || '@' in name || name.startsWith('[') || members.any {
        it.id != member.id && (
            it.name.equals(name, true) || it.id.equals(name, true) ||
                (it.name.startsWith(name, true) && it.name.getOrNull(name.length)?.endsMention() == true)
            )
    }
    return if (ambiguous) "@[${member.id}]" else "@$name"
}

/** 群聊发送前告知：点名时只唤醒被点名者，未点名会唤醒全部发言成员。 */
internal sealed interface GroupWakeHint {
    data class Named(val count: Int) : GroupWakeHint
    data class All(val count: Int) : GroupWakeHint
}

internal fun groupWakeHint(text: String, members: List<AssistantEntity>): GroupWakeHint? {
    if (members.isEmpty()) return null
    val named = mentionedGroupMembers(text, members)
    return if (named.isEmpty()) GroupWakeHint.All(members.size) else GroupWakeHint.Named(named.size)
}

internal fun mentionedGroupMembers(text: String, members: List<AssistantEntity>): Set<String> {
    val ordered = members.sortedByDescending { it.name.length }
    val result = mutableSetOf<String>()
    var index = text.indexOf('@')
    while (index >= 0) {
        val start = index + 1
        fun matches(value: String) = value.isNotBlank() && text.startsWith(value, start, ignoreCase = true) &&
            (text.getOrNull(start + value.length)?.endsMention() != false)
        val explicit = if (text.getOrNull(start) == '[') {
            ordered.firstOrNull { text.startsWith("[${it.id}]", start) }
        } else {
            null
        }
        val matched = explicit ?: ordered.firstOrNull { matches(it.name) } ?: ordered.firstOrNull { matches(it.id) }
        if (matched != null) result.add(matched.id)
        index = text.indexOf('@', start + if (explicit == null) 0 else explicit.id.length + 2)
    }
    return result
}
