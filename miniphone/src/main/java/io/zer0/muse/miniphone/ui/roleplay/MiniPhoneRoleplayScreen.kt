package io.zer0.muse.miniphone.ui.roleplay

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.material3.MuseDropdownAnchor
import io.zer0.material3.MuseDropdownMenu
import io.zer0.material3.MuseDropdownOption
import io.zer0.muse.miniphone.R
import io.zer0.muse.miniphone.api.MpCharacter
import io.zer0.muse.miniphone.data.db.entity.MpRpEndingEntity
import io.zer0.muse.miniphone.data.db.entity.MpRpSaveEntity
import io.zer0.muse.miniphone.data.db.entity.MpRpScriptEntity
import io.zer0.muse.miniphone.data.roleplay.MpRoleplayState
import io.zer0.muse.miniphone.ui.rememberMiniWrite
import io.zer0.muse.miniphone.ui.theme.MiniPhoneTheme
import kotlinx.coroutines.flow.Flow

/**
 * 跑团页：剧本库、每个剧本下的存档与结局册。
 *
 * 纯渲染：数据来自外部 Flow，建/改/删、开局、推进和结案全部交给调用方。
 * 局面快照在这里只做可读展示，页面不把它回写成新的业务事实。
 */
@Composable
internal fun MiniPhoneRoleplayScreen(
    scripts: Flow<List<MpRpScriptEntity>>,
    characters: List<MpCharacter>,
    savesFor: (String) -> Flow<List<MpRpSaveEntity>>,
    endingsFor: (String) -> Flow<List<MpRpEndingEntity>>,
    onCreateScript: suspend (String, String) -> Unit,
    onUpdateScript: suspend (String, String, String) -> Unit,
    onDeleteScript: suspend (MpRpScriptEntity) -> Boolean,
    onStartRun: (String, String, String) -> Unit,
    onAdvance: (String, String) -> Unit,
    onConclude: (String) -> Unit,
    onDeleteSave: suspend (MpRpSaveEntity) -> Boolean,
    onBack: () -> Unit,
    onFork: (String, Int, String) -> Unit,
) {
    val colors = MiniPhoneTheme.colors
    val rows by scripts.collectAsStateWithLifecycle(initialValue = emptyList())
    var draftTitle by rememberSaveable { mutableStateOf("") }
    var draftBody by rememberSaveable { mutableStateOf("") }
    var editingScriptId by rememberSaveable { mutableStateOf<String?>(null) }

    var editorOpen by rememberSaveable { mutableStateOf(false) }
    var showSaves by rememberSaveable { mutableStateOf(false) }
    val scriptsPosition = rememberLazyListState()
    val savesPosition = rememberLazyListState()
    val tabState = rememberSaveableStateHolder()
    val write = rememberMiniWrite()
    var pendingEdit by remember { mutableStateOf<RoleplayEditRequest?>(null) }
    var deletion by remember { mutableStateOf<RoleplayDeletion?>(null) }
    var focusTarget by remember { mutableStateOf<String?>(null) }
    val activeTab = if (showSaves) MiniPhoneRoleplayTags.SAVES_TAB else MiniPhoneRoleplayTags.SCRIPTS_TAB

    fun openEditor(script: MpRpScriptEntity?) {
        editingScriptId = script?.id
        draftTitle = script?.title.orEmpty()
        draftBody = script?.body.orEmpty()
        editorOpen = true
    }

    fun requestEditor(script: MpRpScriptEntity?) {
        if (write.busy) return
        if (script?.id == editingScriptId) {
            editorOpen = true
            return
        }
        val original = rows.firstOrNull { it.id == editingScriptId }
        if (draftTitle != original?.title.orEmpty() || draftBody != original?.body.orEmpty()) {
            pendingEdit = RoleplayEditRequest(script)
        } else {
            openEditor(script)
        }
    }

    pendingEdit?.let { request ->
        AlertDialog(
            onDismissRequest = { pendingEdit = null },
            title = { Text(stringResource(R.string.mp_replace_script)) },
            confirmButton = {
                TextButton(onClick = {
                    pendingEdit = null
                    openEditor(request.script)
                }) { Text(stringResource(R.string.mp_discard_draft)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingEdit = null }) { Text(stringResource(R.string.mp_cancel)) }
            },
        )
    }

    deletion?.let { target ->
        RoleplayDeleteDialog(
            target = target,
            onDismiss = { stale ->
                deletion = null
                focusTarget = if (stale) activeTab else target.triggerTag
            },
            onConfirm = {
                when (target) {
                    is RoleplayDeletion.Script -> onDeleteScript(target.script)
                    is RoleplayDeletion.Save -> onDeleteSave(target.save)
                }
            },
            onDeleted = {
                if (target is RoleplayDeletion.Script && editingScriptId == target.script.id) editingScriptId = null
                deletion = null
                focusTarget = activeTab
            },
        )
    }

    if (editorOpen) {
        RoleplayEditorDialog(
            title = draftTitle,
            body = draftBody,
            editing = editingScriptId != null,
            busy = write.busy,
            onTitleChange = { draftTitle = it },
            onBodyChange = { draftBody = it },
            onCommit = {
                val editing = editingScriptId
                val title = draftTitle
                val body = draftBody
                if (title.isNotBlank() && body.isNotBlank()) {
                    write {
                        if (editing == null) onCreateScript(title, body) else onUpdateScript(editing, title, body)
                        draftTitle = ""
                        draftBody = ""
                        editingScriptId = null
                        editorOpen = false
                    }
                }
            },
            onDismiss = { editorOpen = false },
        )
    }

    Column(
        modifier = Modifier.fillMaxSize().testTag(MiniPhoneRoleplayTags.PAGE).background(colors.background),
    ) {
        RoleplayHeader(onBack = onBack, onNewScript = { requestEditor(null) })
        RoleplayTabs(
            showSaves = showSaves,
            focusTarget = focusTarget,
            onSelect = { savesTab ->
                showSaves = savesTab
                focusTarget = null
            },
        )
        val margin = MiniPhoneTheme.dimens.pageMargin
        tabState.SaveableStateProvider(showSaves) {
            LazyColumn(
                state = if (showSaves) savesPosition else scriptsPosition,
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(horizontal = margin, vertical = margin / 2),
                verticalArrangement = Arrangement.spacedBy(margin),
            ) {
                if (rows.isEmpty()) {
                    item { RoleplayEmpty(showSaves) }
                } else {
                    items(rows, key = { it.id }) { script ->
                        val saves by remember(script.id) { savesFor(script.id) }
                            .collectAsStateWithLifecycle(initialValue = emptyList())
                        val endings by remember(script.id) { endingsFor(script.id) }
                            .collectAsStateWithLifecycle(initialValue = emptyList())
                        if (showSaves) {
                            RoleplaySavedRuns(
                                script = script,
                                saves = saves,
                                endings = endings,
                                focusTarget = focusTarget,
                                onAdvance = onAdvance,
                                onConclude = onConclude,
                                onDeleteSave = { save ->
                                    focusTarget = null
                                    deletion = RoleplayDeletion.Save(script.title, save)
                                },
                                onFork = onFork,
                            )
                        } else {
                            RoleplayScriptCard(
                                script = script,
                                initiallyExpanded = script.id == rows.firstOrNull()?.id,
                                characters = characters,
                                saveCount = saves.size,
                                endingCount = endings.size,
                                restoreFocus = focusTarget == MiniPhoneRoleplayTags.scriptMenu(script.id),
                                onEdit = { requestEditor(script) },
                                onDelete = {
                                    focusTarget = null
                                    deletion = RoleplayDeletion.Script(script)
                                },
                                onStartRun = onStartRun,
                            )
                        }
                    }
                }
            }
        }
    }
}

private data class RoleplayEditRequest(val script: MpRpScriptEntity?)

@Composable
private fun RoleplayEmpty(showSaves: Boolean) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(24.dp).testTag(MiniPhoneRoleplayTags.EMPTY),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(if (showSaves) R.string.mp_rp_no_saved_runs else R.string.mp_rp_empty),
            style = MiniPhoneTheme.typography.caption,
            color = MiniPhoneTheme.colors.textSecondary,
        )
    }
}

@Composable
private fun RoleplaySavedRuns(
    script: MpRpScriptEntity,
    saves: List<MpRpSaveEntity>,
    endings: List<MpRpEndingEntity>,
    focusTarget: String?,
    onAdvance: (String, String) -> Unit,
    onConclude: (String) -> Unit,
    onDeleteSave: (MpRpSaveEntity) -> Unit,
    onFork: (String, Int, String) -> Unit,
) {
    val margin = MiniPhoneTheme.dimens.pageMargin
    RoleplayCard {
        Column(Modifier.fillMaxWidth().padding(margin)) {
            RoleplaySectionTitle(script.title)
            if (saves.isEmpty()) {
                Text(
                    text = stringResource(R.string.mp_rp_saves_empty),
                    style = MiniPhoneTheme.typography.caption,
                    color = MiniPhoneTheme.colors.textSecondary,
                    modifier = Modifier.padding(top = margin / 4).testTag(MiniPhoneRoleplayTags.savesEmpty(script.id)),
                )
            }
            saves.forEach { save ->
                key(save.id) { RoleplaySaveRow(save, focusTarget, onAdvance, onConclude, onDeleteSave, onFork) }
            }
            RoleplayEndingSection(script.id, endings)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RoleplaySaveRow(
    save: MpRpSaveEntity,
    focusTarget: String?,
    onAdvance: (String, String) -> Unit,
    onConclude: (String) -> Unit,
    onDeleteSave: (MpRpSaveEntity) -> Unit,
    onFork: (String, Int, String) -> Unit,
) {
    var expanded by rememberSaveable(save.id) { mutableStateOf(false) }
    var action by rememberSaveable(save.id) { mutableStateOf("") }
    val state = remember(save.stateJson) { MpRoleplayState.fromJson(save.stateJson) }
    val narrative = state?.latestText?.takeIf { it.isNotBlank() }
    val colors = MiniPhoneTheme.colors
    val typography = MiniPhoneTheme.typography
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag(MiniPhoneRoleplayTags.saveRow(save.id)),
    ) {
        val gap = MiniPhoneTheme.dimens.pageMargin / 2
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.Center,
        ) {
            Column(Modifier.weight(1f)) {
                Text(save.title, style = typography.body, color = colors.textPrimary)
                Text(
                    text = stringResource(R.string.mp_rp_turn, save.turn),
                    style = typography.timestamp,
                    color = colors.textSecondary,
                )
            }
            RoleplayChip(
                label = stringResource(if (expanded) R.string.mp_chat_collapse else R.string.mp_rp_continue_save),
                tag = MiniPhoneRoleplayTags.continueSave(save.id),
            ) { expanded = !expanded }
        }
        if (!expanded) return@Column
        state?.branch?.let { branch ->
            val origin = if (branch.turn == 0) {
                stringResource(R.string.mp_rp_fork_opening)
            } else {
                stringResource(R.string.mp_rp_turn, branch.turn)
            }
            Text(
                stringResource(R.string.mp_rp_branch_origin, branch.parentTitle, origin),
                style = typography.timestamp,
                color = colors.textSecondary,
            )
        }
        Text(
            text = narrative ?: stringResource(R.string.mp_rp_state_unreadable),
            style = typography.caption,
            color = colors.textPrimary,
            maxLines = 6,
            modifier = Modifier.padding(top = 4.dp),
        )
        state?.latestRoll?.let { roll ->
            Text(
                text = stringResource(R.string.mp_rp_roll, roll),
                style = typography.timestamp,
                color = colors.textSecondary,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        OutlinedTextField(
            value = action,
            onValueChange = { action = it },
            placeholder = { Text(stringResource(R.string.mp_rp_action_hint)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp).testTag(MiniPhoneRoleplayTags.actionInput(save.id)),
        )
        val actionGap = MiniPhoneTheme.dimens.pageMargin / 2
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(top = actionGap),
            horizontalArrangement = Arrangement.spacedBy(actionGap),
            verticalArrangement = Arrangement.spacedBy(actionGap),
        ) {
            RoleplayChip(stringResource(R.string.mp_rp_advance), MiniPhoneRoleplayTags.advance(save.id)) {
                onAdvance(save.id, action)
            }
            RoleplayChip(stringResource(R.string.mp_rp_conclude), MiniPhoneRoleplayTags.conclude(save.id)) {
                onConclude(save.id)
            }
            RoleplayChip(
                stringResource(R.string.mp_rp_delete_save),
                MiniPhoneRoleplayTags.deleteSave(save.id),
                accent = false,
                modifier = roleplayFocusOnReturn(focusTarget == MiniPhoneRoleplayTags.deleteSave(save.id)),
            ) { onDeleteSave(save) }
        }
        if (state != null) RoleplayForkMenu(save, state, onFork)
    }
}

@Composable
private fun RoleplayForkMenu(save: MpRpSaveEntity, state: MpRoleplayState, onFork: (String, Int, String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    MuseDropdownAnchor(onOpen = { expanded = true }) { open ->
        RoleplayChip(stringResource(R.string.mp_rp_fork), MiniPhoneRoleplayTags.fork(save.id), onClick = open)
        MuseDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            val points = listOf(0) + state.turns.map { it.turn }
            points.asReversed().forEach { turn ->
                val point = if (turn == 0) {
                    stringResource(R.string.mp_rp_fork_opening)
                } else {
                    stringResource(R.string.mp_rp_turn, turn)
                }
                val branchTitle = stringResource(R.string.mp_rp_branch_title, save.title, point)
                MuseDropdownOption(
                    text = { Text(point) },
                    onClick = {
                        expanded = false
                        onFork(save.id, turn, branchTitle)
                    },
                )
            }
        }
    }
}

@Composable
private fun RoleplayEndingSection(scriptId: String, endings: List<MpRpEndingEntity>) {
    Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
        RoleplaySectionTitle(stringResource(R.string.mp_rp_endings))
        if (endings.isEmpty()) {
            Text(
                text = stringResource(R.string.mp_rp_endings_empty),
                style = MiniPhoneTheme.typography.caption,
                color = MiniPhoneTheme.colors.textSecondary,
                modifier = Modifier.padding(top = 4.dp).testTag(MiniPhoneRoleplayTags.endingsEmpty(scriptId)),
            )
        } else {
            endings.forEach { ending ->
                Column(
                    Modifier.fillMaxWidth().padding(top = 6.dp).testTag(MiniPhoneRoleplayTags.endingRow(ending.id)),
                ) {
                    Text(
                        text = ending.title,
                        style = MiniPhoneTheme.typography.body,
                        color = MiniPhoneTheme.colors.textPrimary,
                    )
                    Text(ending.text, style = MiniPhoneTheme.typography.caption, color = MiniPhoneTheme.colors.textSecondary)
                }
            }
        }
    }
}

@Composable
private fun RoleplaySectionTitle(value: String) {
    Text(value, style = MiniPhoneTheme.typography.body, color = MiniPhoneTheme.colors.textPrimary)
}

@Composable
internal fun RoleplayChip(
    label: String,
    tag: String,
    selected: Boolean? = null,
    accent: Boolean = true,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = MiniPhoneTheme.colors
    val color = when {
        !enabled -> colors.textSecondary
        selected == true || accent -> colors.accent
        else -> colors.textSecondary
    }
    val action = if (selected != null) {
        Modifier.selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
    } else {
        Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
    }
    Text(
        text = label,
        style = MiniPhoneTheme.typography.caption.copy(color = color),
        modifier = modifier.clip(CircleShape).then(action)
            .heightIn(min = MiniPhoneTheme.dimens.pageHeaderHeight)
            .padding(horizontal = MiniPhoneTheme.dimens.pageMargin / 2, vertical = MiniPhoneTheme.dimens.pageMargin / 3)
            .testTag(tag),
    )
}
