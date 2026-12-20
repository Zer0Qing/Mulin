package io.zer0.muse.ui.account

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.theme.MuseAvatarSize
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing

@Composable
internal fun Ui106AccountProfileCard(
    name: String,
    avatarUri: String?,
    busy: Boolean,
    nameMissing: Boolean,
    avatarSaving: Boolean,
    onAvatarClick: () -> Unit,
    onNameChange: (String) -> Unit,
) {
    val focusManager = LocalFocusManager.current
    CardGroup {
        content(key = "account_name_field") {
            Column(
                modifier = Modifier.padding(MusePaddings.cardInner),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.lg),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = MuseSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.lg),
                ) {
                    UserProfilePortrait(
                        name,
                        avatarUri,
                        Modifier.size(MuseAvatarSize.detail).clearAndSetSemantics {},
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
                    ) {
                        Text(
                            text = name.trim().ifEmpty { stringResource(R.string.account_default_user) },
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = stringResource(R.string.account_shared_name_disclosure),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                MuseTextField(
                    value = name,
                    onValueChange = onNameChange,
                    modifier = Modifier.fillMaxWidth().testTag("ui106_about_display_name"),
                    label = { Text(stringResource(R.string.ui106_about_display_name)) },
                    placeholder = { Text(stringResource(R.string.account_name_placeholder)) },
                    supportingText = if (nameMissing) {
                        { Text(stringResource(R.string.ui106_about_name_required)) }
                    } else {
                        null
                    },
                    isError = nameMissing,
                    enabled = !busy,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Words,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                )
            }
        }
        navigationItem(
            key = "account_avatar",
            title = stringResource(R.string.account_change_avatar),
            value = if (avatarSaving) stringResource(R.string.ui106_about_saving_avatar) else null,
            icon = MuseIcons.camera,
            enabled = !busy,
            titleMaxLines = Int.MAX_VALUE,
            modifier = Modifier
                .testTag("ui106_about_change_avatar")
                .semantics { liveRegion = LiveRegionMode.Polite },
            onClick = {
                focusManager.clearFocus()
                onAvatarClick()
            },
        )
    }
}

@Composable
internal fun Ui106AccountProfileEntry(busy: Boolean, onOpenUserProfile: () -> Unit) {
    CardGroup {
        navigationItem(
            key = "user_profile",
            title = stringResource(R.string.settings_user_profile_title),
            icon = MuseIcons.edit,
            enabled = !busy,
            titleMaxLines = Int.MAX_VALUE,
            onClick = onOpenUserProfile,
        )
    }
}
