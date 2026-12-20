package io.zer0.muse.ui.assistant

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.Result
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.assistant.AssistantTextChange
import io.zer0.muse.data.assistant.AssistantTextField
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.settings.SettingsFormScaffold
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

internal enum class AssistantTextSection(val fields: List<AssistantTextField>) {
    BASIC(
        listOf(
            AssistantTextField.NAME,
            AssistantTextField.AVATAR,
            AssistantTextField.SUMMARY,
        ),
    ),
    PROMPT(
        listOf(
            AssistantTextField.PERSONA,
            AssistantTextField.THINKING,
            AssistantTextField.SYSTEM_PROMPT,
            AssistantTextField.MESSAGE_TEMPLATE,
            AssistantTextField.PRESET_MESSAGES,
        ),
    ),
    ADVANCED(
        listOf(
            AssistantTextField.TOP_P,
            AssistantTextField.MAX_TOKENS,
            AssistantTextField.HEADERS,
            AssistantTextField.BODY,
            AssistantTextField.TAGS,
        ),
    ),
}

internal class AssistantTextDraft(assistant: AssistantEntity, section: AssistantTextSection) : ViewModel() {
    private data class Entry(val stored: String, val initial: String, val draft: String = initial) {
        val dirty: Boolean get() = initial != draft
    }

    private val assistantId = assistant.id
    private var entries by mutableStateOf(section.fields.associateWith { it.from(assistant) })
    private var generation = ProcessWriteGate.generation
    var saving by mutableStateOf(false)
        private set
    var saved by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    var rejected by mutableStateOf(false)
        private set
    private val changes by derivedStateOf {
        entries.filterValues(Entry::dirty).map { (field, entry) -> AssistantTextChange(field, entry.stored, entry.draft) }
    }
    private val invalidFields by derivedStateOf {
        changes.filter { it.field.normalize(it.draft) == null }.mapTo(mutableSetOf(), AssistantTextChange::field)
    }
    val dirty: Boolean get() = entries.values.any { it.dirty }

    fun text(field: AssistantTextField): String = entries.getValue(field).draft

    fun invalid(field: AssistantTextField): Boolean = field in invalidFields

    fun edit(field: AssistantTextField, value: String) {
        if (saving) return
        entries = entries + (field to entries.getValue(field).copy(draft = value))
        failed = false
    }

    fun hasConflict(assistant: AssistantEntity): Boolean = rejected || ProcessWriteGate.generation != generation ||
        changes.any { it.field.stored(assistant) != it.expected }

    fun canSave(assistant: AssistantEntity): Boolean = dirty && !saving && !saved && invalidFields.isEmpty() && !hasConflict(assistant)

    fun refreshCleanFields(assistant: AssistantEntity) {
        if (saving || ProcessWriteGate.generation != generation) return
        entries = entries.mapValues { (field, entry) ->
            if (entry.dirty) entry else field.from(assistant)
        }
    }

    fun reload(assistant: AssistantEntity) {
        val restored = ProcessWriteGate.generation != generation
        entries = entries.mapValues { (field, entry) ->
            if (restored || !entry.dirty || field.stored(assistant) != entry.stored) field.from(assistant) else entry
        }
        generation = ProcessWriteGate.generation
        rejected = false
        failed = false
    }

    fun discard(assistant: AssistantEntity) {
        entries = entries.mapValues { (field, _) -> field.from(assistant) }
        generation = ProcessWriteGate.generation
        rejected = false
        failed = false
    }

    fun save(repo: AssistantRepository, assistant: AssistantEntity) {
        if (!canSave(assistant)) return
        saving = true
        failed = false
        val snapshot = changes
        viewModelScope.launch {
            when (val result = resultOf { repo.saveTextChanges(assistantId, snapshot, generation) }) {
                is Result.Success -> if (result.data) saved = true else rejected = true
                is Result.Error -> {
                    Logger.w("AssistantTextEdit", "Could not save assistant text fields", result.throwable)
                    failed = true
                }
            }
            saving = false
        }
    }

    private fun AssistantTextField.from(assistant: AssistantEntity): Entry {
        val stored = stored(assistant)
        return Entry(stored, forEditor(stored))
    }
}

@Composable
internal fun AssistantTextEditorScaffold(
    assistant: AssistantEntity?,
    section: AssistantTextSection,
    title: String,
    onBack: () -> Unit,
    draftEffect: @Composable (AssistantTextDraft) -> Unit = {},
    content: LazyListScope.(AssistantTextDraft?) -> Unit,
) {
    val repo = koinInject<AssistantRepository>()
    val draft = assistant?.let {
        viewModel<AssistantTextDraft>(key = "assistant-text:${it.id}:${section.name}", initializer = { AssistantTextDraft(it, section) })
    }
    if (draft != null) draftEffect(draft)
    val currentDraft by rememberUpdatedState(draft)
    var confirmExit by rememberSaveable(assistant?.id, section) { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val hasChanges = draft?.dirty == true
    val saving = draft?.saving == true
    val canSave = assistant != null && draft?.canSave(assistant) == true
    val conflict = assistant != null && draft?.hasConflict(assistant) == true

    LaunchedEffect(assistant, saving) {
        if (assistant != null) draft?.refreshCleanFields(assistant)
    }
    LaunchedEffect(draft?.saved) {
        if (draft?.saved == true) onBack()
    }

    fun back() {
        // 返回回调可能在助手加载前就已注册，离开时必须读到当前编辑器的最新输入。
        val active = currentDraft
        if (active?.saving == true) return
        if (active != null && active.dirty && !active.saved) {
            focus.clearFocus()
            confirmExit = true
        } else {
            onBack()
        }
    }

    fun save() {
        if (assistant == null || !canSave) return
        focus.clearFocus()
        confirmExit = false
        draft.save(repo, assistant)
    }

    SettingsFormScaffold(
        title = title,
        dirty = hasChanges,
        onDismiss = onBack,
        onRequestBack = { back() },
        onSave = ::save,
        saveEnabled = canSave,
        saveEmphasized = true,
        saving = saving,
    ) {
        if (assistant != null && draft != null && (conflict || draft.failed)) {
            item(key = "assistant_edit_status") {
                Column(Modifier.padding(top = MuseSpacing.sm), verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    Text(
                        stringResource(if (conflict) R.string.assistant_edit_conflict else R.string.common_save_failed),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (conflict) {
                        MuseCapsuleButton(
                            text = stringResource(R.string.assistant_tool_reload),
                            onClick = { draft.reload(assistant) },
                            variant = IosCapsuleButtonVariant.Secondary,
                            fillWidth = false,
                        )
                    }
                }
            }
        }
        content(draft)
    }

    if (confirmExit) {
        MuseDialog(
            title = stringResource(R.string.assistant_edit_save_before_leaving),
            onDismissRequest = { confirmExit = false },
            confirmText = stringResource(R.string.common_save),
            confirmEnabled = canSave,
            onConfirm = { save() },
            dismissText = stringResource(R.string.assistant_edit_discard),
            onDismiss = {
                if (assistant != null) draft?.discard(assistant)
                confirmExit = false
                onBack()
            },
            content = {
                Text(
                    stringResource(
                        if (canSave) R.string.assistant_edit_discard_hint else R.string.assistant_edit_check_fields,
                    ),
                )
                MuseCapsuleButton(
                    text = stringResource(R.string.assistant_edit_keep_editing),
                    onClick = { confirmExit = false },
                    variant = IosCapsuleButtonVariant.Text,
                    fillWidth = false,
                )
            },
        )
    }
}

@Composable
internal fun AssistantBuiltinPromptAction(draft: AssistantTextDraft) {
    val repo = koinInject<AssistantRepository>()
    val scope = rememberCoroutineScope()
    var showDialog by rememberSaveable { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val title = stringResource(R.string.assistant_edit_load_builtin)
    MuseCapsuleButton(
        text = title,
        enabled = !draft.saving,
        onClick = {
            failed = false
            showDialog = true
        },
        modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
        variant = IosCapsuleButtonVariant.Text,
        fillWidth = false,
        labelMaxLines = Int.MAX_VALUE,
    )
    if (showDialog) {
        MuseDialog(
            title = title,
            onDismissRequest = { if (!loading) showDialog = false },
            confirmText = stringResource(R.string.assistant_edit_load_action),
            confirmEnabled = !loading && !draft.saving,
            onConfirm = {
                loading = true
                scope.launch {
                    try {
                        when (val result = resultOf { withContext(Dispatchers.IO) { repo.loadDefaultPrompt() } }) {
                            is Result.Success -> {
                                draft.edit(AssistantTextField.SYSTEM_PROMPT, result.data)
                                showDialog = false
                            }
                            is Result.Error -> {
                                Logger.w("AssistantTextEdit", "Could not load the built-in prompt", result.throwable)
                                failed = true
                            }
                        }
                    } finally {
                        loading = false
                    }
                }
            },
            content = {
                Text(stringResource(if (failed) R.string.common_load_failed else R.string.assistant_edit_load_builtin_hint))
            },
        )
    }
}

@Composable
internal fun AssistantDraftTextField(
    draft: AssistantTextDraft,
    field: AssistantTextField,
    @StringRes label: Int,
    modifier: Modifier = Modifier,
    singleLine: Boolean = false,
    @StringRes help: Int? = null,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
) {
    val invalid = draft.invalid(field)
    val fieldLabel = stringResource(label)
    val supporting = if (invalid) field.errorRes else help
    MuseTextField(
        value = draft.text(field),
        onValueChange = { draft.edit(field, it) },
        enabled = !draft.saving,
        isError = invalid,
        label = { Text(fieldLabel) },
        fieldContentDescription = fieldLabel,
        supportingText = supporting?.let { res -> { Text(stringResource(res)) } },
        keyboardOptions = when (field) {
            AssistantTextField.TOP_P -> KeyboardOptions(keyboardType = KeyboardType.Decimal)
            AssistantTextField.MAX_TOKENS -> KeyboardOptions(keyboardType = KeyboardType.Number)
            else -> KeyboardOptions.Default
        },
        singleLine = singleLine,
        minLines = minLines,
        maxLines = maxLines,
        modifier = modifier.fillMaxWidth(),
    )
}

private val AssistantTextField.errorRes: Int
    get() = when (this) {
        AssistantTextField.NAME -> R.string.assistant_edit_name_invalid
        AssistantTextField.TOP_P -> R.string.assistant_edit_top_p_invalid
        AssistantTextField.MAX_TOKENS -> R.string.assistant_edit_max_tokens_invalid
        AssistantTextField.PRESET_MESSAGES -> R.string.assistant_edit_preset_invalid
        AssistantTextField.HEADERS -> R.string.assistant_edit_headers_invalid
        AssistantTextField.BODY -> R.string.assistant_edit_body_invalid
        else -> R.string.assistant_edit_check_fields
    }
