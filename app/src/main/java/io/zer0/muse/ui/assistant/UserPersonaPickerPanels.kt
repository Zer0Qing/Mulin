package io.zer0.muse.ui.assistant

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import io.zer0.muse.R
import io.zer0.muse.data.assistant.UserPersona
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.settings.ChevronRight
import io.zer0.muse.ui.common.settings.ConfirmDeleteDialog
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.theme.MuseSpacing

@Composable
internal fun UserPersonaPickerPanel(state: UserPersonaPickerState) {
    when (val panel = state.panel) {
        null -> Unit
        is PersonaPickerPanel.Actions -> UserPersonaActions(panel.persona, state)
        is PersonaPickerPanel.Form -> UserPersonaForm(panel.previous, state)
        is PersonaPickerPanel.Delete -> ConfirmDeleteDialog(
            title = stringResource(R.string.common_delete),
            itemName = panel.persona.name,
            consequence = stringResource(R.string.user_persona_picker_delete_consequence),
            onDismiss = state::closePanel,
            onConfirm = state::confirmDelete,
            deleting = state.busy,
            errorMessage = state.error?.let { stringResource(it.message) },
            confirmEnabled = state.error != PersonaPickerError.Conflict,
        )
    }
}

@Composable
private fun UserPersonaActions(persona: UserPersona, state: UserPersonaPickerState) {
    val edit = stringResource(R.string.common_edit)
    val editDescription = stringResource(R.string.user_persona_picker_edit_action, persona.name)
    val delete = stringResource(R.string.common_delete)
    val deleteDescription = stringResource(R.string.user_persona_picker_delete_action, persona.name)
    MuseBottomSheet(
        onDismissRequest = state::closePanel,
        paneTitle = persona.name,
        returnToBottom = true,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
            PersonaPanelTitle(persona.name)
            CardGroup {
                item(
                    onClick = { state.openForm(persona) },
                    modifier = Modifier.semantics { contentDescription = editDescription },
                    headlineContent = { Text(edit, Modifier.clearAndSetSemantics { }) },
                    trailingContent = { ChevronRight() },
                )
                item(
                    onClick = { state.openDelete(persona) },
                    modifier = Modifier.semantics { contentDescription = deleteDescription },
                    headlineContent = {
                        Text(delete, Modifier.clearAndSetSemantics { }, color = MaterialTheme.colorScheme.error)
                    },
                )
            }
            MuseCapsuleButton(
                text = stringResource(R.string.common_cancel),
                variant = IosCapsuleButtonVariant.Secondary,
                onClick = state::closePanel,
            )
        }
    }
}

@Composable
private fun UserPersonaForm(previous: UserPersona?, state: UserPersonaPickerState) {
    var name by rememberSaveable(previous?.id) { mutableStateOf(previous?.name.orEmpty()) }
    var text by rememberSaveable(previous?.id) { mutableStateOf(previous?.text.orEmpty()) }
    val title = stringResource(if (previous == null) R.string.user_persona_new else R.string.user_persona_picker_edit_title)
    val nameLabel = stringResource(R.string.common_name)
    val textLabel = stringResource(R.string.user_persona_picker_contents)
    val canSave = name.isNotBlank() && text.isNotBlank() && state.error != PersonaPickerError.Conflict
    MuseBottomSheet(
        onDismissRequest = state::closePanel,
        canRequestDismiss = { !state.busy },
        paneTitle = title,
        returnToBottom = true,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
            PersonaPanelTitle(title)
            MuseTextField(
                label = { Text(nameLabel, Modifier.clearAndSetSemantics { }) },
                fieldContentDescription = nameLabel,
                value = name,
                onValueChange = { name = it },
                enabled = !state.busy,
                maxLines = 4,
            )
            MuseTextField(
                label = { Text(textLabel, Modifier.clearAndSetSemantics { }) },
                fieldContentDescription = textLabel,
                value = text,
                onValueChange = { text = it },
                enabled = !state.busy,
                minLines = 4,
                maxLines = 6,
            )
            state.error?.let { UserPersonaPickerErrorText(it) }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MuseCapsuleButton(
                    text = stringResource(R.string.common_cancel),
                    variant = IosCapsuleButtonVariant.Secondary,
                    onClick = state::closePanel,
                    enabled = !state.busy,
                    modifier = Modifier.weight(1f),
                    labelMaxLines = 3,
                )
                MuseCapsuleButton(
                    text = stringResource(R.string.common_save),
                    onClick = { state.save(previous, name, text) },
                    enabled = canSave && !state.busy,
                    loading = state.busy,
                    modifier = Modifier.weight(1f),
                    labelMaxLines = 3,
                )
            }
        }
    }
}

@Composable
private fun PersonaPanelTitle(title: String) {
    Text(
        text = title,
        modifier = Modifier.fillMaxWidth().semantics { heading() },
        style = MaterialTheme.typography.titleMedium,
        textAlign = TextAlign.Center,
    )
}

@Composable
internal fun UserPersonaPickerErrorText(error: PersonaPickerError, modifier: Modifier = Modifier) {
    Text(
        text = stringResource(error.message),
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
    )
}
