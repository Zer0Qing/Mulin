package io.zer0.muse.miniphone.ui.roleplay

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import io.zer0.material3.MuseDropdownAnchor
import io.zer0.material3.MuseDropdownMenu
import io.zer0.material3.MuseDropdownOption
import io.zer0.muse.miniphone.R
import io.zer0.muse.miniphone.api.MpCharacter
import io.zer0.muse.miniphone.data.db.entity.MpRpScriptEntity
import io.zer0.muse.miniphone.ui.icons.MiniPhoneIcons
import io.zer0.muse.miniphone.ui.theme.MiniPhoneTheme

@Composable
internal fun RoleplayHeader(onBack: () -> Unit, onNewScript: () -> Unit) {
    val dimens = MiniPhoneTheme.dimens
    val colors = MiniPhoneTheme.colors
    val buttonBackground = MaterialTheme.colorScheme.surfaceContainer
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = dimens.pageMargin, vertical = dimens.pageMargin / 2),
        horizontalArrangement = Arrangement.spacedBy(dimens.pageMargin / 2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = onBack,
            modifier = Modifier.size(dimens.pageHeaderHeight).background(buttonBackground, CircleShape)
                .testTag(MiniPhoneRoleplayTags.BACK),
        ) {
            Icon(MiniPhoneIcons.Back, stringResource(R.string.mp_rp_back), tint = colors.textPrimary)
        }
        Text(
            text = stringResource(R.string.mp_rp_library),
            modifier = Modifier.weight(1f).semantics { heading() },
            style = MiniPhoneTheme.typography.title,
            color = colors.textPrimary,
        )
        IconButton(
            onClick = onNewScript,
            modifier = Modifier.size(dimens.pageHeaderHeight).background(buttonBackground, CircleShape)
                .testTag(MiniPhoneRoleplayTags.NEW_SCRIPT),
        ) {
            Icon(MiniPhoneIcons.Plus, stringResource(R.string.mp_rp_create_script), tint = colors.textPrimary)
        }
    }
}

@Composable
internal fun RoleplayTabs(showSaves: Boolean, focusTarget: String?, onSelect: (Boolean) -> Unit) {
    val dimens = MiniPhoneTheme.dimens
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = dimens.pageMargin).selectableGroup(),
    ) {
        RoleplayTab(
            label = stringResource(R.string.mp_rp_scripts_tab),
            tag = MiniPhoneRoleplayTags.SCRIPTS_TAB,
            selected = !showSaves,
            focusTarget = focusTarget,
            onClick = { onSelect(false) },
            modifier = Modifier.weight(1f),
        )
        RoleplayTab(
            label = stringResource(R.string.mp_rp_saves),
            tag = MiniPhoneRoleplayTags.SAVES_TAB,
            selected = showSaves,
            focusTarget = focusTarget,
            onClick = { onSelect(true) },
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun RoleplayTab(
    label: String,
    tag: String,
    selected: Boolean,
    focusTarget: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MiniPhoneTheme.colors
    val dimens = MiniPhoneTheme.dimens
    Column(
        modifier = modifier.then(roleplayFocusOnReturn(focusTarget == tag))
            .clip(MaterialTheme.shapes.small)
            .selectable(selected, role = Role.Tab, onClick = onClick)
            .heightIn(min = dimens.pageHeaderHeight)
            .testTag(tag)
            .padding(top = dimens.pageMargin / 2),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(dimens.pageMargin / 3, Alignment.CenterVertically),
    ) {
        Text(
            label,
            style = MiniPhoneTheme.typography.body,
            color = if (selected) colors.textPrimary else colors.textSecondary,
        )
        Box(
            Modifier.width(dimens.tabIcon).height(dimens.hairline * 2)
                .then(if (selected) Modifier.background(colors.textPrimary, CircleShape) else Modifier),
        )
    }
}

@Composable
internal fun RoleplayEditorDialog(
    title: String,
    body: String,
    editing: Boolean,
    busy: Boolean,
    onTitleChange: (String) -> Unit,
    onBodyChange: (String) -> Unit,
    onCommit: () -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = { if (!busy) onDismiss() }) {
        val margin = MiniPhoneTheme.dimens.pageMargin
        Surface(shape = MaterialTheme.shapes.extraLarge) {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(margin),
                verticalArrangement = Arrangement.spacedBy(margin / 2),
            ) {
                Text(
                    text = stringResource(if (editing) R.string.mp_rp_edit_script_action else R.string.mp_rp_create_script),
                    modifier = Modifier.semantics { heading() },
                    style = MiniPhoneTheme.typography.title,
                )
                OutlinedTextField(
                    value = title,
                    onValueChange = onTitleChange,
                    label = { Text(stringResource(R.string.mp_rp_script_title_hint)) },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth().testTag(MiniPhoneRoleplayTags.TITLE_INPUT),
                )
                OutlinedTextField(
                    value = body,
                    onValueChange = onBodyChange,
                    label = { Text(stringResource(R.string.mp_rp_script_body_hint)) },
                    minLines = 3,
                    maxLines = 6,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth().testTag(MiniPhoneRoleplayTags.BODY_INPUT),
                )
                RoleplayEditorActions(title, body, busy, onCommit, onDismiss)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RoleplayEditorActions(title: String, body: String, busy: Boolean, onCommit: () -> Unit, onDismiss: () -> Unit) {
    val gap = MiniPhoneTheme.dimens.pageMargin / 2
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(gap, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(gap),
    ) {
        TextButton(onClick = onDismiss, enabled = !busy, modifier = Modifier.testTag(MiniPhoneRoleplayTags.CANCEL_EDIT)) {
            Text(stringResource(R.string.mp_cancel))
        }
        Button(
            onClick = onCommit,
            enabled = !busy && title.isNotBlank() && body.isNotBlank(),
            modifier = Modifier.testTag(MiniPhoneRoleplayTags.COMMIT_SCRIPT),
        ) { Text(stringResource(R.string.mp_save)) }
    }
}

@Composable
internal fun RoleplayCard(content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MiniPhoneTheme.colors.surface,
        border = BorderStroke(MiniPhoneTheme.dimens.hairline, MiniPhoneTheme.colors.divider),
        content = content,
    )
}

@Composable
internal fun RoleplayScriptCard(
    script: MpRpScriptEntity,
    initiallyExpanded: Boolean,
    characters: List<MpCharacter>,
    saveCount: Int,
    endingCount: Int,
    restoreFocus: Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onStartRun: (String, String, String) -> Unit,
) {
    var expanded by rememberSaveable(script.id) { mutableStateOf(initiallyExpanded) }
    var selectedCharacterId by rememberSaveable(script.id, characters.firstOrNull()?.id) {
        mutableStateOf(characters.firstOrNull()?.id)
    }
    val margin = MiniPhoneTheme.dimens.pageMargin
    val colors = MiniPhoneTheme.colors
    RoleplayCard {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth().padding(end = margin / 2),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ScriptCardLabel(
                    script,
                    saveCount,
                    endingCount,
                    expanded,
                    onClick = { expanded = !expanded },
                    modifier = Modifier.weight(1f),
                )
                ScriptMenu(script, restoreFocus, onEdit, onDelete)
            }
            if (expanded) {
                HorizontalDivider(color = colors.divider)
                Text(
                    text = script.body,
                    style = MiniPhoneTheme.typography.caption,
                    color = colors.textPrimary,
                    modifier = Modifier.fillMaxWidth().padding(margin),
                )
                HorizontalDivider(color = colors.divider)
                ScriptRunActions(
                    script = script,
                    characters = characters,
                    selectedCharacterId = selectedCharacterId,
                    onPickCharacter = { selectedCharacterId = it },
                    onStartRun = onStartRun,
                )
            }
        }
    }
}

@Composable
private fun ScriptCardLabel(
    script: MpRpScriptEntity,
    saveCount: Int,
    endingCount: Int,
    expanded: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MiniPhoneTheme.colors
    val margin = MiniPhoneTheme.dimens.pageMargin
    val saves = pluralStringResource(R.plurals.mp_rp_save_count, saveCount, saveCount)
    val summary = if (endingCount == 0) {
        saves
    } else {
        stringResource(
            R.string.mp_rp_count_summary,
            saves,
            pluralStringResource(R.plurals.mp_rp_ending_count, endingCount, endingCount),
        )
    }
    val labelModifier = modifier.clip(MaterialTheme.shapes.large)
        .clickable(
            role = Role.Button,
            onClickLabel = stringResource(if (expanded) R.string.mp_chat_collapse else R.string.mp_chat_expand),
            onClick = onClick,
        )
        .heightIn(min = MiniPhoneTheme.dimens.pageHeaderHeight)
        .testTag(MiniPhoneRoleplayTags.scriptRow(script.id))
        .padding(horizontal = margin, vertical = margin / 2)
    if (expanded) {
        Column(labelModifier, verticalArrangement = Arrangement.Center) {
            ScriptTitle(script.title, expanded = true)
            Text(summary, style = MiniPhoneTheme.typography.caption, color = colors.textSecondary)
        }
    } else {
        Row(
            modifier = labelModifier,
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(margin / 2),
        ) {
            ScriptTitle(script.title, expanded = false, modifier = Modifier.weight(1f))
            Text(
                text = saves,
                style = MiniPhoneTheme.typography.caption,
                color = colors.textSecondary,
                modifier = Modifier.weight(1f, fill = false),
                textAlign = TextAlign.End,
            )
        }
    }
}

@Composable
private fun ScriptTitle(title: String, expanded: Boolean, modifier: Modifier = Modifier) {
    Text(
        text = title,
        style = MiniPhoneTheme.typography.body,
        color = MiniPhoneTheme.colors.textPrimary,
        maxLines = if (expanded) Int.MAX_VALUE else 2,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

@Composable
private fun ScriptMenu(script: MpRpScriptEntity, restoreFocus: Boolean, onEdit: () -> Unit, onDelete: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    MuseDropdownAnchor(onOpen = { expanded = true }) { open ->
        IconButton(
            onClick = open,
            modifier = roleplayFocusOnReturn(restoreFocus).size(MiniPhoneTheme.dimens.pageHeaderHeight)
                .testTag(MiniPhoneRoleplayTags.scriptMenu(script.id)),
        ) {
            Icon(
                MiniPhoneIcons.More,
                stringResource(R.string.mp_rp_script_actions, script.title),
                tint = MiniPhoneTheme.colors.textPrimary,
            )
        }
        MuseDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            MuseDropdownOption(
                text = { Text(stringResource(R.string.mp_rp_edit_script_action)) },
                onClick = {
                    expanded = false
                    onEdit()
                },
                modifier = Modifier.testTag(MiniPhoneRoleplayTags.editScript(script.id)),
            )
            MuseDropdownOption(
                text = { Text(stringResource(R.string.mp_rp_delete_script), color = MaterialTheme.colorScheme.error) },
                onClick = {
                    expanded = false
                    onDelete()
                },
                modifier = Modifier.testTag(MiniPhoneRoleplayTags.deleteScript(script.id)),
            )
        }
    }
}

@Composable
private fun ScriptRunActions(
    script: MpRpScriptEntity,
    characters: List<MpCharacter>,
    selectedCharacterId: String?,
    onPickCharacter: (String) -> Unit,
    onStartRun: (String, String, String) -> Unit,
) {
    val margin = MiniPhoneTheme.dimens.pageMargin
    val colors = MiniPhoneTheme.colors
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = margin, vertical = margin / 3),
    ) {
        if (characters.isEmpty()) {
            Text(
                text = stringResource(R.string.mp_rp_no_characters),
                style = MiniPhoneTheme.typography.caption,
                color = colors.textSecondary,
                modifier = Modifier.testTag(MiniPhoneRoleplayTags.noCharacters(script.id)),
            )
        } else if (characters.size > 1) {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()).selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(margin / 2),
            ) {
                characters.forEach { character ->
                    RoleplayChip(
                        label = character.name,
                        tag = MiniPhoneRoleplayTags.character(script.id, character.id),
                        selected = selectedCharacterId == character.id,
                        accent = false,
                    ) { onPickCharacter(character.id) }
                }
            }
        }
        Button(
            modifier = Modifier.testTag(MiniPhoneRoleplayTags.startRun(script.id)),
            enabled = characters.any { it.id == selectedCharacterId },
            colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
            onClick = { selectedCharacterId?.let { onStartRun(script.id, it, script.title) } },
        ) { Text(stringResource(R.string.mp_rp_launch_script)) }
    }
}

internal fun roleplayFocusOnReturn(restore: Boolean): Modifier = Modifier.composed {
    val requester = remember { FocusRequester() }
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(restore, windowFocused) {
        if (restore && windowFocused) {
            withFrameNanos { }
            requester.requestFocus()
        }
    }
    Modifier.focusRequester(requester)
}
