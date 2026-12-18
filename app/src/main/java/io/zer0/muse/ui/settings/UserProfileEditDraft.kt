package io.zer0.muse.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.zer0.common.Logger
import io.zer0.muse.data.SettingsRepository.ProfileEditIdentity
import io.zer0.muse.data.SettingsRepository.ProfileEditSnapshot
import io.zer0.muse.data.SettingsRepository.ProfileEditWrite
import io.zer0.muse.data.UserProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

internal enum class UserProfileEditField(
    val read: (UserProfile) -> String?,
    val replace: (UserProfile, String?) -> UserProfile,
) {
    AssistantName(UserProfile::assistantName, { p, v -> p.copy(assistantName = v) }),
    Nickname(UserProfile::userNickName, { p, v -> p.copy(userNickName = v) }),
    Bio(UserProfile::bio, { p, v -> p.copy(bio = v) }),
    Age(UserProfile::age, { p, v -> p.copy(age = v) }),
    City(UserProfile::city, { p, v -> p.copy(city = v) }),
    Timezone(UserProfile::timezone, { p, v -> p.copy(timezone = v) }),
    Occupation(UserProfile::occupation, { p, v -> p.copy(occupation = v) }),
    Education(UserProfile::educationBackground, { p, v -> p.copy(educationBackground = v) }),
    Profession(UserProfile::professionField, { p, v -> p.copy(professionField = v) }),
    Skills(UserProfile::skills, { p, v -> p.copy(skills = v) }),
    Interests(UserProfile::interests, { p, v -> p.copy(interests = v) }),
    CommunicationStyle(UserProfile::communicationStyle, { p, v -> p.copy(communicationStyle = v) }),
    ResponseLength(UserProfile::responseLength, { p, v -> p.copy(responseLength = v) }),
    PreferredTone(UserProfile::preferredTone, { p, v -> p.copy(preferredTone = v) }),
    PreferredLanguage(UserProfile::preferredLanguage, { p, v -> p.copy(preferredLanguage = v) }),
    AvoidTopics(UserProfile::avoidTopics, { p, v -> p.copy(avoidTopics = v) }),
}

internal class UserProfileEditDraft(
    snapshots: Flow<ProfileEditSnapshot>,
    private val persist: suspend (ProfileEditIdentity, (UserProfile) -> UserProfile?) -> ProfileEditWrite,
) : ViewModel() {
    enum class Problem { ReadFailed, SaveFailed, Conflict, IdentityChanged }

    private class Edit(val original: String?, val value: String?)

    // Keep the draft in the navigation entry's memory across rotation without saving its text in a Bundle.
    private val edits = mutableStateMapOf<UserProfileEditField, Edit>()
    private var snapshot by mutableStateOf<ProfileEditSnapshot?>(null)
    private var leaving = false

    var saving by mutableStateOf(false)
        private set
    var confirmLeave by mutableStateOf(false)
        private set
    var exitPending by mutableStateOf(false)
        private set
    var problem by mutableStateOf<Problem?>(null)
        private set
    var conflicts by mutableStateOf<Set<UserProfileEditField>>(emptySet())
        private set

    val dirty: Boolean get() = edits.isNotEmpty()
    val profile: UserProfile? get() = snapshot?.profile?.let { applyEdits(it, edits) }
    val canSave: Boolean get() = snapshot != null && dirty && !saving && !leaving

    init {
        viewModelScope.launch {
            snapshots.catch {
                Logger.w("UserProfileEdit", "Could not observe the saved profile")
                if (problem == null) problem = Problem.ReadFailed
            }.collect { incoming ->
                if (!leaving && problem != Problem.IdentityChanged) {
                    val previous = snapshot
                    if (previous != null && previous.identity != incoming.identity) {
                        invalidateIdentity()
                    } else {
                        snapshot = incoming
                    }
                }
            }
        }
    }

    fun edit(field: UserProfileEditField, value: String, displayed: UserProfile) {
        if (snapshot == null || saving || leaving || confirmLeave) return
        // The field may have changed in storage since the screen last displayed it.
        val existing = edits[field]
        val original = if (existing == null) field.read(displayed) else existing.original
        val next = value.ifBlank { null }
        if (next == original?.takeUnless(String::isBlank)) {
            edits.remove(field)
            conflicts = conflicts - field
        } else {
            edits[field] = Edit(original, next)
        }
        if (problem == Problem.SaveFailed || (problem == Problem.Conflict && conflicts.isEmpty())) {
            problem = null
        }
    }

    fun requestBack() {
        if (saving || leaving) return
        if (dirty) confirmLeave = true else finish()
    }

    fun continueEditing() {
        confirmLeave = false
    }

    fun discard() {
        if (confirmLeave && !saving && !leaving) finish()
    }

    fun useSavedValuesForConflicts() {
        if (saving || leaving || problem != Problem.Conflict) return
        conflicts.forEach { edits.remove(it) }
        conflicts = emptySet()
        problem = null
    }

    fun dismissProblem() {
        if (problem == Problem.IdentityChanged) finish() else problem = null
    }

    fun save() {
        val identity = snapshot?.identity ?: return
        if (!canSave) return
        val patch = edits.toMap()
        saving = true
        confirmLeave = false
        problem = null
        conflicts = emptySet()
        viewModelScope.launch {
            try {
                var conflictingFields = emptySet<UserProfileEditField>()
                val result = persist(identity) { current ->
                    conflictingFields = patch.filter { (field, edit) ->
                        val stored = field.read(current)
                        stored != edit.original && stored != edit.value
                    }.keys
                    if (conflictingFields.isEmpty()) applyEdits(current, patch) else null
                }
                if (problem != Problem.IdentityChanged) {
                    when (result) {
                        ProfileEditWrite.Saved -> finish()
                        ProfileEditWrite.Conflict -> {
                            conflicts = conflictingFields
                            problem = Problem.Conflict
                        }
                        ProfileEditWrite.IdentityChanged -> invalidateIdentity()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Repository failures may retain input in their exception details.
                Logger.w("UserProfileEdit", "Could not save the profile")
                if (problem != Problem.IdentityChanged) problem = Problem.SaveFailed
            } finally {
                saving = false
            }
        }
    }

    fun takeExitRequest(): Boolean {
        if (!exitPending) return false
        exitPending = false
        return true
    }

    private fun invalidateIdentity() {
        clearDraft()
        problem = Problem.IdentityChanged
    }

    private fun finish() {
        clearDraft()
        leaving = true
        exitPending = true
    }

    private fun clearDraft() {
        snapshot = null
        edits.clear()
        conflicts = emptySet()
        confirmLeave = false
    }

    private fun applyEdits(base: UserProfile, patch: Map<UserProfileEditField, Edit>): UserProfile =
        patch.entries.fold(base) { current, (field, edit) -> field.replace(current, edit.value) }
}
