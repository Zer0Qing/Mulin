package io.zer0.muse.data.groupchat

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class GroupParticipationStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val group = GroupChatEntity("group", "Group", memberIdsJson = "[\"assistant\"]", createdAt = 30)
    private val other = group.copy(id = "other")
    private val member = GroupMemberParticipation(200L, assignment = "Summarize decisions", paused = true)

    @Test
    fun muteAndParticipationSurviveReopenAndStayScopedToTheGroupAndMemberVersion() {
        val store = GroupParticipationStore(context)
        assertTrue(store.update(group) { it.copy(muted = true, members = mapOf("assistant" to member)) })

        val reopened = GroupParticipationStore(context)
        val loaded = reopened.read(group)
        assertTrue(loaded.muted)
        assertEquals(member, loaded.member("assistant", 200L))
        assertEquals(GroupMemberParticipation(201L), loaded.member("assistant", 201L))
        assertEquals(GroupMemberParticipation(200L), loaded.member("different", 200L))
        assertEquals(GroupParticipation(), reopened.read(other))
        assertEquals(GroupParticipation(), reopened.read(group.copy(createdAt = 31L)))
    }

    @Test
    fun resumingOneMemberPreservesRolesAndMuteUntilTheGroupIsRemoved() {
        val store = GroupParticipationStore(context)
        val second = GroupMemberParticipation(201L, "Review evidence", paused = true)
        assertTrue(store.update(group) { GroupParticipation(true, mapOf("assistant" to member, "second" to second)) })
        assertTrue(store.update(group) { current ->
            current.copy(members = current.members + ("assistant" to member.copy(paused = false)))
        })

        val after = store.read(group)
        assertTrue(after.muted)
        assertFalse(after.member("assistant", 200L).paused)
        assertEquals(member.assignment, after.member("assistant", 200L).assignment)
        assertEquals(second, after.member("second", 201L))
        store.remove(group)
        assertEquals(GroupParticipation(), GroupParticipationStore(context).read(group))
    }
}
