package io.zer0.muse.ui.settings

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import io.mockk.mockk
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.SettingsRepository.ProfileEditWrite
import io.zer0.muse.data.UserProfile
import io.zer0.muse.data.museSettingsDataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class UserProfileEditRepositoryTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private fun repository() = SettingsRepository(context, mockk(relaxed = true))

    @Test
    fun saveUsesLatestProfileAndKeepsAnExternalNicknameAndAvatar() = runBlocking {
        val settings = repository()
        settings.saveUserProfile(UserProfile(userNickName = "initial"))
        val opened = settings.userProfileEditorFlow.first()
        settings.updateUserProfile { it.copy(userNickName = "latest", avatarUri = "fixture avatar") }
        assertEquals(ProfileEditWrite.Saved, settings.updateUserProfileForEditor(opened.identity) { it.copy(city = "new city") })
        assertEquals(UserProfile(userNickName = "latest", avatarUri = "fixture avatar", city = "new city"), settings.getUserProfile())
        assertEquals("latest", settings.accountStateFlow.first().userName)
    }

    @Test
    fun logoutInvalidatesAnOpenEditorBeforeThePatchIsInvoked() = runBlocking {
        val settings = repository()
        settings.enterGuestMode()
        val opened = settings.userProfileEditorFlow.first()
        settings.logout()
        val afterLogout = context.museSettingsDataStore.data.first()
        var invoked = false
        val result = settings.updateUserProfileForEditor(opened.identity) {
            invoked = true
            it.copy(userNickName = "old draft")
        }
        assertEquals(ProfileEditWrite.IdentityChanged, result)
        assertFalse(invoked)
        assertEquals(afterLogout, context.museSettingsDataStore.data.first())
        assertFalse(settings.accountStateFlow.first().isAuthed)
    }

    @Test
    fun returningToGuestModeCannotReviveAnEditorFromThePreviousSession() = runBlocking {
        val settings = repository()
        settings.enterGuestMode()
        val opened = settings.userProfileEditorFlow.first()
        settings.logout()
        settings.enterGuestMode()
        assertTrue(settings.accountStateFlow.first().isGuestMode)
        val beforeSave = context.museSettingsDataStore.data.first()
        val result = settings.updateUserProfileForEditor(opened.identity) { it.copy(bio = "old draft") }
        assertEquals(ProfileEditWrite.IdentityChanged, result)
        assertEquals(beforeSave, context.museSettingsDataStore.data.first())
    }

    @Test
    fun conflictHasNoSideEffectsAndExplicitClearKeepsTheAccountFallback() = runBlocking {
        val settings = repository()
        settings.saveUserProfile(UserProfile(userNickName = "fixture nickname"))
        val opened = settings.userProfileEditorFlow.first()
        val before = context.museSettingsDataStore.data.first()
        assertEquals(ProfileEditWrite.Conflict, settings.updateUserProfileForEditor(opened.identity) { null })
        assertEquals(before, context.museSettingsDataStore.data.first())
        assertEquals(ProfileEditWrite.Saved, settings.updateUserProfileForEditor(opened.identity) { it.copy(userNickName = null) })
        assertNull(settings.getUserProfile().userNickName)
        assertTrue(settings.accountStateFlow.first().userName.isNotBlank())
    }

    @Test
    fun invalidStoredJsonCannotBeReplacedByAPartialSave() = runBlocking {
        val settings = repository()
        val opened = settings.userProfileEditorFlow.first()
        val key = stringPreferencesKey("user_profile_json")
        context.museSettingsDataStore.edit { it[key] = "invalid fixture" }
        val result = runCatching { settings.updateUserProfileForEditor(opened.identity) { it.copy(city = "new city") } }
        assertTrue(result.isFailure)
        assertEquals("invalid fixture", context.museSettingsDataStore.data.first()[key])
    }
}
