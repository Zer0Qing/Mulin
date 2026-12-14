package io.zer0.muse.data.groupchat

import android.content.Context
import io.zer0.muse.data.assistant.AssistantEntity
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import io.zer0.common.AppJson
import io.zer0.common.Logger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable

internal const val GROUP_ASSIGNMENT_LIMIT = 1500

@Serializable
internal data class GroupMemberParticipation(
    val assistantCreatedAt: Long,
    val assignment: String = "",
    val paused: Boolean = false,
)

@Serializable
internal data class GroupParticipation(
    val muted: Boolean = false,
    val members: Map<String, GroupMemberParticipation> = emptyMap(),
) {
    fun member(id: String, createdAt: Long): GroupMemberParticipation =
        members[id]?.takeIf { it.assistantCreatedAt == createdAt } ?: GroupMemberParticipation(createdAt)
}

internal class GroupParticipationStore(context: Context) {
    private val preferences = context.getSharedPreferences("group_participation", Context.MODE_PRIVATE)
    private val changes = MutableStateFlow(0L)

    private fun key(chat: GroupChatEntity) = "${chat.createdAt}:${chat.id}"

    fun observe(chat: GroupChatEntity) = changes.map { read(chat) }

    fun read(chat: GroupChatEntity): GroupParticipation {
        val stored = preferences.getString(key(chat), null) ?: return GroupParticipation()
        return try {
            AppJson.decodeFromString(GroupParticipation.serializer(), stored)
        } catch (error: IllegalArgumentException) {
            Logger.e("GroupParticipation", "Could not read group participation", error)
            throw IllegalStateException("Group participation is unavailable", error)
        }
    }

    @Synchronized
    fun update(chat: GroupChatEntity, transform: (GroupParticipation) -> GroupParticipation): Boolean {
        val before = read(chat)
        val after = transform(before)
        if (before == after) return true
        val editor = preferences.edit()
        if (after == GroupParticipation()) editor.remove(key(chat))
        else editor.putString(key(chat), AppJson.encodeToString(GroupParticipation.serializer(), after))
        if (!editor.commit()) {
            Logger.w("GroupParticipation", "Could not save group participation")
            return false
        }
        changes.value += 1
        return true
    }

    @Synchronized
    fun remove(chat: GroupChatEntity) {
        if (!preferences.edit().remove(key(chat)).commit()) {
            Logger.w("GroupParticipation", "Could not remove group participation")
        }
        changes.value += 1
    }
}

internal class GroupMemberPromptScope(
    val groupId: String,
    val assignment: suspend (AssistantEntity) -> String?,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<GroupMemberPromptScope>
}
