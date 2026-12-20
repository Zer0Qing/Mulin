package io.zer0.muse.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.zer0.muse.R
import io.zer0.muse.data.proactive.OutcomeState
import io.zer0.muse.data.proactive.PendingThoughtEntity
import io.zer0.muse.data.proactive.ProactiveIntensity
import io.zer0.muse.data.proactive.ThoughtKind
import io.zer0.muse.data.proactive.ThoughtSource
import io.zer0.muse.data.proactive.ThoughtStatus
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseAnchoredMenu
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseChip
import io.zer0.muse.ui.common.form.MuseChipRole
import io.zer0.muse.ui.common.form.MuseChoiceRow
import io.zer0.muse.ui.common.form.MusePageTabs
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.settings.ConfirmDeleteDialog
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.screen.Ui106RolebookSummary
import io.zer0.muse.ui.theme.MuseCornerRadius
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.pill

/**
 * 牵挂账本面板（用户可见、可管理）。
 *
 * 除展示待发送牵挂与今日额度外，支持：
 *  - 标记已完成 / 移除误记牵挂；
 *  - 手动「记一条」主动提醒或关心；
 *  - 查看历史已送达/过期/放弃记录。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProactiveLedgerSheet(
    state: LedgerUiState,
    onIntensityChange: (ProactiveIntensity) -> Unit,
    onResetIntensity: () -> Unit,
    onCooldown: () -> Unit,
    onClearCooldown: () -> Unit,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
    onCompleteThought: (String) -> Unit = {},
    onDropThought: (String) -> Unit = {},
    onAddThought: (seed: String, kind: ThoughtKind, triggerAt: Long?) -> Unit = { _, _, _ -> },
    onEditThought: (id: String, seed: String, kind: ThoughtKind, triggerAt: Long?) -> Unit = { _, _, _, _ -> },
) {
    var activeTab by rememberSaveable { mutableIntStateOf(0) }
    var deliveryId by rememberSaveable { mutableStateOf<String?>(null) }
    val selectedDelivery = state.deliveries.firstOrNull { it.id == deliveryId }
    if (selectedDelivery != null) {
        MuseDialog(
            title = stringResource(R.string.ui107_rolebook_ledger_deliveries),
            onDismissRequest = { deliveryId = null },
            content = { SelectionContainer { Text(selectedDelivery.content) } },
        )
    }
    var showAddDialog by rememberSaveable { mutableStateOf(false) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    val editing = state.thoughts.firstOrNull { it.id == editingId }
    var deletingId by rememberSaveable { mutableStateOf<String?>(null) }
    var controlsExpanded by rememberSaveable { mutableStateOf(false) }
    val deleting = state.thoughts.firstOrNull { it.id == deletingId }
    val coolingDown = state.cooldownUntil > state.now

    deleting?.let { thought ->
        ConfirmDeleteDialog(
            title = stringResource(R.string.proactive_ledger_delete),
            itemName = thought.seed,
            onConfirm = {
                onDropThought(thought.id)
                deletingId = null
            },
            onDismiss = { deletingId = null },
        )
    }

    if (showAddDialog || editing != null) {
        AddThoughtDialog(
            initial = editing,
            onDismiss = {
                showAddDialog = false
                editingId = null
            },
            onConfirm = { seed, kind, triggerAt ->
                if (editing == null) {
                    onAddThought(seed, kind, triggerAt)
                } else {
                    onEditThought(editing.id, seed, kind, triggerAt)
                }
                showAddDialog = false
                editingId = null
            },
        )
    }

    MuseBottomSheet(
        onDismissRequest = onDismiss,
        scrollContent = false,
        headerContent = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.settings_proactive_v2_ledger),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                MuseTactileButton(
                    icon = MuseIcons.plus,
                    onClick = {
                        editingId = null
                        showAddDialog = true
                    },
                    contentDescription = stringResource(R.string.proactive_ledger_add_btn),
                    size = MuseIconSizes.touchTarget,
                )
            }
        },
    ) {
        val displayed = if (activeTab == 0) state.thoughts else state.historyThoughts
        val status = when {
            coolingDown -> stringResource(R.string.settings_proactive_v2_cooldown_sub)
            state.intensity.unlimited -> stringResource(R.string.settings_proactive_v2_budget_unlimited)
            else -> stringResource(R.string.settings_proactive_v2_budget, state.remainingBudget.toInt().coerceAtLeast(0))
        }
        LazyColumn(Modifier.fillMaxWidth()) {
            item(key = "ledger_status") {
                Ui106RolebookSummary(title = status)
            }
            item(key = "ledger_controls") {
                val expandedLabel = stringResource(if (controlsExpanded) R.string.common_collapse else R.string.common_expand)
                MuseListItem(
                    modifier = Modifier.semantics { stateDescription = expandedLabel },
                    headlineContent = { Text(stringResource(R.string.settings_proactive_v2_intensity)) },
                    supportingContent = if (controlsExpanded) null else {
                        { Text(stringResource(state.intensity.labelRes())) }
                    },
                    trailingContent = {
                        Icon(
                            imageVector = if (controlsExpanded) MuseIcons.chevronUp else MuseIcons.chevronDown,
                            contentDescription = null,
                        )
                    },
                    onClick = { controlsExpanded = !controlsExpanded },
                )
                if (controlsExpanded) {
                    IntensityRow(current = state.intensity, onSelect = onIntensityChange)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                        MuseCapsuleButton(
                            text = stringResource(R.string.settings_proactive_v2_reset),
                            onClick = onResetIntensity,
                            variant = IosCapsuleButtonVariant.Text,
                            fillWidth = false,
                        )
                        MuseCapsuleButton(
                            text = stringResource(
                                if (coolingDown) R.string.settings_proactive_v2_resume else R.string.settings_proactive_v2_cooldown,
                            ),
                            onClick = if (coolingDown) onClearCooldown else onCooldown,
                            variant = IosCapsuleButtonVariant.Text,
                            fillWidth = false,
                            labelMaxLines = 2,
                        )
                    }
                }
            }
            item(key = "ledger_tabs") {
                MusePageTabs(
                    tabs = listOf(
                        stringResource(R.string.proactive_ledger_tab_open, state.thoughts.size),
                        stringResource(R.string.proactive_ledger_tab_history, state.historyThoughts.size + state.deliveries.size),
                    ),
                    selectedIndex = activeTab,
                    onSelect = { activeTab = it },
                    backgroundColor = MaterialTheme.colorScheme.surface,
                )
            }
            if (state.loading || state.readFailed) {
                item(key = "ledger_read_status") {
                    Box(
                        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {
                            liveRegion = LiveRegionMode.Polite
                        },
                    ) {
                        if (state.loading) {
                            MuseLoadingState(message = stringResource(R.string.settings_agent_loading))
                        } else {
                            MuseErrorStateBox(message = stringResource(R.string.common_load_failed), onRetry = onRetry)
                        }
                    }
                }
            }
            if (displayed.isEmpty() && !state.loading && !state.readFailed && (activeTab == 0 || state.deliveries.isEmpty())) {
                item(key = "ledger_empty") {
                    Text(
                        text = stringResource(
                            if (activeTab == 0) R.string.settings_proactive_v2_empty else R.string.proactive_ledger_history_empty,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = MuseSpacing.md),
                    )
                }
            }
            if (activeTab == 1 && state.deliveries.isNotEmpty()) {
                item(key = "ledger_deliveries") {
                    Text(
                        stringResource(R.string.ui107_rolebook_ledger_deliveries),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(vertical = MuseSpacing.sm),
                    )
                }
                items(state.deliveries, key = { "ledger_delivery_${it.id}" }) { record ->
                    val time = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
                        .format(java.util.Date(record.sentAt))
                    val status = stringResource(when (record.state) {
                        OutcomeState.PENDING -> R.string.ui107_rolebook_ledger_sent
                        OutcomeState.OPENED -> R.string.ui107_rolebook_ledger_opened
                        OutcomeState.REPLIED -> R.string.ui107_rolebook_ledger_replied
                        OutcomeState.DISMISSED -> R.string.ui107_rolebook_ledger_dismissed
                        OutcomeState.EXPIRED -> R.string.ui107_rolebook_ledger_expired
                    })
                    MuseListItem(
                        onClick = { deliveryId = record.id },
                        headlineContent = {
                            Text(record.content, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        },
                        supportingContent = { Text("$time · $status") },
                    )
                }
            }
            items(displayed, key = { "ledger_thought_${it.id}" }) { thought ->
                ThoughtCardRow(
                    thought = thought,
                    now = state.now,
                    isOpenTab = activeTab == 0,
                    onComplete = { onCompleteThought(thought.id) },
                    onDrop = { deletingId = thought.id },
                    onEdit = { editingId = thought.id },
                )
            }
        }
    }
}

/** 面板的全部展示状态。新增字段均带默认值以保持已有调用兼容。 */
data class LedgerUiState(
    val thoughts: List<PendingThoughtEntity>,
    val intensity: ProactiveIntensity,
    val remainingBudget: Float,
    val cooldownUntil: Long,
    val now: Long,
    val historyThoughts: List<PendingThoughtEntity> = emptyList(),
    val deliveries: List<LedgerDeliveryRecord> = emptyList(),
    val loading: Boolean = false,
    val readFailed: Boolean = false,
)

data class LedgerDeliveryRecord(val id: String, val content: String, val sentAt: Long, val state: OutcomeState)

/**
 * 填充比例：第 [index] 档占轨道的多少。
 */
internal fun intensityFillFraction(index: Int, count: Int): Float {
    if (count <= 0) return 0f
    return (index.coerceIn(0, count - 1) + 1f) / count.toFloat()
}

/**
 * 把手中心落点比例。
 */
internal fun intensityHandleFraction(index: Int, count: Int): Float {
    if (count <= 0) return 0f
    return (index.coerceIn(0, count - 1) + 0.5f) / count.toFloat()
}

@Composable
internal fun IntensityRow(current: ProactiveIntensity, onSelect: (ProactiveIntensity) -> Unit) {
    val levels = ProactiveIntensity.entries
    val labels = levels.map { stringResource(it.labelRes()) }
    val textMeasurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelMedium
    val widestLabel = labels.maxOf { textMeasurer.measure(AnnotatedString(it), labelStyle, maxLines = 1).size.width }
    val minimumCellWidth = maxOf(
        MuseIconSizes.touchTarget,
        with(LocalDensity.current) { widestLabel.toDp() } + MuseSpacing.xs * 2,
    )
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= minimumCellWidth * levels.size) {
            IntensityTrack(labels, current, onSelect)
        } else {
            Column(
                modifier = Modifier.fillMaxWidth().selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            ) {
                levels.forEachIndexed { index, level ->
                    MuseChoiceRow(title = labels[index], selected = level == current) {
                        if (level != current) onSelect(level)
                    }
                }
            }
        }
    }
}

@Composable
private fun IntensityTrack(labels: List<String>, current: ProactiveIntensity, onSelect: (ProactiveIntensity) -> Unit) {
    val levels = ProactiveIntensity.entries
    val selectedIndex = levels.indexOf(current)
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
        Box(
            Modifier.fillMaxWidth().height(MuseSpacing.xs)
                .background(MaterialTheme.colorScheme.surfaceVariant, MuseShapes.pill),
        ) {
            Box(
                Modifier.fillMaxWidth(intensityFillFraction(selectedIndex, levels.size))
                    .height(MuseSpacing.xs)
                    .background(MaterialTheme.colorScheme.primary, MuseShapes.pill),
            )
        }
        Row(Modifier.fillMaxWidth().selectableGroup(), verticalAlignment = Alignment.CenterVertically) {
            levels.forEachIndexed { index, level ->
                val selected = level == current
                val colors = MaterialTheme.colorScheme
                Box(
                    Modifier.weight(1f).heightIn(min = MuseIconSizes.touchTarget).clip(MuseShapes.small)
                        .selectable(selected = selected, role = Role.RadioButton) { if (!selected) onSelect(level) },
                    contentAlignment = Alignment.Center,
                ) {
                    val labelModifier = if (selected) {
                        Modifier.background(colors.primaryContainer, MuseShapes.small)
                    } else {
                        Modifier
                    }
                    Text(
                        text = labels[index],
                        style = MaterialTheme.typography.labelMedium,
                        color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = labelModifier.padding(horizontal = MuseSpacing.xs, vertical = MuseSpacing.xs),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ThoughtCardRow(
    thought: PendingThoughtEntity,
    now: Long,
    isOpenTab: Boolean,
    onComplete: () -> Unit,
    onDrop: () -> Unit,
    onEdit: () -> Unit,
) {
    val evidence = remember(thought.sourceRef) {
        io.zer0.muse.data.proactive.FollowUpEvidence.fromSourceRef(thought.sourceRef)
    }
    var actionsOpen by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = MuseSpacing.md),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
    ) {
        Text(
            text = thought.seed,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            BadgePill(label = stringResource(thought.kindEnum().labelRes()), accent = true)
            BadgePill(label = stringResource(thought.sourceEnum().labelRes()), accent = false)
            if (!isOpenTab) {
                BadgePill(label = stringResource(thought.statusEnum().labelRes()), accent = false)
            } else if (thought.surfaceCount > 0) {
                BadgePill(label = stringResource(R.string.proactive_ledger_surfaced_count, thought.surfaceCount), accent = false)
            }
        }
        thought.triggerAt?.let { scheduledAt ->
            val formatted = remember(scheduledAt) {
                java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
                    .format(java.util.Date(scheduledAt))
            }
            val label = if (scheduledAt <= now) R.string.proactive_ledger_scheduled_due else R.string.proactive_ledger_scheduled_at
            Text(stringResource(label, formatted), style = MaterialTheme.typography.bodySmall)
        }
        (evidence?.eventEnd ?: evidence?.eventStart)?.let { time ->
            Text(time, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!isOpenTab) {
            thought.lastSurfacedAt?.let { lastMentioned ->
                val formatted = remember(lastMentioned) {
                    java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
                        .format(java.util.Date(lastMentioned))
                }
                Text(
                    stringResource(R.string.ui106_rolebook_last_mentioned, formatted),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Text(
            text = describeAge(thought, now),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (isOpenTab) {
            Row(Modifier.align(Alignment.End), verticalAlignment = Alignment.CenterVertically) {
                MuseTactileButton(
                    icon = MuseIcons.check,
                    onClick = onComplete,
                    contentDescription = stringResource(R.string.proactive_ledger_mark_done),
                    size = MuseIconSizes.touchTarget,
                )
                Box {
                    MuseTactileButton(
                        icon = MuseIcons.moreHorizontal,
                        onClick = { actionsOpen = true },
                        contentDescription = stringResource(R.string.settings_mcp_more),
                        size = MuseIconSizes.touchTarget,
                    )
                    MuseAnchoredMenu(expanded = actionsOpen, onDismissRequest = { actionsOpen = false }, alignEnd = true) {
                        MuseListItem(
                            headlineContent = { Text(stringResource(R.string.daily_briefing_edit_follow_up)) },
                            onClick = {
                                actionsOpen = false
                                onEdit()
                            },
                        )
                        MuseListItem(
                            headlineContent = {
                                Text(stringResource(R.string.proactive_ledger_delete), color = MaterialTheme.colorScheme.error)
                            },
                            onClick = {
                                actionsOpen = false
                                onDrop()
                            },
                        )
                    }
                }
            }
        }
    }
    MuseDivider(startIndent = MuseSpacing.xs)
}

@Composable
private fun BadgePill(label: String, accent: Boolean) {
    Box(
        modifier = Modifier
            .background(
                color = if (accent) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(MuseCornerRadius.BUBBLE_TAIL.dp),
            )
            .padding(horizontal = MuseSpacing.xs, vertical = MuseSpacing.xxs),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (accent) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AddThoughtDialog(
    onDismiss: () -> Unit,
    onConfirm: (seed: String, kind: ThoughtKind, triggerAt: Long?) -> Unit,
    initial: PendingThoughtEntity? = null,
) {
    var seed by rememberSaveable(initial?.id) { mutableStateOf(initial?.seed.orEmpty()) }
    var selectedKind by rememberSaveable(initial?.id) { mutableStateOf(initial?.kindEnum() ?: ThoughtKind.REMINDER) }
    var selectedScheduleIndex by rememberSaveable(initial?.id) { mutableIntStateOf(if (initial == null) 0 else -1) }
    val selectableKinds = listOf(ThoughtKind.REMINDER, ThoughtKind.FOLLOW_UP, ThoughtKind.CARE, ThoughtKind.SHARE)
    val scheduleLabels = listOf(
        R.string.proactive_ledger_schedule_none,
        R.string.proactive_ledger_schedule_30m,
        R.string.proactive_ledger_schedule_2h,
        R.string.proactive_ledger_schedule_tomorrow_morning,
    )

    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(if (initial == null) R.string.proactive_ledger_add_title else R.string.daily_briefing_edit_follow_up),
        content = {
            Column(modifier = Modifier.fillMaxWidth()) {
                MuseTextField(
                    value = seed,
                    onValueChange = { seed = it },
                    label = { Text(stringResource(R.string.proactive_ledger_add_seed_label)) },
                    placeholder = { Text(stringResource(R.string.proactive_ledger_add_seed_hint)) },
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.size(MuseSpacing.md))
                Text(
                    text = stringResource(R.string.proactive_ledger_add_kind_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.size(MuseSpacing.xs))
                FlowRow(
                    modifier = Modifier.selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    selectableKinds.forEach { kind ->
                        MuseChip(
                            chipRole = MuseChipRole.RadioButton,
                            label = stringResource(kind.labelRes()),
                            selected = kind == selectedKind,
                            onClick = { selectedKind = kind },
                        )
                    }
                }
                Spacer(Modifier.size(MuseSpacing.md))
                Text(
                    text = stringResource(R.string.proactive_ledger_add_schedule_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.size(MuseSpacing.xs))
                FlowRow(
                    modifier = Modifier.selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    scheduleLabels.forEachIndexed { idx, labelRes ->
                        MuseChip(
                            chipRole = MuseChipRole.RadioButton,
                            label = stringResource(labelRes),
                            selected = idx == selectedScheduleIndex,
                            onClick = { selectedScheduleIndex = idx },
                        )
                    }
                }
            }
        },
        confirmText = stringResource(R.string.common_save),
        confirmEnabled = seed.isNotBlank(),
        onConfirm = {
            val trimmed = seed.trim()
            if (trimmed.isNotEmpty()) {
                val now = System.currentTimeMillis()
                val triggerAt = when (selectedScheduleIndex) {
                    -1 -> initial?.triggerAt
                    1 -> now + 30L * 60_000L
                    2 -> now + 2L * 3_600_000L
                    3 -> java.util.Calendar.getInstance().apply {
                        timeInMillis = now
                        add(java.util.Calendar.DAY_OF_YEAR, 1)
                        set(java.util.Calendar.HOUR_OF_DAY, 9)
                        set(java.util.Calendar.MINUTE, 0)
                        set(java.util.Calendar.SECOND, 0)
                        set(java.util.Calendar.MILLISECOND, 0)
                    }.timeInMillis
                    else -> null
                }
                onConfirm(if (seed == initial?.seed) seed else trimmed, selectedKind, triggerAt)
            }
        },
        dismissText = stringResource(R.string.common_cancel),
        onDismiss = onDismiss,
    )
}

@Composable
private fun describeAge(thought: PendingThoughtEntity, now: Long): String {
    val hours = (now - thought.createdAt).coerceAtLeast(0L) / 3_600_000L
    return when {
        hours < 1 -> stringResource(R.string.proactive_ledger_age_now)
        hours < 24 -> stringResource(R.string.proactive_ledger_age_hours, hours)
        else -> stringResource(R.string.proactive_ledger_age_days, hours / 24)
    }
}

private fun ProactiveIntensity.labelRes(): Int = when (this) {
    ProactiveIntensity.QUIET -> R.string.proactive_intensity_quiet
    ProactiveIntensity.RESERVED -> R.string.proactive_intensity_reserved
    ProactiveIntensity.STANDARD -> R.string.proactive_intensity_standard
    ProactiveIntensity.ACTIVE -> R.string.proactive_intensity_active
    ProactiveIntensity.CLINGY -> R.string.proactive_intensity_clingy
}

private fun ThoughtKind.labelRes(): Int = when (this) {
    ThoughtKind.REMINDER -> R.string.proactive_kind_reminder
    ThoughtKind.FOLLOW_UP -> R.string.proactive_kind_follow_up
    ThoughtKind.CARE -> R.string.proactive_kind_care
    ThoughtKind.SHARE -> R.string.common_share
    ThoughtKind.MILESTONE -> R.string.proactive_kind_reminder
}

private fun ThoughtSource.labelRes(): Int = when (this) {
    ThoughtSource.CONVERSATION -> R.string.proactive_ledger_source_conversation
    ThoughtSource.MEMORY -> R.string.proactive_ledger_source_memory
    ThoughtSource.MILESTONE -> R.string.proactive_ledger_source_conversation
    ThoughtSource.USER_DEFINED -> R.string.proactive_ledger_source_manual
}

private fun ThoughtStatus.labelRes(): Int = when (this) {
    ThoughtStatus.OPEN -> R.string.proactive_ledger_status_open
    ThoughtStatus.DONE -> R.string.proactive_ledger_status_done
    ThoughtStatus.EXPIRED -> R.string.proactive_ledger_status_expired
    ThoughtStatus.DROPPED -> R.string.proactive_ledger_status_dropped
}
