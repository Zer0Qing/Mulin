package io.zer0.muse.ui.settings

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.zer0.memory.fact.ProfileSnapshotDao
import io.zer0.memory.fact.ProfileSnapshotEntity
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.SettingsRepository.ProfileEditIdentity
import io.zer0.muse.data.SettingsRepository.ProfileEditSnapshot
import io.zer0.muse.data.SettingsRepository.ProfileEditWrite
import io.zer0.muse.data.UserProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PersonaProfileSaveTest {
    @Test
    fun explicitClearAndLatestEditPreserveAnAvatarCommittedAfterEditing() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val identity = ProfileEditIdentity(loggedIn = false, guest = true, loginAt = 0, loginMethod = "guest")
        var stored = UserProfile(userNickName = "old")
        val snapshots = MutableStateFlow(ProfileEditSnapshot(identity, stored))
        var writes = 0
        val store = androidx.lifecycle.ViewModelStore()
        val editor = UserProfileEditDraft(snapshots) { _, patch ->
            stored = requireNotNull(patch(stored))
            writes++
            ProfileEditWrite.Saved
        }
        store.put("profile", editor)
        try {
            runCurrent()
            editor.save()
            runCurrent()
            assertEquals(0, writes)
            editor.edit(UserProfileEditField.Nickname, "", requireNotNull(editor.profile))
            editor.edit(UserProfileEditField.Bio, "first", requireNotNull(editor.profile))
            editor.edit(UserProfileEditField.Bio, "final", requireNotNull(editor.profile))
            stored = stored.copy(avatarUri = "new")
            runCurrent()
            assertEquals(0, writes)
            editor.save()
            runCurrent()
            assertNull(stored.userNickName)
            assertEquals(UserProfile(bio = "final", avatarUri = "new"), stored)
            assertEquals(1, writes)
        } finally {
            store.clear()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun overrideAndRevertRequireTheActiveSpaceAndAnUpdatedRow() = runTest {
        val settings = mockk<SettingsRepository>()
        val spaces = MutableStateFlow("second")
        every { settings.currentSpaceIdFlow } returns spaces
        val dao = mockk<ProfileSnapshotDao>()
        val target = ProfileSnapshotEntity(spaceId = "second", section = "section", updatedAt = "time")
        coEvery { dao.setManualContent("main", "second", "section", "manual") } returns 1
        coEvery { dao.setManualContent("main", "second", "section", null) } returns 0
        assertTrue(saveSnapshot(settings, dao, target, "manual"))
        assertFalse(saveSnapshot(settings, dao, target, null))
        spaces.value = "default"
        assertFalse(saveSnapshot(settings, dao, target, "late"))
        coVerify(exactly = 2) { dao.setManualContent(any(), any(), any(), any()) }
    }
}
