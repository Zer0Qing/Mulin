package io.zer0.muse.ui.common.media

import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository.Companion.BUILT_IN_ASSISTANT_ID
import io.zer0.muse.data.assistant.AssistantRepository.Companion.BUILT_IN_ASSISTANT_NAME
import org.junit.Assert.assertEquals
import org.junit.Test

class BuiltInBotAvatarTest {
    private val packageName = "io.zer0.muse"
    private val bundledAvatar = "android.resource://$packageName/drawable/default_assistant_avatar"
    private val assistant = AssistantEntity(
        id = BUILT_IN_ASSISTANT_ID,
        name = BUILT_IN_ASSISTANT_NAME,
        avatarImageUrl = bundledAvatar,
    )

    @Test
    fun builtInRoleUsesTheSilhouetteEvenAfterAUserRename() {
        val portrait = "android.resource://$packageName/${R.drawable.mulin_icon_xiaomu_silhouette_monochrome}"
        assertEquals(portrait, builtInBotAvatarImageUrl(assistant, packageName))
        assertEquals(portrait, builtInBotAvatarImageUrl(assistant.copy(name = "我给助手起的名字"), packageName))
    }

    @Test
    fun anotherRoleWithTheSameNameKeepsItsAvatar() {
        val other = assistant.copy(id = "user-created")
        assertEquals(bundledAvatar, builtInBotAvatarImageUrl(other, packageName))
        val customized = other.copy(avatarImageUrl = "content://user-avatar")
        assertEquals(customized.avatarImageUrl, builtInBotAvatarImageUrl(customized, packageName))
    }

    @Test
    fun customImageAndRemovalTakePrecedenceOverTheBundledAvatar() {
        val customized = assistant.copy(avatarImageUrl = "content://user-avatar", avatarEmoji = "🎨")
        assertEquals(customized.avatarImageUrl, builtInBotAvatarImageUrl(customized, packageName))
        assertEquals("", builtInBotAvatarImageUrl(assistant.copy(avatarImageUrl = ""), packageName))
        assertEquals(
            builtInBotAvatarImageUrl(assistant, packageName),
            builtInBotAvatarImageUrl(assistant.copy(avatarEmoji = "🎨"), packageName),
        )
    }
}
