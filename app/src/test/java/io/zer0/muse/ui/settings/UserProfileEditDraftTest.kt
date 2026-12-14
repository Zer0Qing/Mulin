package io.zer0.muse.ui.settings

import androidx.lifecycle.ViewModelStore
import io.zer0.muse.data.SettingsRepository.ProfileEditIdentity
import io.zer0.muse.data.SettingsRepository.ProfileEditSnapshot
import io.zer0.muse.data.SettingsRepository.ProfileEditWrite
import io.zer0.muse.data.UserProfile
import io.zer0.muse.ui.settings.UserProfileEditDraft.Problem
import io.zer0.muse.ui.settings.UserProfileEditField.Bio
import io.zer0.muse.ui.settings.UserProfileEditField.City
import io.zer0.muse.ui.settings.UserProfileEditField.Nickname
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class UserProfileEditDraftTest {
    @Test
    fun pauseAndContinueEditingNeverWriteThenDiscardLeavesWithoutWriting() = withEditor { fixture ->
        val editor = fixture.editor
        fixture.edit(Bio, "draft")
        advanceTimeBy(2_000)
        editor.requestBack()
        assertTrue(editor.confirmLeave)
        editor.continueEditing()
        assertFalse(editor.confirmLeave)
        assertEquals("draft", editor.profile?.bio)
        editor.requestBack()
        editor.discard()
        editor.discard()
        runCurrent()
        assertEquals(0, fixture.attempts)
        assertTrue(editor.takeExitRequest())
        assertFalse(editor.takeExitRequest())
        assertNull(editor.profile)
    }

    @Test
    fun typingBackToOriginalLetsBackExitImmediately() = withEditor { fixture ->
        fixture.edit(City, "another")
        fixture.edit(City, "initial city")
        fixture.editor.requestBack()
        assertFalse(fixture.editor.confirmLeave)
        assertTrue(fixture.editor.takeExitRequest())
        assertEquals(0, fixture.attempts)
    }

    @Test
    fun navigationEntryRetentionKeepsDirtyDraftAndDialogWithoutAWrite() = withEditor { fixture ->
        fixture.edit(City, "draft city")
        fixture.editor.requestBack()
        val reattachedEditor = fixture.store["profile"]
        assertTrue(reattachedEditor === fixture.editor)
        assertTrue(fixture.editor.confirmLeave)
        assertEquals("draft city", fixture.editor.profile?.city)
        assertEquals(0, fixture.attempts)
    }

    @Test
    fun clearingNavigationEntryDoesNotWriteAndNewEditorReadsOnlySavedValues() = withEditor { fixture ->
        fixture.edit(Bio, "unfinished")
        fixture.store.clear()
        runCurrent()
        val reopened = fixture.createEditor()
        runCurrent()
        assertNull(reopened.profile?.bio)
        assertFalse(reopened.dirty)
        assertEquals(0, fixture.attempts)
    }

    @Test
    fun saveFromBackConfirmationUpdatesEditedFieldsAndPreservesConcurrentAvatarAndName() = withEditor { fixture ->
        fixture.edit(City, "draft city")
        fixture.editor.requestBack()
        fixture.externalUpdate { it.copy(avatarUri = "new avatar", userNickName = "new nickname", bio = "new bio") }
        fixture.editor.save()
        runCurrent()
        assertEquals(
            UserProfile(userNickName = "new nickname", avatarUri = "new avatar", city = "draft city", bio = "new bio"),
            fixture.stored.profile,
        )
        assertEquals(1, fixture.writes)
        assertTrue(fixture.editor.takeExitRequest())
    }

    @Test
    fun clearingNicknameWritesAnExplicitNullWithoutChangingOtherFields() = withEditor { fixture ->
        fixture.edit(Nickname, " ")
        fixture.editor.save()
        runCurrent()
        assertNull(fixture.stored.profile.userNickName)
        assertEquals("original avatar", fixture.stored.profile.avatarUri)
        assertEquals(1, fixture.writes)
    }

    @Test
    fun sameFieldConflictWritesNothingAndKeepingSavedValuePreservesOtherDraftEdits() = withEditor { fixture ->
        fixture.edit(Nickname, "draft nickname")
        fixture.edit(Bio, "draft bio")
        fixture.externalUpdate { it.copy(userNickName = "external nickname") }
        fixture.editor.save()
        runCurrent()
        assertEquals(Problem.Conflict, fixture.editor.problem)
        assertEquals(setOf(Nickname), fixture.editor.conflicts)
        assertEquals(0, fixture.writes)
        assertEquals("draft nickname", fixture.editor.profile?.userNickName)
        assertEquals("external nickname", fixture.stored.profile.userNickName)
        fixture.editor.useSavedValuesForConflicts()
        assertEquals("external nickname", fixture.editor.profile?.userNickName)
        assertEquals("draft bio", fixture.editor.profile?.bio)
        fixture.editor.save()
        runCurrent()
        assertEquals("external nickname", fixture.stored.profile.userNickName)
        assertEquals("draft bio", fixture.stored.profile.bio)
        assertEquals(1, fixture.writes)
    }

    @Test
    fun staleDisplayedValueCannotOverwriteAnUpdateObservedBeforeRecomposition() = withEditor { fixture ->
        val displayed = requireNotNull(fixture.editor.profile)
        fixture.externalUpdate { it.copy(city = "external city") }
        runCurrent()
        fixture.editor.edit(City, "draft city", displayed)
        fixture.editor.save()
        runCurrent()
        assertEquals(Problem.Conflict, fixture.editor.problem)
        assertEquals("external city", fixture.stored.profile.city)
        assertEquals(0, fixture.writes)
    }

    @Test
    fun alreadySavedValueCompletesWithoutAnotherWrite() = withEditor { fixture ->
        fixture.edit(City, "agreed city")
        fixture.externalUpdate { it.copy(city = "agreed city") }
        fixture.editor.save()
        runCurrent()
        assertEquals(1, fixture.attempts)
        assertEquals(0, fixture.writes)
        assertTrue(fixture.editor.takeExitRequest())
    }

    @Test
    fun failedSaveRetainsDraftAndRetryCanSucceed() = withEditor { fixture ->
        fixture.fail = true
        fixture.edit(Bio, "retained draft")
        fixture.editor.save()
        runCurrent()
        assertEquals(Problem.SaveFailed, fixture.editor.problem)
        assertEquals("retained draft", fixture.editor.profile?.bio)
        assertFalse(fixture.editor.takeExitRequest())
        assertEquals(0, fixture.writes)
        fixture.fail = false
        fixture.editor.save()
        runCurrent()
        assertEquals("retained draft", fixture.stored.profile.bio)
        assertEquals(1, fixture.writes)
        assertTrue(fixture.editor.takeExitRequest())
    }

    @Test
    fun rapidSaveAndBackDuringAnInFlightWriteAreIgnored() = withEditor { fixture ->
        val release = CompletableDeferred<Unit>()
        fixture.beforeWrite = { release.await() }
        fixture.edit(Bio, "once")
        fixture.editor.save()
        fixture.editor.save()
        runCurrent()
        assertTrue(fixture.editor.saving)
        fixture.editor.requestBack()
        fixture.editor.discard()
        fixture.editor.save()
        assertFalse(fixture.editor.confirmLeave)
        assertFalse(fixture.editor.takeExitRequest())
        release.complete(Unit)
        runCurrent()
        fixture.editor.save()
        assertEquals(1, fixture.attempts)
        assertEquals(1, fixture.writes)
        assertTrue(fixture.editor.takeExitRequest())
    }

    @Test
    fun identityChangeWhileSavingIsRejectedEvenBeforeTheObserverNotices() = withEditor { fixture ->
        fixture.edit(Bio, "old identity draft")
        fixture.beforeWrite = { fixture.changeIdentity(publish = false) }
        fixture.editor.save()
        runCurrent()
        assertEquals(Problem.IdentityChanged, fixture.editor.problem)
        assertFalse(fixture.editor.canSave)
        assertNull(fixture.editor.profile)
        assertEquals(0, fixture.writes)
        assertEquals("other account", fixture.stored.profile.userNickName)
    }

    @Test
    fun observedIdentityChangeClearsDraftAndDismissesBackConfirmation() = withEditor { fixture ->
        fixture.edit(Bio, "old identity draft")
        fixture.editor.requestBack()
        fixture.changeIdentity()
        runCurrent()
        assertEquals(Problem.IdentityChanged, fixture.editor.problem)
        assertFalse(fixture.editor.confirmLeave)
        assertFalse(fixture.editor.dirty)
        assertNull(fixture.editor.profile)
        fixture.editor.save()
        assertEquals(0, fixture.attempts)
        fixture.editor.dismissProblem()
        assertTrue(fixture.editor.takeExitRequest())
    }

    private fun withEditor(block: suspend TestScope.(Fixture) -> Unit) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val fixture = Fixture()
        try {
            runCurrent()
            block(fixture)
        } finally {
            fixture.store.clear()
            Dispatchers.resetMain()
        }
    }

    private class Fixture {
        var stored = ProfileEditSnapshot(
            ProfileEditIdentity(loggedIn = true, guest = false, loginAt = 1, loginMethod = "test"),
            UserProfile(userNickName = "original nickname", avatarUri = "original avatar", city = "initial city"),
        )
        private val snapshots = MutableStateFlow(stored)
        val store = ViewModelStore()
        val editor = createEditor()
        var attempts = 0
        var writes = 0
        var fail = false
        var beforeWrite: suspend () -> Unit = {}

        fun createEditor(): UserProfileEditDraft = UserProfileEditDraft(snapshots, ::persist).also { store.put("profile", it) }

        fun edit(field: UserProfileEditField, value: String) {
            editor.edit(field, value, requireNotNull(editor.profile))
        }

        fun externalUpdate(change: (UserProfile) -> UserProfile) {
            stored = ProfileEditSnapshot(stored.identity, change(stored.profile))
            snapshots.value = stored
        }

        fun changeIdentity(publish: Boolean = true) {
            stored = ProfileEditSnapshot(stored.identity.copy(loginAt = 2), UserProfile(userNickName = "other account"))
            if (publish) snapshots.value = stored
        }

        private suspend fun persist(identity: ProfileEditIdentity, change: (UserProfile) -> UserProfile?): ProfileEditWrite {
            attempts++
            beforeWrite()
            if (fail) throw IOException("fixture")
            if (stored.identity != identity) return ProfileEditWrite.IdentityChanged
            val updated = change(stored.profile) ?: return ProfileEditWrite.Conflict
            if (updated != stored.profile) {
                externalUpdate { updated }
                writes++
            }
            return ProfileEditWrite.Saved
        }
    }
}
