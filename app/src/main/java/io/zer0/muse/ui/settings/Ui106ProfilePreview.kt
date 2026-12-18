package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.data.UserProfile
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.theme.MuseSpacing

@Composable
internal fun Ui106ProfilePreview(profile: UserProfile, onDismiss: () -> Unit) {
    val fields = listOf(
        R.string.ux89_profile_assistant_label to profile.assistantName,
        R.string.settings_user_profile_your_name to profile.userNickName,
        R.string.settings_user_profile_bio to profile.bio,
        R.string.settings_user_profile_age to profile.age,
        R.string.settings_user_profile_city to profile.city,
        R.string.settings_user_profile_timezone to profile.timezone,
        R.string.settings_user_profile_occupation to profile.occupation,
        R.string.settings_user_profile_education to profile.educationBackground,
        R.string.settings_user_profile_profession_field to profile.professionField,
        R.string.settings_user_profile_skills to profile.skills,
        R.string.settings_user_profile_interests_label to profile.interests,
        R.string.settings_user_profile_comm_style to profile.communicationStyle,
        R.string.settings_user_profile_resp_length to profile.responseLength,
        R.string.settings_user_profile_pref_tone to profile.preferredTone,
        R.string.settings_user_profile_pref_lang to profile.preferredLanguage,
        R.string.settings_user_profile_avoid_topics to profile.avoidTopics,
    ).mapNotNull { (label, value) -> value?.takeUnless(String::isBlank)?.let { label to it } }
    MuseBottomSheet(
        onDismissRequest = onDismiss,
        headerContent = { Text(stringResource(R.string.ui106_graph_profile_preview), style = MaterialTheme.typography.titleMedium) },
    ) {
        if (fields.isEmpty()) {
            Text(stringResource(R.string.ui106_graph_profile_empty), style = MaterialTheme.typography.bodyMedium)
        }
        SelectionContainer {
            Column {
                fields.forEach { (label, value) ->
                    Column(
                        modifier = Modifier.padding(vertical = MuseSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    ) {
                        Text(
                            text = stringResource(label),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(value, style = MaterialTheme.typography.bodyLarge)
                    }
                    MuseDivider()
                }
            }
        }
        Text(
            text = stringResource(R.string.ux89_profile_usage),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = MuseSpacing.md),
        )
    }
}
