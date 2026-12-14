package io.zer0.muse.ui.assistant

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.Result
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.tools.AgentCapability
import io.zer0.muse.tools.AgentRouter
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseChip
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.settings.ChevronRight
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
internal fun AssistantCapabilitySection(assistant: AssistantEntity, onOpenCollaboration: (() -> Unit)?) {
    val settings = koinInject<SettingsRepository>()
    val config by settings.multiAgentConfigFlow.collectAsStateWithLifecycle(initialValue = settings.multiAgentConfigCache)
    val labels = remember(assistant.capabilitiesJson) { AgentCapability.editableLabels(assistant.capabilitiesJson) }
    var editing by rememberSaveable(assistant.id) { mutableStateOf(false) }
    var previewing by rememberSaveable(assistant.id) { mutableStateOf(false) }
    CardGroup(title = { Text(stringResource(R.string.ui106_assistant_collaboration)) }) {
        item(
            onClick = if (labels == null) {
                null
            } else {
                { editing = true }
            },
            headlineContent = { Text(stringResource(R.string.assistant_detail_capabilities_title)) },
            trailingContent = { if (labels != null) ChevronRight() },
            supportingContent = {
                when {
                    labels == null -> Text(stringResource(R.string.assistant_cap_unreadable))
                    labels.isEmpty() -> Text(stringResource(R.string.assistant_cap_empty))
                    else -> Text(
                        labels.distinctBy(AgentCapability::selectionKey).map { capabilityName(it) }.joinToString(" · "),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            },
        )
        item(
            onClick = { previewing = true },
            headlineContent = { Text(stringResource(R.string.assistant_cap_try)) },
            trailingContent = { ChevronRight() },
        )
        if (onOpenCollaboration != null) {
            item(
                onClick = onOpenCollaboration,
                headlineContent = { Text(stringResource(R.string.assistant_cap_collaboration_settings)) },
                trailingContent = { ChevronRight() },
                supportingContent = if (config.enabled) {
                    null
                } else {
                    { Text(stringResource(R.string.assistant_cap_collaboration_off)) }
                },
            )
        }
    }

    if (editing && labels != null) {
        CapabilityEditor(assistant.id, labels, onDismiss = { editing = false })
    }
    if (previewing) {
        CapabilityMatchPreview(onDismiss = { previewing = false })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CapabilityEditor(assistantId: String, saved: List<String>, onDismiss: () -> Unit) {
    val repo = koinInject<AssistantRepository>()
    val scope = rememberCoroutineScope()
    val generation = rememberSaveable(assistantId) { ProcessWriteGate.generation }
    val before = rememberSaveable(assistantId) { ArrayList(saved) }
    var draft by rememberSaveable(assistantId) { mutableStateOf(ArrayList(saved)) }
    var input by rememberSaveable(assistantId) { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<Int?>(null) }
    val selectedKeys = remember(draft) { draft.mapTo(mutableSetOf(), AgentCapability::selectionKey) }
    val beforeKeys = remember(before) { before.mapTo(mutableSetOf(), AgentCapability::selectionKey) }
    val entered = input.trim()
    val enteredKey = AgentCapability.selectionKey(entered)
    val presets = AgentCapability.ALL_CAPABILITIES.map { label -> label to capabilityName(label) }
    val candidate = presets.firstOrNull { (id, name) ->
        enteredKey == AgentCapability.selectionKey(id) || enteredKey == AgentCapability.selectionKey(name)
    }?.first ?: entered
    val inputError = when {
        entered.isEmpty() -> null
        !AgentCapability.hasReadableLabel(entered) -> R.string.assistant_cap_invalid
        AgentCapability.selectionKey(candidate) in selectedKeys -> R.string.assistant_cap_duplicate
        else -> null
    }
    val pending = candidate.takeIf { entered.isNotEmpty() && inputError == null }
    val custom = draft.filter { AgentCapability.labelRes(it) == null }.distinctBy(AgentCapability::selectionKey)

    fun remove(label: String) {
        val key = AgentCapability.selectionKey(label)
        draft = ArrayList(draft.filterNot { AgentCapability.selectionKey(it) == key })
        saveError = null
    }

    MuseDialog(
        title = stringResource(R.string.assistant_detail_capabilities_title),
        onDismissRequest = { if (!saving) onDismiss() },
        confirmText = stringResource(R.string.common_save),
        confirmEnabled = !saving && inputError == null && (selectedKeys != beforeKeys || pending != null),
        onConfirm = {
            saving = true
            saveError = null
            val after = draft + listOfNotNull(pending)
            scope.launch(Dispatchers.Main.immediate) {
                try {
                    when (val result = resultOf { repo.saveCapabilityLabels(assistantId, before, after, generation) }) {
                        is Result.Success -> if (result.data) onDismiss() else saveError = R.string.assistant_cap_changed
                        is Result.Error -> {
                            Logger.w("AssistantCapability", "Could not save capability labels", result.throwable)
                            saveError = R.string.common_save_failed
                        }
                    }
                } finally {
                    saving = false
                }
            }
        },
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.md)) {
                Text(stringResource(R.string.assistant_detail_capabilities_desc))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    presets.forEach { (label, name) ->
                        val selected = AgentCapability.selectionKey(label) in selectedKeys
                        MuseChip(
                            selected = selected,
                            enabled = !saving,
                            label = name,
                            onClick = {
                                if (selected) remove(label) else draft = ArrayList(draft + label)
                                saveError = null
                            },
                        )
                    }
                }
                custom.forEach { label ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    ) {
                        Text(label, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        MuseTactileButton(
                            icon = MuseIcons.x,
                            enabled = !saving,
                            contentDescription = stringResource(R.string.assistant_cap_remove, label),
                            onClick = { remove(label) },
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MuseTextField(
                        value = input,
                        onValueChange = { input = it },
                        modifier = Modifier.weight(1f),
                        enabled = !saving,
                        label = { Text(stringResource(R.string.assistant_detail_custom_capability)) },
                        supportingText = inputError?.let { resource -> { Text(stringResource(resource)) } },
                        isError = inputError != null,
                        singleLine = true,
                    )
                    MuseCapsuleButton(
                        text = stringResource(R.string.assistant_detail_add),
                        enabled = !saving && pending != null,
                        onClick = {
                            if (pending != null) draft = ArrayList(draft + pending)
                            input = ""
                            saveError = null
                        },
                        variant = IosCapsuleButtonVariant.Secondary,
                        fillWidth = false,
                    )
                }
                saveError?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}

@Composable
private fun CapabilityMatchPreview(onDismiss: () -> Unit) {
    val router = koinInject<AgentRouter>()
    val scope = rememberCoroutineScope()
    var input by rememberSaveable { mutableStateOf("") }
    val result = remember(input) { mutableStateOf<AgentRouter.RouteResult?>(null) }
    val loading = remember(input) { mutableStateOf(false) }
    val failed = remember(input) { mutableStateOf(false) }
    MuseDialog(
        title = stringResource(R.string.assistant_cap_try),
        onDismissRequest = onDismiss,
        confirmText = stringResource(R.string.assistant_cap_match),
        confirmEnabled = input.isNotBlank() && !loading.value,
        onConfirm = {
            loading.value = true
            failed.value = false
            val task = input.trim()
            scope.launch(Dispatchers.Main.immediate) {
                try {
                    when (val match = resultOf { router.route(task) }) {
                        is Result.Success -> result.value = match.data
                        is Result.Error -> {
                            Logger.w("AssistantCapability", "Could not find a capability match", match.throwable)
                            failed.value = true
                        }
                    }
                } finally {
                    loading.value = false
                }
            }
        },
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.md)) {
                Text(stringResource(R.string.assistant_cap_preview_description))
                MuseTextField(
                    input,
                    { input = it },
                    label = { Text(stringResource(R.string.assistant_cap_task)) },
                    minLines = 2,
                    maxLines = 4,
                )
                if (failed.value) {
                    Text(stringResource(R.string.common_load_failed), color = MaterialTheme.colorScheme.error)
                } else {
                    result.value?.let { match ->
                        val name = match.targetName
                        if (name.isNullOrBlank() || match.confidence < AgentRouter.AUTO_DELEGATION_MIN_CONFIDENCE) {
                            Text(stringResource(R.string.assistant_cap_no_match))
                        } else {
                            val resource = if (match.targetType == "team") R.string.assistant_cap_match_team else R.string.assistant_cap_match_assistant
                            Text(stringResource(resource, name))
                        }
                    }
                }
            }
        },
    )
}

@Composable
private fun capabilityName(label: String): String = AgentCapability.labelRes(label)?.let { stringResource(it) } ?: label
