package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.feedback.MuseAlertDialog
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import org.koin.compose.koinInject

@Composable
fun UserProfileEditPage(onBack: () -> Unit, onOpenMemorySettings: () -> Unit) {
    val settings: SettingsRepository = koinInject()
    val draft = viewModel { UserProfileEditDraft(settings.userProfileEditorFlow, settings::updateUserProfileForEditor) }
    val profile = draft.profile
    val saving = draft.saving
    var showPreview by remember { mutableStateOf(false) }

    LaunchedEffect(draft.exitPending) {
        if (draft.takeExitRequest()) onBack()
    }

    SettingsFormScaffold(
        title = stringResource(R.string.settings_user_profile_title),
        dirty = draft.dirty,
        onSave = draft::save,
        onDismiss = onBack,
        saveEnabled = draft.canSave,
        saving = saving,
        onRequestBack = draft::requestBack,
    ) {
        if (profile == null) {
            if (draft.problem == null) item(key = "ui106_graph_profile_loading") { MuseLoadingState() }
            return@SettingsFormScaffold
        }
        item(key = "ui106_graph_profile_preview") {
            val preferences by settings.chatPreferencesFlow.collectAsStateWithLifecycle(initialValue = null)
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                CardGroup {
                    navigationItem(
                        title = stringResource(R.string.ui106_graph_profile_preview),
                        icon = MuseIcons.user,
                        enabled = !saving,
                        onClick = { showPreview = true },
                    )
                    navigationItem(
                        key = "profile_memory_settings",
                        title = stringResource(R.string.settings_memory_page_title),
                        icon = MuseIcons.brain,
                        enabled = !saving,
                        onClick = onOpenMemorySettings,
                    )
                }
                Text(
                    text = listOfNotNull(
                        preferences?.let {
                            stringResource(if (it.aboutYouProfileEnabled) R.string.settings_nav_profile_on else R.string.settings_nav_profile_off)
                        },
                        stringResource(R.string.ui106_graph_profile_model_use),
                        stringResource(R.string.settings_profile_template_scope),
                    ).joinToString("\n"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = MuseSpacing.sm),
                )
            }
        }
        item(key = "profile_appellation") {
            CardGroup(title = { Text(stringResource(R.string.settings_user_profile_appellation)) }) {
                content(key = "appellation_fields") {
                    Column(
                        modifier = Modifier.padding(MusePaddings.cardInner),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                    ) {
                        ProfileEditTextField(
                            value = profile.assistantName ?: "",
                            onValueChange = { value -> draft.edit(UserProfileEditField.AssistantName, value, profile) },
                            enabled = !saving,
                            label = { Text(stringResource(R.string.ux89_profile_assistant_label)) },
                            placeholder = { Text(stringResource(R.string.settings_user_profile_assistant_name_hint)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        ProfileEditTextField(
                            value = profile.userNickName ?: "",
                            onValueChange = { value -> draft.edit(UserProfileEditField.Nickname, value, profile) },
                            enabled = !saving,
                            label = { Text(stringResource(R.string.settings_user_profile_your_name)) },
                            placeholder = { Text(stringResource(R.string.settings_user_profile_your_name_hint)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }

        item(key = "profile_basic_info") {
            CardGroup(title = { Text(stringResource(R.string.settings_user_profile_basic_info)) }) {
                content(key = "basic_info_fields") {
                    Column(
                        modifier = Modifier.padding(MusePaddings.cardInner),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                    ) {
                        ProfileEditTextField(
                            value = profile.bio ?: "",
                            onValueChange = { value -> draft.edit(UserProfileEditField.Bio, value, profile) },
                            enabled = !saving,
                            label = { Text(stringResource(R.string.settings_user_profile_bio)) },
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 2,
                        )
                        ProfileEditTextField(
                            value = profile.age ?: "",
                            onValueChange = { value -> draft.edit(UserProfileEditField.Age, value.filter(Char::isDigit), profile) },
                            enabled = !saving,
                            label = { Text(stringResource(R.string.settings_user_profile_age)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        ProfileEditTextField(
                            value = profile.city ?: "",
                            onValueChange = { value -> draft.edit(UserProfileEditField.City, value, profile) },
                            enabled = !saving,
                            label = { Text(stringResource(R.string.settings_user_profile_city)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        ProfileEditTextField(
                            value = profile.timezone ?: "",
                            onValueChange = { value -> draft.edit(UserProfileEditField.Timezone, value, profile) },
                            enabled = !saving,
                            label = { Text(stringResource(R.string.settings_user_profile_timezone)) },
                            placeholder = { Text(stringResource(R.string.settings_user_profile_timezone_hint)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }

        item(key = "profile_background") {
            CardGroup(title = { Text(stringResource(R.string.settings_user_profile_background)) }) {
                content(key = "background_fields") {
                    Column(
                        modifier = Modifier.padding(MusePaddings.cardInner),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                    ) {
                        ProfileEditTextField(
                            value = profile.occupation ?: "",
                            onValueChange = { value -> draft.edit(UserProfileEditField.Occupation, value, profile) },
                            enabled = !saving,
                            label = { Text(stringResource(R.string.settings_user_profile_occupation)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        ProfileEditTextField(
                            value = profile.educationBackground ?: "",
                            onValueChange = { value -> draft.edit(UserProfileEditField.Education, value, profile) },
                            enabled = !saving,
                            label = { Text(stringResource(R.string.settings_user_profile_education)) },
                            placeholder = { Text(stringResource(R.string.settings_user_profile_education_hint)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        ProfileEditTextField(
                            value = profile.professionField ?: "",
                            onValueChange = { value -> draft.edit(UserProfileEditField.Profession, value, profile) },
                            enabled = !saving,
                            label = { Text(stringResource(R.string.settings_user_profile_profession_field)) },
                            placeholder = { Text(stringResource(R.string.settings_user_profile_profession_field_hint)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        ProfileEditTextField(
                            value = profile.skills ?: "",
                            onValueChange = { value -> draft.edit(UserProfileEditField.Skills, value, profile) },
                            enabled = !saving,
                            label = { Text(stringResource(R.string.settings_user_profile_skills)) },
                            placeholder = { Text(stringResource(R.string.settings_user_profile_skills_hint)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        ProfileEditTextField(
                            value = profile.interests ?: "",
                            onValueChange = { value -> draft.edit(UserProfileEditField.Interests, value, profile) },
                            enabled = !saving,
                            label = { Text(stringResource(R.string.settings_user_profile_interests_label)) },
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 2,
                        )
                    }
                }
            }
        }

        item(key = "profile_communication") {
            CardGroup(title = { Text(stringResource(R.string.settings_user_profile_communication)) }) {
                content(key = "communication_fields") {
                    Column(
                        modifier = Modifier.padding(MusePaddings.cardInner),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                    ) {
                        ProfileEditTextField(
                            value = profile.communicationStyle ?: "",
                            onValueChange = { value -> draft.edit(UserProfileEditField.CommunicationStyle, value, profile) },
                            enabled = !saving,
                            label = { Text(stringResource(R.string.settings_user_profile_comm_style)) },
                            placeholder = { Text(stringResource(R.string.settings_user_profile_comm_style_hint)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        ProfileEditTextField(
                            value = profile.responseLength ?: "",
                            onValueChange = { value -> draft.edit(UserProfileEditField.ResponseLength, value, profile) },
                            enabled = !saving,
                            label = { Text(stringResource(R.string.settings_user_profile_resp_length)) },
                            placeholder = { Text(stringResource(R.string.settings_user_profile_resp_length_hint)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        ProfileEditTextField(
                            value = profile.preferredTone ?: "",
                            onValueChange = { value -> draft.edit(UserProfileEditField.PreferredTone, value, profile) },
                            enabled = !saving,
                            label = { Text(stringResource(R.string.settings_user_profile_pref_tone)) },
                            placeholder = { Text(stringResource(R.string.settings_user_profile_pref_tone_hint)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        ProfileEditTextField(
                            value = profile.preferredLanguage ?: "",
                            onValueChange = { value -> draft.edit(UserProfileEditField.PreferredLanguage, value, profile) },
                            enabled = !saving,
                            label = { Text(stringResource(R.string.settings_user_profile_pref_lang)) },
                            placeholder = { Text(stringResource(R.string.settings_user_profile_pref_lang_hint)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }

        item(key = "profile_boundaries") {
            CardGroup(title = { Text(stringResource(R.string.settings_user_profile_boundaries)) }) {
                content(key = "boundaries_fields") {
                    Column(
                        modifier = Modifier.padding(MusePaddings.cardInner),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                    ) {
                        ProfileEditTextField(
                            value = profile.avoidTopics ?: "",
                            onValueChange = { value -> draft.edit(UserProfileEditField.AvoidTopics, value, profile) },
                            enabled = !saving,
                            label = { Text(stringResource(R.string.settings_user_profile_avoid_topics)) },
                            placeholder = { Text(stringResource(R.string.settings_user_profile_avoid_topics_hint)) },
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 2,
                        )
                    }
                }
            }
        }

        item(key = "profile_snapshots") { ProfileSnapshotSection() }

        item(key = "profile_spacer") { Spacer(Modifier.height(MusePaddings.screen)) }
    }

    if (showPreview && profile != null) {
        Ui106ProfilePreview(profile = profile, onDismiss = { showPreview = false })
    }

    if (draft.confirmLeave) {
        ProfileEditLeaveDialog(draft)
    }
    val problem = draft.problem
    if (problem != null && !draft.confirmLeave && !draft.exitPending) {
        ProfileEditProblemDialog(problem, draft)
    }
}

@Composable
private fun ProfileEditTextField(
    value: String,
    onValueChange: (String) -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    label: @Composable () -> Unit,
    placeholder: @Composable (() -> Unit)? = null,
    singleLine: Boolean = false,
    minLines: Int = 1,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
) {
    // The text field's internal value must also stay out of Android saved state.
    CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
        MuseTextField(
            value = value,
            onValueChange = onValueChange,
            enabled = enabled,
            modifier = modifier,
            label = label,
            placeholder = placeholder,
            singleLine = singleLine,
            minLines = minLines,
            keyboardOptions = keyboardOptions,
        )
    }
}

@Composable
private fun ProfileEditLeaveDialog(draft: UserProfileEditDraft) {
    MuseDialog(
        onDismissRequest = draft::continueEditing,
        title = stringResource(R.string.ux89_profile_leave_title),
        confirmText = stringResource(R.string.common_save),
        onConfirm = draft::save,
        dismissText = stringResource(R.string.ux89_profile_continue),
        onDismiss = draft::continueEditing,
        content = {
            MuseListItem(
                onClick = draft::discard,
                headlineContent = {
                    Text(
                        text = stringResource(R.string.settings_unsaved_discard),
                        color = MaterialTheme.colorScheme.error,
                    )
                },
            )
        },
    )
}

@Composable
private fun ProfileEditProblemDialog(problem: UserProfileEditDraft.Problem, draft: UserProfileEditDraft) {
    when (problem) {
        UserProfileEditDraft.Problem.ReadFailed -> MuseAlertDialog(
            onDismissRequest = draft::dismissProblem,
            message = stringResource(R.string.ux89_profile_read_failed),
        )
        UserProfileEditDraft.Problem.SaveFailed -> MuseDialog(
            onDismissRequest = draft::dismissProblem,
            content = { Text(stringResource(R.string.ux89_profile_save_failed)) },
            confirmText = stringResource(R.string.common_retry),
            onConfirm = draft::save,
            dismissText = stringResource(R.string.ux89_profile_continue),
        )
        UserProfileEditDraft.Problem.Conflict -> MuseDialog(
            onDismissRequest = draft::dismissProblem,
            title = stringResource(R.string.ux89_profile_conflict_title),
            content = { Text(stringResource(R.string.ux89_profile_conflict_message)) },
            confirmText = stringResource(R.string.ux89_profile_conflict_use_saved),
            onConfirm = draft::useSavedValuesForConflicts,
            dismissText = stringResource(R.string.ux89_profile_continue),
        )
        UserProfileEditDraft.Problem.IdentityChanged -> MuseAlertDialog(
            onDismissRequest = draft::dismissProblem,
            message = stringResource(R.string.ux89_profile_identity_changed),
        )
    }
}
