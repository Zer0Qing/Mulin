package io.zer0.muse.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AgentDirective
import io.zer0.muse.data.assistant.AgentDirectiveStore
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.assistant.DirectivePolarity
import io.zer0.muse.data.assistant.ProactiveDeliveryChannel
import io.zer0.muse.ui.common.form.MusePropertyOptions
import io.zer0.common.AppJson
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseAnchoredMenu
import io.zer0.muse.ui.common.form.MuseChip
import io.zer0.muse.ui.common.form.MuseChipRole
import io.zer0.muse.ui.common.form.MuseSwitch
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.AssistantAvatar
import io.zer0.muse.ui.common.settings.ConfirmDeleteDialog
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.common.surface.actionItem
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.screen.Ui106RolebookSummary
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/**
 * 助手约定页：按助手分别管理「绝对不要」与「尽量做到」两条长期约定列表。
 */
@Composable
fun AgentDirectivesPage(
    onBack: () -> Unit,
    onOpenVoiceSettings: () -> Unit = {},
    initialAssistantId: String? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { AgentDirectiveStore.of(context) }
    val saveError = stringResource(R.string.common_save_failed)
    fun report(result: io.zer0.common.Result<Unit>): Boolean {
        result.onError { _, cause ->
            io.zer0.common.Logger.w("AgentDirectives", "Could not save assistant directive", cause)
            MuseToast.show(saveError)
        }
        return result.isSuccess
    }
    val assistantRepository: AssistantRepository = koinInject()

    val snapshot by assistantRepository.observeAll.collectAsStateWithLifecycle(initialValue = null)
    val assistants = snapshot.orEmpty()
    val allDirectives by store.all.collectAsStateWithLifecycle()
    var selectedAgent by rememberSaveable(initialAssistantId) { mutableStateOf(initialAssistantId) }

    var selectedCreation by rememberSaveable(initialAssistantId) { mutableStateOf<Long?>(null) }
    var selectedGeneration by rememberSaveable(initialAssistantId) { mutableStateOf(ProcessWriteGate.generation) }
    val candidate = assistants.firstOrNull { it.id == selectedAgent && it.enabled }
    LaunchedEffect(selectedAgent, candidate?.createdAt, snapshot != null) {
        if (snapshot != null && selectedAgent != null && selectedCreation == null) {
            selectedCreation = candidate?.createdAt
            if (candidate == null) selectedAgent = null
        }
    }
    val agentId = AgentDirectivesUiState.resolveAgentId(
        selected = selectedAgent,
        assistantIds = assistants.filter {
            it.enabled && (selectedCreation == null || selectedCreation == it.createdAt) &&
                selectedGeneration == ProcessWriteGate.generation
        }.map { it.id },
    )
    val sections = remember(allDirectives, agentId) {
        AgentDirectivesUiState.sectionsFor(allDirectives, agentId)
    }
    val forbidden = sections.forbidden
    val desired = sections.desired
    val omittedCount = remember(forbidden, desired) {
        AgentDirectivesUiState.omittedCount(forbidden + desired)
    }

    suspend fun ownsCurrentSelection(): Boolean {
        if (agentId.isBlank() || selectedAgent != agentId || ProcessWriteGate.restoring) return false
        val owner = io.zer0.common.resultOf { assistantRepository.getById(agentId) }
            .onError { _, cause -> io.zer0.common.Logger.w("AgentDirectives", "Could not verify assistant", cause) }
            .getOrNull()
        return owner?.enabled == true && owner.id == agentId && selectedAgent == agentId &&
            owner.createdAt == candidate?.createdAt && selectedGeneration == ProcessWriteGate.generation &&
            !ProcessWriteGate.restoring
    }

    fun editDirective(id: String, write: suspend () -> io.zer0.common.Result<Unit>) {
        val generation = ProcessWriteGate.generation
        scope.launch {
            if (ownsCurrentSelection() && !ProcessWriteGate.restoring && generation == ProcessWriteGate.generation &&
                store.all.value.any { it.id == id && it.agentId == agentId }
            ) {
                report(write())
            } else {
                MuseToast.show(saveError)
            }
        }
    }

    AgentDirectivesContent(
        assistants = assistants,
        loading = snapshot == null,
        selectionMissing = selectedAgent != null && agentId.isBlank(),
        agentId = agentId,
        forbidden = forbidden,
        desired = desired,
        omittedCount = omittedCount,
        onBack = onBack,
        onSelectAgent = { id ->
            assistants.firstOrNull { it.enabled && it.id == id }?.let {
                selectedCreation = it.createdAt
                selectedGeneration = ProcessWriteGate.generation
                selectedAgent = it.id
            }
        },
        onSave = { polarity, text ->
            if (!ownsCurrentSelection()) {
                MuseToast.show(saveError)
                false
            } else {
                report(store.add(agentId, polarity, text))
            }
        },
        onSaveRule = { original, polarity, text, condition, channel ->
            if (original?.agentId?.let { it != agentId } == true || !ownsCurrentSelection()) {
                MuseToast.show(saveError)
                false
            } else {
                val result = if (original == null) store.add(agentId, polarity, text, condition, channel)
                else store.rewrite(original, text, condition, channel)
                report(result)
            }
        },
        onToggle = { id, enabled -> editDirective(id) { store.setEnabled(id, enabled) } },
        onMove = { id, delta -> editDirective(id) { store.move(id, delta) } },
        onDelete = { id -> editDirective(id) { store.remove(id) } },
        onOpenTimbre = onOpenVoiceSettings,
    )
}

@Composable
internal fun AgentDirectivesContent(
    assistants: List<io.zer0.muse.data.assistant.AssistantEntity>,
    agentId: String,
    forbidden: List<AgentDirective>,
    desired: List<AgentDirective>,
    omittedCount: Int,
    onBack: () -> Unit,
    onSelectAgent: (String) -> Unit,
    onSave: suspend (DirectivePolarity, String) -> Boolean,
    onToggle: (String, Boolean) -> Unit,
    onMove: (String, Int) -> Unit,
    onDelete: (String) -> Unit,
    onOpenTimbre: () -> Unit,
    loading: Boolean = false,
    selectionMissing: Boolean = false,
    onSaveRule: (suspend (AgentDirective?, DirectivePolarity, String, String, ProactiveDeliveryChannel?) -> Boolean)? = null,
) {
    val owner = assistants.firstOrNull { it.id == agentId && it.enabled && agentId.isNotBlank() }
    val canAdd = owner != null
    var draftOwner by rememberSaveable { mutableStateOf<String?>(null) }
    var draftCreation by rememberSaveable { mutableStateOf<Long?>(null) }
    var drafting by rememberSaveable { mutableStateOf<DirectivePolarity?>(null) }
    var deletingId by rememberSaveable { mutableStateOf<String?>(null) }
    var draftSnapshot by rememberSaveable { mutableStateOf<String?>(null) }
    var draftGeneration by rememberSaveable { mutableStateOf(ProcessWriteGate.generation) }
    val original = remember(draftSnapshot) {
        draftSnapshot?.let { AppJson.decodeFromString(AgentDirective.serializer(), it) }
    }
    val openEdit: ((AgentDirective) -> Unit)? = onSaveRule?.let {
        { directive ->
            draftSnapshot = AppJson.encodeToString(AgentDirective.serializer(), directive)
            draftGeneration = ProcessWriteGate.generation
            draftOwner = agentId
            draftCreation = owner?.createdAt
            drafting = directive.polarity
        }
    }
    val enabledCount = forbidden.count { it.enabled } + desired.count { it.enabled }
    val deleting = (forbidden + desired).firstOrNull { it.id == deletingId }

    SettingsSubPageScaffold(title = stringResource(SettingsDirectory.title(SettingsEntryId.AGENT_DIRECTIVES)), onBack = onBack) {
        item(key = "directives_owner") {
            val ownerName = owner?.name?.takeIf(String::isNotBlank)
                ?: stringResource(R.string.settings_agent_unnamed_assistant)
            CardGroup {
                item(
                    key = "owner",
                    leadingContent = { if (owner != null) AssistantAvatar(owner) },
                    headlineContent = {
                        Text(
                            when {
                                loading -> stringResource(R.string.settings_agent_loading)
                                owner != null -> stringResource(R.string.settings141_scope_editing, ownerName)
                                assistants.none { it.enabled } -> stringResource(R.string.settings141_scope_no_owner)
                                selectionMissing -> stringResource(R.string.settings141_scope_reselect)
                                else -> stringResource(R.string.settings141_scope_choose_owner)
                            },
                        )
                    },
                )
            }
        }
        if (assistants.size > 1 || (owner == null && assistants.isNotEmpty())) {
            item(key = "directives_assistant_picker") {
                Row(
                    modifier = Modifier.selectableGroup()
                        .horizontalScroll(rememberScrollState())
                        .padding(top = MusePaddings.contentGap),
                    horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                ) {
                    assistants.forEach { assistant ->
                        MuseChip(
                            chipRole = MuseChipRole.RadioButton,
                            label = assistant.name.ifBlank { stringResource(R.string.settings_agent_unnamed_assistant) },
                            enabled = assistant.enabled,
                            selected = assistant.id == agentId,
                            modifier = Modifier.heightIn(min = MusePaddings.touchTarget),
                            onClick = { onSelectAgent(assistant.id) },
                        )
                    }
                }
            }
        }
        if (forbidden.isNotEmpty() || desired.isNotEmpty()) {
            item(key = "directive_summary") {
                Ui106RolebookSummary(
                    title = stringResource(R.string.ui106_rolebook_enabled_count, enabledCount),
                    detail = stringResource(R.string.agent_directives_hint),
                )
            }
        }
        if (omittedCount > 0) {
            item(key = "directives_omitted") { DirectiveFootnote(omittedCount = omittedCount) }
        }
        directiveSection(
            key = "directives_forbidden",
            copy = DirectiveSectionCopy(
                titleRes = R.string.agent_directives_forbidden_section,
                addRes = R.string.agent_directives_add_forbidden,
                emptyRes = R.string.agent_directives_empty,
            ),
            rows = forbidden,
            canAdd = canAdd,
            onAdd = {
                draftOwner = agentId
                draftCreation = owner?.createdAt
                draftSnapshot = null
                draftGeneration = ProcessWriteGate.generation
                drafting = DirectivePolarity.MUST_NOT
            },
            onToggle = onToggle,
            onMove = onMove,
            onDelete = { deletingId = it },
            onEdit = openEdit,
        )
        directiveSection(
            key = "directives_desired",
            copy = DirectiveSectionCopy(
                titleRes = R.string.agent_directives_desired_section,
                addRes = R.string.agent_directives_add_desired,
                emptyRes = R.string.agent_directives_empty_desired,
            ),
            rows = desired,
            canAdd = canAdd,
            onAdd = {
                draftOwner = agentId
                draftCreation = owner?.createdAt
                draftSnapshot = null
                draftGeneration = ProcessWriteGate.generation
                drafting = DirectivePolarity.SHOULD
            },
            onToggle = onToggle,
            onMove = onMove,
            onDelete = { deletingId = it },
            onEdit = openEdit,
        )
        item(key = "directives_voice_entry") {
            VoiceTimbreEntry(onOpenTimbre = onOpenTimbre)
        }
    }

    deleting?.let { directive ->
        ConfirmDeleteDialog(
            title = stringResource(R.string.common_delete),
            itemName = directive.text,
            onConfirm = {
                onDelete(directive.id)
                deletingId = null
            },
            onDismiss = { deletingId = null },
        )
    }

    drafting?.let { polarity ->
        DirectiveEditor(
            polarity = polarity,
            initial = original,
            supportsRules = onSaveRule != null,
            onDismiss = {
                drafting = null
                draftSnapshot = null
            },
            targetAvailable = canAdd && draftOwner == agentId && draftCreation == owner.createdAt && !ProcessWriteGate.restoring &&
                draftGeneration == ProcessWriteGate.generation,
            onSave = { text, condition, channel ->
                val valid = canAdd && draftOwner == agentId && draftCreation == owner.createdAt && !ProcessWriteGate.restoring &&
                    draftGeneration == ProcessWriteGate.generation
                valid && (onSaveRule?.invoke(original, polarity, text, condition, channel) ?: onSave(polarity, text))
            },
        )
    }
}

private data class DirectiveSectionCopy(
    @StringRes val titleRes: Int,
    @StringRes val addRes: Int,
    @StringRes val emptyRes: Int,
)

private fun LazyListScope.directiveSection(
    key: String,
    copy: DirectiveSectionCopy,
    rows: List<AgentDirective>,
    canAdd: Boolean,
    onAdd: () -> Unit,
    onToggle: (String, Boolean) -> Unit,
    onMove: (String, Int) -> Unit,
    onDelete: (String) -> Unit,
    onEdit: ((AgentDirective) -> Unit)?,
) {
    item(key = key) {
        val addTitle = stringResource(copy.addRes)
        val emptyTitle = stringResource(copy.emptyRes)
        val switchDesc = stringResource(R.string.agent_directives_switch)
        CardGroup(title = { Text(stringResource(copy.titleRes)) }) {
            if (rows.isEmpty()) {
                item(
                    key = "${key}_empty",
                    headlineContent = {
                        Text(
                            text = emptyTitle,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                )
            } else {
                rows.forEachIndexed { index, directive ->
                    item(
                        key = directive.id,
                        onClick = { if (onEdit != null) onEdit(directive) else onToggle(directive.id, !directive.enabled) },
                        headlineContent = { Text(directive.text) },
                        supportingContent = directive.deliveryCondition.takeIf(String::isNotBlank)?.let { condition ->
                            { Text(stringResource(R.string.ui107_rolebook_rule_match, condition)) }
                        },
                        trailingContent = {
                            var menuExpanded by remember { mutableStateOf(false) }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                            ) {
                                MuseSwitch(
                                    checked = directive.enabled,
                                    onCheckedChange = { enabled -> onToggle(directive.id, enabled) },
                                    contentDescription = switchDesc,
                                )
                                Box {
                                    MuseTactileButton(
                                        icon = MuseIcons.moreHorizontal,
                                        onClick = { menuExpanded = true },
                                        contentDescription = stringResource(R.string.settings_mcp_more),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        size = MusePaddings.touchTarget,
                                    )
                                    MuseAnchoredMenu(
                                        expanded = menuExpanded,
                                        onDismissRequest = { menuExpanded = false },
                                        alignEnd = true,
                                    ) {
                                        if (onEdit != null) {
                                            MuseListItem(
                                                onClick = {
                                                    menuExpanded = false
                                                    onEdit(directive)
                                                },
                                                headlineContent = { Text(stringResource(R.string.common_edit)) },
                                            )
                                        }
                                        if (index > 0) {
                                            MuseListItem(
                                                onClick = {
                                                    menuExpanded = false
                                                    onMove(directive.id, -1)
                                                },
                                                leadingContent = {
                                                    Icon(
                                                        imageVector = MuseIcons.arrowUp,
                                                        contentDescription = null,
                                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier = Modifier.size(MuseIconSizes.iconSmall),
                                                    )
                                                },
                                                headlineContent = {
                                                    Text(stringResource(R.string.agent_directives_move_up))
                                                },
                                            )
                                        }
                                        if (index < rows.lastIndex) {
                                            MuseListItem(
                                                onClick = {
                                                    menuExpanded = false
                                                    onMove(directive.id, 1)
                                                },
                                                leadingContent = {
                                                    Icon(
                                                        imageVector = MuseIcons.arrowDown,
                                                        contentDescription = null,
                                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier = Modifier.size(MuseIconSizes.iconSmall),
                                                    )
                                                },
                                                headlineContent = {
                                                    Text(stringResource(R.string.agent_directives_move_down))
                                                },
                                            )
                                        }
                                        MuseListItem(
                                            onClick = {
                                                menuExpanded = false
                                                onDelete(directive.id)
                                            },
                                            leadingContent = {
                                                Icon(
                                                    imageVector = MuseIcons.trash,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.error,
                                                    modifier = Modifier.size(MuseIconSizes.iconSmall),
                                                )
                                            },
                                            headlineContent = {
                                                Text(
                                                    text = stringResource(R.string.common_delete),
                                                    color = MaterialTheme.colorScheme.error,
                                                )
                                            },
                                        )
                                    }
                                }
                            }
                        },
                    )
                }
            }
            actionItem(
                key = "${key}_add",
                title = addTitle,
                enabled = canAdd,
                onClick = onAdd,
            )
        }
    }
}

@Composable
private fun DirectiveFootnote(omittedCount: Int) {
    if (omittedCount <= 0) return
    Text(
        text = stringResource(R.string.agent_directives_omitted, "$omittedCount"),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.padding(horizontal = MuseSpacing.xs),
    )
}

@Composable
private fun DirectiveEditor(
    polarity: DirectivePolarity,
    initial: AgentDirective?,
    supportsRules: Boolean,
    targetAvailable: Boolean,
    onDismiss: () -> Unit,
    onSave: suspend (String, String, ProactiveDeliveryChannel?) -> Boolean,
) {
    val scope = rememberCoroutineScope()
    val canSetCondition = supportsRules && polarity == DirectivePolarity.SHOULD
    var text by rememberSaveable(polarity, initial?.id) { mutableStateOf(initial?.text.orEmpty()) }
    var condition by rememberSaveable(polarity, initial?.id) { mutableStateOf(initial?.deliveryCondition.orEmpty()) }
    var channel by rememberSaveable(polarity, initial?.id) { mutableStateOf(initial?.deliveryChannel) }
    var saving by remember { mutableStateOf(false) }
    MuseDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = stringResource(
            if (initial != null) {
                R.string.ui107_rolebook_rule_edit
            } else if (polarity == DirectivePolarity.MUST_NOT) {
                R.string.agent_directives_add_forbidden
            } else {
                R.string.agent_directives_add_desired
            },
        ),
        confirmText = stringResource(R.string.common_save),
        confirmEnabled = targetAvailable && !saving && text.trim().length in 1..AgentDirectiveStore.MAX_TEXT_CHARS &&
            condition.trim().length <= AgentDirectiveStore.MAX_CONDITION_CHARS,
        onConfirm = {
            if (!saving) {
                saving = true
                scope.launch {
                    try {
                        if (onSave(text.trim(), condition.trim(), channel)) onDismiss()
                    } finally {
                        saving = false
                    }
                }
            }
        },
        content = {
            Column {
                if (!targetAvailable) Text(stringResource(R.string.persona_directive_target_missing))
                MuseTextField(
                    value = text,
                    onValueChange = { text = it },
                    enabled = !saving,
                    isError = text.trim().length > AgentDirectiveStore.MAX_TEXT_CHARS,
                    placeholder = {
                        Text(
                            stringResource(
                                if (polarity == DirectivePolarity.MUST_NOT) {
                                    R.string.agent_directives_editor_placeholder_forbidden
                                } else {
                                    R.string.agent_directives_editor_placeholder
                                },
                            ),
                        )
                    },
                )
                if (canSetCondition) {
                    MuseTextField(
                        value = condition,
                        onValueChange = { condition = it },
                        enabled = !saving,
                        singleLine = true,
                        isError = condition.trim().length > AgentDirectiveStore.MAX_CONDITION_CHARS,
                        label = { Text(stringResource(R.string.ui107_rolebook_rule_condition)) },
                    )
                    if (condition.isNotBlank() && !saving) {
                        val choices = listOf(null, ProactiveDeliveryChannel.INBOX, ProactiveDeliveryChannel.CONVERSATION)
                        MusePropertyOptions(
                            title = stringResource(R.string.ui107_rolebook_delivery_channel),
                            options = choices.map {
                                stringResource(it?.labelRes() ?: R.string.ui107_rolebook_delivery_default)
                            },
                            selectedIndex = choices.indexOf(channel).coerceAtLeast(0),
                            onSelect = { channel = choices[it] },
                        )
                    }
                }
                Text(
                    text = "${text.trim().length}/${AgentDirectiveStore.MAX_TEXT_CHARS}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = MusePaddings.itemGap),
                )
            }
        },
    )
}

internal fun ProactiveDeliveryChannel.labelRes(): Int = when (this) {
    ProactiveDeliveryChannel.BOTH -> R.string.ui107_rolebook_delivery_both
    ProactiveDeliveryChannel.INBOX -> R.string.ui107_rolebook_delivery_inbox
    ProactiveDeliveryChannel.CONVERSATION -> R.string.ui107_rolebook_delivery_conversation
}

@Composable
private fun VoiceTimbreEntry(onOpenTimbre: () -> Unit) {
    CardGroup {
        navigationItem(
            key = "voice_timbre",
            title = stringResource(R.string.settings141_scope_global_voice),
            leadingContent = {
                Icon(
                    imageVector = MuseIcons.microphone,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(MuseIconSizes.iconMedium),
                )
            },
            onClick = onOpenTimbre,
        )
    }
}
