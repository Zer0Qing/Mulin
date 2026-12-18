package io.zer0.muse.ui.assistant

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.Result
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.assistant.ASSISTANT_OPENING_MAX_LENGTH
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantOpening
import io.zer0.muse.data.assistant.AssistantOpeningOwner
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.assistant.openingOwner
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.settings.ChevronRight
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.settings.SettingsSwitchRow
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
internal fun AssistantOpeningRow(assistant: AssistantEntity) {
    val repository: AssistantRepository = koinInject()
    val owner = assistant.openingOwner
    var retry by remember(owner) { mutableStateOf(0) }
    val updates = remember(repository, owner, retry) {
        repository.observeOpening(owner)
            .map { kotlin.Result.success(it) }
            .catch { error ->
                Logger.w("AssistantOpening", "Could not load opening settings", error)
                emit(kotlin.Result.failure(error))
            }
    }
    val result by updates.collectAsStateWithLifecycle(initialValue = null)
    val opening = result?.getOrNull()
    var editing by rememberSaveable(owner.id, owner.createdAt) { mutableStateOf(false) }

    CardGroup {
        item(
            headlineContent = { Text(stringResource(R.string.ui107_assistant_opening)) },
            supportingContent = {
                when {
                    result?.isFailure == true -> Text(stringResource(R.string.ui107_assistant_opening_retry))
                    opening == null -> Text(stringResource(R.string.assistant_detail_loading))
                    !opening.visible -> Text(stringResource(R.string.ui107_assistant_opening_hidden))
                    opening.text.isNotBlank() -> Text(opening.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    else -> Text(stringResource(R.string.ui107_assistant_opening_empty))
                }
            },
            onClick = when {
                result?.isFailure == true -> ({ retry++ })
                opening != null -> ({ editing = true })
                else -> null
            },
            trailingContent = { if (result != null) ChevronRight() },
        )
    }

    if (editing && opening != null) {
        AssistantOpeningDialog(owner, opening, repository) { editing = false }
    }
}

@Composable
private fun AssistantOpeningDialog(
    owner: AssistantOpeningOwner,
    opening: AssistantOpening,
    repository: AssistantRepository,
    onClose: () -> Unit,
) {
    var baselineText by rememberSaveable { mutableStateOf(opening.text) }
    var baselineVisible by rememberSaveable { mutableStateOf(opening.visible) }
    var generation by rememberSaveable { mutableStateOf(ProcessWriteGate.generation) }
    var text by rememberSaveable { mutableStateOf(opening.text) }
    var visible by rememberSaveable { mutableStateOf(opening.visible) }
    var saving by remember { mutableStateOf(false) }
    var rejected by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val baseline = AssistantOpening(baselineText, baselineVisible)
    val replacement = AssistantOpening(text.trim(), visible)
    val stale = rejected || opening != baseline || generation != ProcessWriteGate.generation
    val scope = rememberCoroutineScope()
    val title = stringResource(R.string.ui107_assistant_opening)

    MuseDialog(
        title = title,
        onDismissRequest = { if (!saving) onClose() },
        confirmText = stringResource(if (stale) R.string.assistant_tool_reload else R.string.common_save),
        confirmEnabled = !saving && (stale || replacement != baseline && text.length <= ASSISTANT_OPENING_MAX_LENGTH),
        dismissText = stringResource(R.string.common_cancel).takeUnless { saving },
        onConfirm = {
            if (stale) {
                text = opening.text
                visible = opening.visible
                baselineText = opening.text
                baselineVisible = opening.visible
                generation = ProcessWriteGate.generation
                rejected = false
                failed = false
            } else if (!saving) {
                saving = true
                failed = false
                scope.launch {
                    try {
                        when (val result = resultOf { repository.saveOpening(owner, baseline, replacement, generation) }) {
                            is Result.Success -> if (result.data) onClose() else rejected = true
                            is Result.Error -> {
                                Logger.w("AssistantOpening", "Could not save opening settings", result.throwable)
                                failed = true
                            }
                        }
                    } finally {
                        saving = false
                    }
                }
            }
        },
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                MuseTextField(
                    value = text,
                    onValueChange = { text = it },
                    enabled = !saving && !stale,
                    isError = text.length > ASSISTANT_OPENING_MAX_LENGTH,
                    label = { Text(title) },
                    supportingText = {
                        if (text.length > ASSISTANT_OPENING_MAX_LENGTH) {
                            Text(stringResource(R.string.ui107_assistant_opening_limit, ASSISTANT_OPENING_MAX_LENGTH))
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 5,
                )
                SettingsSwitchRow(
                    title = stringResource(R.string.ui107_assistant_show_opening),
                    checked = visible,
                    onCheckedChange = { if (!saving && !stale) visible = it },
                    enabled = !saving && !stale,
                    titleMaxLines = 2,
                )
                val error = when {
                    stale -> R.string.assistant_edit_conflict
                    failed -> R.string.common_save_failed
                    else -> null
                }
                if (error != null) Text(stringResource(error), color = MaterialTheme.colorScheme.error)
            }
        },
    )
}
