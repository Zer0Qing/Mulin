package io.zer0.muse.ui.agentbot

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.computenode.CollaborationRoom
import io.zer0.muse.computenode.CollaborationRoomCache
import io.zer0.muse.computenode.CollaborationRoomController
import io.zer0.muse.computenode.CollaborationRoomDraft
import io.zer0.muse.computenode.CollaborationRoomSummary
import io.zer0.muse.computenode.CollaborationRoomTask
import io.zer0.muse.computenode.CollaborationRoomUiState
import io.zer0.muse.computenode.MuseNodeClient
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.pill
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import io.zer0.muse.computenode.pairingIdentity

/**
 * 多设备协作任务板。
 *
 * 打开后向已配对电脑列出它保存的房间；所有写操作都带设备签名发给电脑，
 * 房间状态只以电脑返回为准。界面不做本地演示，也没有示例任务。
 */
@Composable
internal fun CollaborationRoomSheet(node: RemoteComputeNodeEntity, onDismiss: () -> Unit) {
    val client = koinInject<MuseNodeClient>()
    val context = LocalContext.current
    val controller = remember(node.pairingIdentity()) {
        CollaborationRoomController(
            node = node,
            client = client,
            deviceName = android.os.Build.MODEL.orEmpty(),
            cache = CollaborationRoomCache.forNode(context.noBackupFilesDir, node),
            // 锁屏时拦住待发操作；解锁后重新进入页面再重放。
            canSend = { io.zer0.muse.live.liveScreenUnlocked(context) },
        )
    }
    val state by controller.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var myFingerprint by remember(controller) { mutableStateOf("") }
    var inputs by remember(controller) { mutableStateOf(RoomInputs()) }

    LaunchedEffect(controller) {
        myFingerprint = runCatching { controller.myFingerprint() }.getOrDefault("")
        controller.refreshRooms()
    }
    LifecycleResumeEffect(controller) {
        val job = scope.launch { controller.reconnect() }
        onPauseOrDispose { job.cancel() }
    }

    MuseBottomSheet(
        onDismissRequest = onDismiss,
        maxHeightFraction = 0.9f,
        headerContent = {
            Text(
                text = stringResource(R.string.collaboration_room_title),
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                text = node.name.ifBlank { node.host } + " · " + stringResource(R.string.collaboration_room_subtitle),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
    ) {
        CollaborationRoomSheetBody(
            state = state,
            myFingerprint = myFingerprint,
            inputs = inputs,
            onInputsChange = { inputs = it },
            controller = controller,
            scope = scope,
        )
    }
}

/** 表单草稿；只保存在界面层，提交后才变成带 opId 的协作操作。 */
private data class RoomInputs(
    val createTitle: String = "",
    val taskTitle: String = "",
    val taskNote: String = "",
    val pickedDeps: List<String> = emptyList(),
    val actionTaskId: String? = null,
    val actionType: String = "",
    val actionText: String = "",
)

@Composable
private fun CollaborationRoomSheetBody(
    state: CollaborationRoomUiState,
    myFingerprint: String,
    inputs: RoomInputs,
    onInputsChange: (RoomInputs) -> Unit,
    controller: CollaborationRoomController,
    scope: CoroutineScope,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
    ) {
        state.issue?.let { issue ->
            Text(
                text = collabIssueLabel(issue, state.issueDetail),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (state.loading && state.rooms.isEmpty() && state.room == null) {
            Text(
                text = stringResource(R.string.collaboration_room_loading),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        val room = state.room
        if (room == null) {
            RoomListContent(
                stateRooms = state.rooms,
                busy = state.busy,
                createTitle = inputs.createTitle,
                onCreateTitleChange = { onInputsChange(inputs.copy(createTitle = it)) },
                onCreate = {
                    val title = inputs.createTitle.trim()
                    onInputsChange(RoomInputs())
                    scope.launch { controller.createRoom(title) }
                },
                onOpen = { roomId ->
                    onInputsChange(RoomInputs())
                    scope.launch { controller.openRoom(roomId) }
                },
                onRefresh = { scope.launch { controller.refreshRooms() } },
            )
        } else {
            RoomNotice(notice = state.notice)
            RoomBoardContent(
                room = room,
                busy = state.busy,
                myFingerprint = myFingerprint,
                inputs = inputs,
                onInputsChange = onInputsChange,
                controller = controller,
                scope = scope,
            )
        }
    }
}

@Composable
private fun RoomNotice(notice: String?) {
    val text = when (notice) {
        "conflict" -> stringResource(R.string.collaboration_room_conflict)
        "reset" -> stringResource(R.string.collaboration_room_error_stale)
        else -> null
    } ?: return
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.tertiary,
    )
}

@Composable
private fun RoomListContent(
    stateRooms: List<CollaborationRoomSummary>,
    busy: Boolean,
    createTitle: String,
    onCreateTitleChange: (String) -> Unit,
    onCreate: () -> Unit,
    onOpen: (String) -> Unit,
    onRefresh: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
    ) {
        MuseTextField(
            value = createTitle,
            onValueChange = onCreateTitleChange,
            placeholder = { Text(stringResource(R.string.collaboration_room_create_hint)) },
            singleLine = true,
            enabled = !busy,
            modifier = Modifier.weight(1f),
        )
        MuseCapsuleButton(
            text = stringResource(R.string.collaboration_room_create_action),
            onClick = onCreate,
            enabled = !busy && createTitle.isNotBlank(),
            fillWidth = false,
            size = MuseButtonSize.Compact,
            leadingIcon = MuseIcons.plus,
        )
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
    ) {
        Text(
            text = stringResource(R.string.collaboration_room_title),
            style = MaterialTheme.typography.titleSmall,
            maxLines = 2,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        MuseCapsuleButton(
            text = stringResource(R.string.collaboration_room_refresh),
            onClick = onRefresh,
            enabled = !busy,
            variant = IosCapsuleButtonVariant.Text,
            fillWidth = false,
            size = MuseButtonSize.Compact,
            leadingIcon = MuseIcons.refresh,
        )
    }
    if (stateRooms.isEmpty()) {
        Text(
            text = stringResource(R.string.collaboration_room_empty),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    } else {
        stateRooms.forEach { summary -> RoomSummaryCard(summary = summary, busy = busy, onOpen = onOpen) }
    }
}

@Composable
private fun RoomSummaryCard(summary: CollaborationRoomSummary, busy: Boolean, onOpen: (String) -> Unit) {
    Surface(
        shape = MuseShapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !busy) { onOpen(summary.roomId) },
    ) {
        Column(
            modifier = Modifier.padding(MusePaddings.cardInner),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.tinyGap),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            ) {
                Text(
                    text = summary.title,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (summary.paused) {
                    CollabChip(text = stringResource(R.string.collaboration_room_pause))
                }
            }
            Text(
                text = stringResource(R.string.collaboration_room_version, summary.revision) + " · " +
                    stringResource(R.string.collaboration_room_members, summary.memberCount) + " · " +
                    summary.doneCount + "/" + summary.taskCount,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun RoomBoardContent(
    room: CollaborationRoom,
    busy: Boolean,
    myFingerprint: String,
    inputs: RoomInputs,
    onInputsChange: (RoomInputs) -> Unit,
    controller: CollaborationRoomController,
    scope: CoroutineScope,
) {
    BoardHeader(room = room, busy = busy, onBack = { controller.closeRoom() }, onRefresh = {
        scope.launch { controller.reconnect() }
    })
    BoardPauseRow(room = room, busy = busy, onToggle = {
        scope.launch { controller.submit(if (room.paused) "resume" else "pause") }
    })
    if (room.tasks.isEmpty()) {
        Text(
            text = stringResource(R.string.collaboration_room_tasks_empty),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    val titles = remember(room.tasks) { room.tasks.associate { it.taskId to it.title } }
    room.tasks.forEach { task ->
        CollaborationTaskCard(
            task = task,
            roomPaused = room.paused,
            busy = busy,
            myFingerprint = myFingerprint,
            dependencyTitles = task.dependsOn.map { id -> titles[id] ?: id.take(8) },
            inputs = inputs,
            onInputsChange = onInputsChange,
            onClaim = {
                onInputsChange(RoomInputs())
                scope.launch { controller.submit(type = "claim", task = task) }
            },
            onConfirmAction = { activeInputs ->
                onInputsChange(RoomInputs())
                scope.launch {
                    controller.submit(
                        type = activeInputs.actionType,
                        task = task,
                        draft = CollaborationRoomDraft(
                            progress = if (activeInputs.actionType == "progress") activeInputs.actionText.trim() else null,
                            reason = if (activeInputs.actionType == "wait_user") activeInputs.actionText.trim() else null,
                            result = if (activeInputs.actionType == "complete") activeInputs.actionText.trim() else null,
                        ),
                    )
                }
            },
        )
    }
    BoardAddTaskForm(
        room = room,
        busy = busy,
        inputs = inputs,
        onInputsChange = onInputsChange,
        onAddTask = {
            val title = inputs.taskTitle.trim()
            val note = inputs.taskNote.trim()
            val deps = inputs.pickedDeps
            onInputsChange(inputs.copy(taskTitle = "", taskNote = "", pickedDeps = emptyList()))
            scope.launch {
                controller.submit(
                    type = "create_task",
                    draft = CollaborationRoomDraft(
                        title = title,
                        note = note.takeIf { it.isNotBlank() },
                        dependsOn = deps.takeIf { it.isNotEmpty() },
                    ),
                )
            }
        },
    )
}

@Composable
private fun BoardHeader(room: CollaborationRoom, busy: Boolean, onBack: () -> Unit, onRefresh: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
    ) {
        MuseCapsuleButton(
            text = stringResource(R.string.collaboration_room_back),
            onClick = onBack,
            enabled = !busy,
            variant = IosCapsuleButtonVariant.Text,
            fillWidth = false,
            size = MuseButtonSize.Compact,
        )
        Text(
            text = room.title,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        MuseCapsuleButton(
            text = stringResource(R.string.collaboration_room_refresh),
            onClick = onRefresh,
            enabled = !busy,
            variant = IosCapsuleButtonVariant.Text,
            fillWidth = false,
            size = MuseButtonSize.Compact,
            leadingIcon = MuseIcons.refresh,
        )
    }
    Text(
        text = stringResource(R.string.collaboration_room_version, room.revision) + " · " +
            stringResource(R.string.collaboration_room_members, room.members.size),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun BoardPauseRow(room: CollaborationRoom, busy: Boolean, onToggle: () -> Unit) {
    if (room.paused) {
        Text(
            text = stringResource(R.string.collaboration_room_paused),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.tertiary,
        )
    }
    MuseCapsuleButton(
        text = stringResource(if (room.paused) R.string.collaboration_room_resume else R.string.collaboration_room_pause),
        onClick = onToggle,
        enabled = !busy,
        variant = IosCapsuleButtonVariant.Secondary,
        fillWidth = false,
        size = MuseButtonSize.Compact,
        leadingIcon = if (room.paused) MuseIcons.play else MuseIcons.pause,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BoardAddTaskForm(
    room: CollaborationRoom,
    busy: Boolean,
    inputs: RoomInputs,
    onInputsChange: (RoomInputs) -> Unit,
    onAddTask: () -> Unit,
) {
    val editable = !busy && !room.paused
    Text(
        text = stringResource(R.string.collaboration_room_add_task),
        style = MaterialTheme.typography.titleSmall,
    )
    MuseTextField(
        value = inputs.taskTitle,
        onValueChange = { onInputsChange(inputs.copy(taskTitle = it)) },
        placeholder = { Text(stringResource(R.string.collaboration_room_task_title_hint)) },
        singleLine = true,
        enabled = editable,
        modifier = Modifier.fillMaxWidth(),
    )
    MuseTextField(
        value = inputs.taskNote,
        onValueChange = { onInputsChange(inputs.copy(taskNote = it)) },
        placeholder = { Text(stringResource(R.string.collaboration_room_task_note_hint)) },
        singleLine = true,
        enabled = editable,
        modifier = Modifier.fillMaxWidth(),
    )
    val candidates = room.tasks.filter { it.status != "done" }
    if (candidates.isNotEmpty()) {
        Text(
            text = stringResource(R.string.collaboration_room_depends_pick),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
        ) {
            candidates.forEach { candidate ->
                DependencyChip(
                    title = candidate.title,
                    picked = candidate.taskId in inputs.pickedDeps,
                    enabled = editable,
                    onClick = {
                        val next = if (candidate.taskId in inputs.pickedDeps) {
                            inputs.pickedDeps - candidate.taskId
                        } else {
                            inputs.pickedDeps + candidate.taskId
                        }
                        onInputsChange(inputs.copy(pickedDeps = next))
                    },
                )
            }
        }
    }
    MuseCapsuleButton(
        text = stringResource(R.string.collaboration_room_add_task),
        onClick = onAddTask,
        enabled = editable && inputs.taskTitle.isNotBlank(),
        fillWidth = false,
        size = MuseButtonSize.Compact,
        leadingIcon = MuseIcons.plus,
    )
}

@Composable
private fun DependencyChip(title: String, picked: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Surface(
        shape = MuseShapes.pill,
        color = if (picked) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = MuseAlpha.mutedSurface)
        },
        modifier = Modifier.clickable(enabled = enabled) { onClick() },
    ) {
        Text(
            text = title.take(16),
            style = MaterialTheme.typography.labelSmall,
            color = if (picked) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.padding(horizontal = MusePaddings.contentGap, vertical = MusePaddings.tinyGap),
        )
    }
}

@Composable
private fun CollaborationTaskCard(
    task: CollaborationRoomTask,
    roomPaused: Boolean,
    busy: Boolean,
    myFingerprint: String,
    dependencyTitles: List<String>,
    inputs: RoomInputs,
    onInputsChange: (RoomInputs) -> Unit,
    onClaim: () -> Unit,
    onConfirmAction: (RoomInputs) -> Unit,
) {
    val isMine = myFingerprint.isNotBlank() && task.owner == myFingerprint
    val actionActive = inputs.actionTaskId == task.taskId
    Surface(
        shape = MuseShapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(MusePaddings.cardInner),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.tinyGap),
        ) {
            TaskHeader(task = task)
            Text(
                text = ownerLabel(task = task, isMine = isMine),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (task.note.isNotBlank()) {
                Text(text = task.note, style = MaterialTheme.typography.bodySmall)
            }
            Text(
                text = if (dependencyTitles.isEmpty()) {
                    stringResource(R.string.collaboration_room_task_depends_none)
                } else {
                    stringResource(R.string.collaboration_room_task_depends, dependencyTitles.joinToString("、"))
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TaskOutcomeLines(task = task)
            if (!roomPaused && task.status == "open") {
                MuseCapsuleButton(
                    text = stringResource(R.string.collaboration_room_claim),
                    onClick = onClaim,
                    enabled = !busy,
                    variant = IosCapsuleButtonVariant.Secondary,
                    fillWidth = false,
                    size = MuseButtonSize.Compact,
                )
            }
            if (isMine && !roomPaused && task.status != "done") {
                TaskActionPicker(busy = busy, actionActive = actionActive) { type ->
                    onInputsChange(inputs.copy(actionTaskId = task.taskId, actionType = type, actionText = ""))
                }
            }
            if (actionActive) {
                TaskActionEditor(
                    actionType = inputs.actionType,
                    actionText = inputs.actionText,
                    busy = busy,
                    onActionTextChange = { onInputsChange(inputs.copy(actionText = it)) },
                    onCancel = { onInputsChange(inputs.copy(actionTaskId = null, actionType = "", actionText = "")) },
                    onConfirm = { onConfirmAction(inputs) },
                )
            }
        }
    }
}

@Composable
private fun TaskHeader(task: CollaborationRoomTask) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
    ) {
        Text(
            text = task.title,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 3,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        CollabChip(text = taskStatusLabel(task.status))
    }
}

@Composable
private fun ownerLabel(task: CollaborationRoomTask, isMine: Boolean): String = when {
    task.owner == null -> stringResource(R.string.collaboration_room_owner_none)
    isMine -> stringResource(R.string.collaboration_room_owner_me)
    else -> stringResource(R.string.collaboration_room_owner_other, task.ownerName.ifBlank { task.owner.take(8) })
}

@Composable
private fun TaskOutcomeLines(task: CollaborationRoomTask) {
    if (task.progress.isNotBlank()) {
        Text(
            text = stringResource(R.string.collaboration_room_progress_label, task.progress),
            style = MaterialTheme.typography.bodySmall,
        )
    }
    task.waitReason?.takeIf(String::isNotBlank)?.let { reason ->
        Text(
            text = stringResource(R.string.collaboration_room_waiting_reason, reason),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.tertiary,
        )
    }
    task.result?.takeIf(String::isNotBlank)?.let { result ->
        Text(
            text = stringResource(R.string.collaboration_room_result, result),
            style = MaterialTheme.typography.bodySmall,
        )
    }
    if (task.alternateResults.isNotEmpty()) {
        Text(
            text = stringResource(R.string.collaboration_room_alternates, task.alternateResults.size),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.tertiary,
        )
    }
    if (task.conflict) {
        Text(
            text = stringResource(R.string.collaboration_room_conflict),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.tertiary,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TaskActionPicker(busy: Boolean, actionActive: Boolean, onPick: (String) -> Unit) {
    if (actionActive) return
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
    ) {
        ActionChip(stringResource(R.string.collaboration_room_progress), !busy) { onPick("progress") }
        ActionChip(stringResource(R.string.collaboration_room_wait_user), !busy) { onPick("wait_user") }
        ActionChip(stringResource(R.string.collaboration_room_return), !busy) { onPick("return") }
        ActionChip(stringResource(R.string.collaboration_room_complete), !busy) { onPick("complete") }
    }
}

@Composable
private fun TaskActionEditor(
    actionType: String,
    actionText: String,
    busy: Boolean,
    onActionTextChange: (String) -> Unit,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    val needsText = actionType != "return"
    if (needsText) {
        MuseTextField(
            value = actionText,
            onValueChange = onActionTextChange,
            placeholder = {
                Text(
                    stringResource(
                        when (actionType) {
                            "progress" -> R.string.collaboration_room_progress_hint
                            "wait_user" -> R.string.collaboration_room_wait_user_hint
                            else -> R.string.collaboration_room_complete_hint
                        },
                    ),
                )
            },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
    ) {
        MuseCapsuleButton(
            text = stringResource(R.string.collaboration_room_submit),
            onClick = onConfirm,
            enabled = !busy && (!needsText || actionText.isNotBlank()),
            fillWidth = false,
            size = MuseButtonSize.Compact,
            loading = busy,
        )
        MuseCapsuleButton(
            text = stringResource(R.string.collaboration_room_cancel),
            onClick = onCancel,
            variant = IosCapsuleButtonVariant.Text,
            fillWidth = false,
            size = MuseButtonSize.Compact,
        )
    }
}

@Composable
private fun ActionChip(text: String, enabled: Boolean, onClick: () -> Unit) {
    MuseCapsuleButton(
        text = text,
        onClick = onClick,
        enabled = enabled,
        variant = IosCapsuleButtonVariant.Secondary,
        fillWidth = false,
        size = MuseButtonSize.Compact,
    )
}

@Composable
private fun CollabChip(text: String) {
    Surface(
        shape = MuseShapes.pill,
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = MuseAlpha.statusTint),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.padding(horizontal = MusePaddings.contentGap, vertical = MusePaddings.tinyGap),
        )
    }
}

@Composable
private fun taskStatusLabel(status: String): String = stringResource(
    when (status) {
        "claimed" -> R.string.collaboration_room_status_claimed
        "in_progress" -> R.string.collaboration_room_status_in_progress
        "waiting_user" -> R.string.collaboration_room_status_waiting_user
        "done" -> R.string.collaboration_room_status_done
        else -> R.string.collaboration_room_status_open
    },
)

@Composable
private fun collabIssueLabel(issue: String, detail: String): String = when (issue) {
    "network" -> stringResource(R.string.collaboration_room_error_network)
    "identity" -> stringResource(R.string.collaboration_room_error_identity)
    "stale" -> stringResource(R.string.collaboration_room_error_stale)
    "owner" -> stringResource(R.string.collaboration_room_error_owner)
    "dependency" -> stringResource(R.string.collaboration_room_error_dependency)
    "paused" -> stringResource(R.string.collaboration_room_error_paused)
    "done" -> stringResource(R.string.collaboration_room_error_done)
    "claimed" -> stringResource(R.string.collaboration_room_error_claimed)
    "waiting" -> stringResource(R.string.collaboration_room_error_waiting)
    "protocol" -> stringResource(R.string.collaboration_room_error_protocol)
    "locked" -> stringResource(R.string.finish_n_collab_room_error_locked)
    "revoked" -> stringResource(R.string.finish_n_collab_room_error_revoked)
    else -> stringResource(R.string.collaboration_room_error_generic, detail.ifBlank { issue })
}
