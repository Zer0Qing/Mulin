package io.zer0.muse.data.groupchat

import androidx.room.Embedded

data class GroupChatListEntry(
    val id: String,
    val name: String,
    val memberIdsJson: String,
    val pinned: Boolean,
    val activityAt: Long,
    @Embedded(prefix = "preview_") val preview: GroupChatListPreview?,
)

data class GroupChatListPreview(
    val senderName: String,
    val senderType: String,
    val messageType: String,
    val body: String,
    val hasImage: Boolean,
    val hasFile: Boolean,
    val hasVideo: Boolean,
)
