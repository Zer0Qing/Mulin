package io.zer0.muse.ui.assistant

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.Result
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRegex
import io.zer0.muse.data.assistant.AssistantRegexEdit
import io.zer0.muse.data.assistant.AssistantRegexWrite
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.transformer.RegexPreview
import io.zer0.muse.transformer.RegexRuleError
import io.zer0.muse.transformer.RegexRulePreview
import io.zer0.muse.transformer.RegexTransformer
import io.zer0.muse.transformer.validateRegexRule
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseActionSheetRow
import io.zer0.muse.ui.common.form.MuseAnchoredMenu
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseChip
import io.zer0.muse.ui.common.form.MuseChipRole
import io.zer0.muse.ui.common.form.MuseSwitch
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

private data class RegexSelection(val rule: AssistantRegex, val generation: Long, val adding: Boolean = false)

@Composable
internal fun AssistantRegexRulesSection(assistant: AssistantEntity, scope: CoroutineScope) {
    val repo = koinInject<AssistantRepository>()
    val resources = LocalResources.current
    val rules = remember(assistant.regexRulesJson) {
        resultOf { RegexTransformer.decodeRules(assistant.regexRulesJson) }
            .getOrNull()?.takeIf { it.distinctBy(AssistantRegex::id).size == it.size }
    }
    var editing by remember(assistant.id) { mutableStateOf<RegexSelection?>(null) }
    var deleting by remember(assistant.id) { mutableStateOf<RegexSelection?>(null) }
    var writing by remember(assistant.id) { mutableStateOf(false) }

    fun write(edit: AssistantRegexEdit, generation: Long, onSaved: () -> Unit = {}) {
        if (writing) return
        writing = true
        scope.launch(Dispatchers.Main.immediate) {
            try {
                when (val result = resultOf { repo.editRegexRule(assistant.id, edit, generation) }) {
                    is Result.Success -> when (result.data) {
                        AssistantRegexWrite.SAVED -> onSaved()
                        AssistantRegexWrite.STALE -> MuseToast.show(resources.getString(R.string.assistant_regex_rule_changed))
                        AssistantRegexWrite.UNREADABLE -> MuseToast.show(resources.getString(R.string.assistant_regex_unreadable))
                    }
                    is Result.Error -> {
                        Logger.w("AssistantRegex", "Could not save the regex rule", result.throwable)
                        MuseToast.show(resources.getString(R.string.common_save_failed))
                    }
                }
            } finally {
                writing = false
            }
        }
    }

    CardGroup(title = { Text(stringResource(R.string.assistant_detail_regex_title)) }) {
        if (rules == null) {
            item(headlineContent = { Text(stringResource(R.string.assistant_regex_unreadable)) })
            return@CardGroup
        }
        rules.forEach { rule ->
            val open = { editing = RegexSelection(rule, ProcessWriteGate.generation) }
            item(
                key = rule.id,
                onClick = if (writing) null else open,
                headlineContent = { Text(rule.displayName(), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                supportingContent = {
                    val destination =
                        stringResource(if (rule.visualOnly) R.string.assistant_regex_chat_display else R.string.assistant_regex_model_input)
                    val role = stringResource(regexScopeLabel(rule.affectingScope))
                    val replacement = rule.replaceString.ifEmpty { stringResource(R.string.assistant_regex_remove_matches) }
                    Column {
                        Text("$role · $destination")
                        Text("${rule.findRegex} → $replacement", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
                trailingContent = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MuseSwitch(
                            checked = rule.enabled,
                            contentDescription = stringResource(R.string.assistant_regex_toggle, rule.displayName()),
                            onCheckedChange = if (writing) {
                                null
                            } else {
                                { enabled ->
                                    write(AssistantRegexEdit.Change(rule, rule.copy(enabled = enabled)), ProcessWriteGate.generation)
                                }
                            },
                        )
                        RegexRuleMenu(rule, enabled = !writing, onEdit = open) {
                            deleting = RegexSelection(rule, ProcessWriteGate.generation)
                        }
                    }
                },
            )
        }
        if (rules.isEmpty()) item(headlineContent = { Text(stringResource(R.string.assistant_regex_empty)) })
        item(
            onClick = if (writing) {
                null
            } else {
                { editing = RegexSelection(AssistantRegex(), ProcessWriteGate.generation, adding = true) }
            },
            headlineContent = { Text(stringResource(R.string.assistant_detail_regex_add), color = MaterialTheme.colorScheme.primary) },
        )
    }

    editing?.let { selection ->
        RegexRuleEditor(selection, writing, onDismiss = { if (!writing) editing = null }) { rule ->
            val edit = if (selection.adding) AssistantRegexEdit.Add(rule) else AssistantRegexEdit.Change(selection.rule, rule)
            write(edit, selection.generation) { editing = null }
        }
    }
    deleting?.let { selection ->
        MuseDialog(
            title = stringResource(R.string.assistant_regex_delete_title),
            content = { Text(selection.rule.displayName(), maxLines = 3, overflow = TextOverflow.Ellipsis) },
            onDismissRequest = { if (!writing) deleting = null },
            confirmText = stringResource(R.string.common_delete),
            confirmEnabled = !writing,
            destructive = true,
            onConfirm = { write(AssistantRegexEdit.Delete(selection.rule), selection.generation) { deleting = null } },
        )
    }
}

@Composable
private fun RegexRuleMenu(rule: AssistantRegex, enabled: Boolean, onEdit: () -> Unit, onDelete: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        MuseTactileButton(
            icon = MuseIcons.moreVertical,
            contentDescription = stringResource(R.string.assistant_regex_more, rule.displayName()),
            enabled = enabled,
            onClick = { expanded = true },
        )
        MuseAnchoredMenu(expanded = expanded, onDismissRequest = { expanded = false }, alignEnd = true) {
            MuseActionSheetRow(text = stringResource(R.string.common_edit), icon = MuseIcons.robot) {
                expanded = false
                onEdit()
            }
            MuseActionSheetRow(
                text = stringResource(R.string.common_delete),
                icon = MuseIcons.trash,
                contentColor = MaterialTheme.colorScheme.error,
            ) {
                expanded = false
                onDelete()
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RegexRuleEditor(selection: RegexSelection, writing: Boolean, onDismiss: () -> Unit, onSave: (AssistantRegex) -> Unit) {
    val initial = selection.rule
    var name by rememberSaveable(initial.id) { mutableStateOf(initial.name) }
    var pattern by rememberSaveable(initial.id) { mutableStateOf(initial.findRegex) }
    var replacement by rememberSaveable(initial.id) { mutableStateOf(initial.replaceString) }
    var role by rememberSaveable(initial.id) { mutableStateOf(initial.affectingScope) }
    var visualOnly by rememberSaveable(initial.id) { mutableStateOf(initial.visualOnly) }
    var enabled by rememberSaveable(initial.id) { mutableStateOf(initial.enabled) }
    var showSample by rememberSaveable(initial.id) { mutableStateOf(false) }
    var sample by rememberSaveable(initial.id) { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val validation = remember(pattern, replacement) { validateRegexRule(pattern, replacement) }
    val preview = remember(pattern, replacement, sample) { mutableStateOf<RegexPreview?>(null) }
    val previewRunning = remember(pattern, replacement, sample) { mutableStateOf(false) }
    val replacementRejected = remember(pattern, replacement) { mutableStateOf(false) }
    val draft = initial.copy(
        name = name.trim(),
        findRegex = pattern,
        replaceString = replacement,
        affectingScope = role,
        visualOnly = visualOnly,
        enabled = enabled,
    )
    if (showSample) {
        MuseDialog(
            title = stringResource(R.string.assistant_regex_open_preview),
            onDismissRequest = { showSample = false },
            dismissText = stringResource(R.string.action_back),
            confirmText = stringResource(R.string.assistant_regex_run_preview),
            confirmEnabled = validation == null && !previewRunning.value,
            onConfirm = {
                focus.clearFocus()
                previewRunning.value = true
                scope.launch(Dispatchers.Main.immediate) {
                    try {
                        val result = RegexRulePreview.sample(draft, sample)
                        if (result is RegexPreview.Invalid && result.error == RegexRuleError.INVALID_REPLACEMENT) {
                            replacementRejected.value = true
                        }
                        preview.value = result
                    } finally {
                        previewRunning.value = false
                    }
                }
            },
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.md)) {
                    MuseTextField(
                        sample,
                        { sample = it },
                        label = { Text(stringResource(R.string.assistant_regex_sample)) },
                        minLines = 2,
                        maxLines = 4,
                    )
                    RegexPreviewResult(preview.value)
                }
            },
        )
        return
    }
    MuseDialog(
        title = stringResource(if (selection.adding) R.string.assistant_detail_regex_add else R.string.assistant_detail_regex_edit_title),
        onDismissRequest = onDismiss,
        confirmText = stringResource(R.string.common_save),
        confirmEnabled = !writing && !previewRunning.value && validation == null && !replacementRejected.value,
        onConfirm = { onSave(draft) },
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.md)) {
                MuseTextField(
                    name,
                    { name = it },
                    label = { Text(stringResource(R.string.assistant_detail_regex_name_label)) },
                    singleLine = true,
                )
                MuseTextField(
                    value = pattern,
                    onValueChange = { pattern = it },
                    label = { Text(stringResource(R.string.assistant_detail_regex_find_label)) },
                    placeholder = { Text(stringResource(R.string.assistant_detail_regex_find_hint)) },
                    isError = validation == RegexRuleError.INVALID_PATTERN,
                    supportingText = if (validation == RegexRuleError.INVALID_PATTERN) {
                        { Text(stringResource(R.string.assistant_detail_regex_invalid)) }
                    } else {
                        null
                    },
                    singleLine = true,
                )
                val invalidReplacement = validation == RegexRuleError.INVALID_REPLACEMENT || replacementRejected.value
                MuseTextField(
                    value = replacement,
                    onValueChange = { replacement = it },
                    label = { Text(stringResource(R.string.assistant_detail_regex_replace_label)) },
                    supportingText = {
                        Text(
                            stringResource(
                                if (invalidReplacement) R.string.assistant_regex_replacement_invalid else R.string.assistant_regex_replacement_hint,
                            ),
                        )
                    },
                    isError = invalidReplacement,
                    singleLine = true,
                )
                MuseCapsuleButton(
                    text = stringResource(R.string.assistant_regex_open_preview),
                    enabled = validation == null,
                    onClick = {
                        focus.clearFocus()
                        showSample = true
                    },
                    variant = IosCapsuleButtonVariant.Secondary,
                    fillWidth = false,
                )
                Text(stringResource(R.string.assistant_detail_regex_scope_label), style = MaterialTheme.typography.labelLarge)
                FlowRow(
                    modifier = Modifier.selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    listOf("both", "user", "assistant").forEach { option ->
                        MuseChip(
                            chipRole = MuseChipRole.RadioButton,
                            selected = role == option,
                            onClick = { role = option },
                            label = stringResource(regexScopeLabel(option)),
                        )
                    }
                }
                RegexEditorToggle(stringResource(R.string.assistant_regex_chat_display), visualOnly) { visualOnly = it }
                RegexEditorToggle(stringResource(R.string.common_enable), enabled) { enabled = it }
            }
        },
    )
}

@Composable
private fun RegexPreviewResult(result: RegexPreview?) {
    when (result) {
        is RegexPreview.Replaced -> if (result.matches == 0) {
            Text(stringResource(R.string.assistant_regex_no_match))
        } else {
            Text(stringResource(R.string.assistant_regex_preview_result), style = MaterialTheme.typography.labelLarge)
            Text(result.text.ifEmpty { stringResource(R.string.assistant_regex_empty_result) })
        }
        RegexPreview.LimitReached -> Text(stringResource(R.string.assistant_regex_preview_limit))
        is RegexPreview.Invalid -> Text(stringResource(R.string.assistant_regex_replacement_invalid))
        null -> Unit
    }
}

@Composable
private fun RegexEditorToggle(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        Text(label, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
        MuseSwitch(checked = checked, contentDescription = label, onCheckedChange = onCheckedChange)
    }
}

private fun AssistantRegex.displayName() = name.ifBlank { findRegex }

private fun regexScopeLabel(scope: String): Int = when (scope) {
    "user" -> R.string.assistant_detail_regex_scope_user
    "assistant" -> R.string.assistant_detail_regex_scope_assistant
    else -> R.string.assistant_detail_regex_scope_both
}
