@file:OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)

package io.zer0.muse.ui.settings

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.ai.core.ModelReference
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.AgentTeam
import io.zer0.muse.data.MultiAgentConfig
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.TeamReviewSettings
import io.zer0.muse.data.TeamReviewTarget
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.tools.DelegationContract
import io.zer0.muse.ui.assistant.ModelSwitchSheet
import io.zer0.muse.ui.chat.ListActionFeedback
import io.zer0.muse.ui.chat.rememberListAction
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseChip
import io.zer0.muse.ui.common.form.MuseChipRole
import io.zer0.muse.ui.common.form.MuseDropdown
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.settings.ConfirmDeleteDialog
import io.zer0.muse.ui.common.settings.SectionLabel
import io.zer0.muse.ui.common.settings.SettingsSliderRow
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.theme.MuseHaptics
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.bodyMediumStrong
import io.zer0.muse.ui.theme.largeCard
import io.zer0.muse.ui.theme.titleSmallStrong
import java.util.UUID
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/**
 * v1.25: 多 Agent 协作团队管理页。
 *
 * 功能:
 *  - 总开关:启用/禁用多 Agent 协作
 *  - 团队列表:展示名称、成员与委派规则
 *  - 点击团队编辑,长按/点击删除图标删除(需确认)
 *  - 底部「新建团队」胶囊按钮
 */
@Composable
fun MultiAgentSettingsPage(
    onBack: () -> Unit,
    initialTeamId: String? = null,
    onOpenAgentDm: (() -> Unit)? = null,
) {
    val settings: SettingsRepository = koinInject()
    val assistantRepository: AssistantRepository = koinInject()
    val loadedConfig by settings.multiAgentConfigFlow.collectAsStateWithLifecycle(initialValue = null)
    val config = loadedConfig ?: MultiAgentConfig()
    val assistants by assistantRepository.observeAll.collectAsStateWithLifecycle(initialValue = null)
    val review by settings.teamReviewSettingsFlow.collectAsStateWithLifecycle(initialValue = null)
    val reviewToggle = rememberListAction()
    val scope = rememberCoroutineScope()

    var editingTeam by remember { mutableStateOf<AgentTeam?>(null) }
    var pendingTeamId by remember(initialTeamId) { mutableStateOf(initialTeamId) }
    var teamToDelete by remember { mutableStateOf<AgentTeam?>(null) }
    var showReviewModelSheet by remember { mutableStateOf(false) }
    val unnamedTeam = stringResource(R.string.settings_multi_agent_unnamed_team)
    val missingTeam = stringResource(R.string.settings_multi_agent_team_unavailable)
    val saveFailed = stringResource(R.string.common_save_failed)

    LaunchedEffect(loadedConfig, pendingTeamId) {
        val id = pendingTeamId ?: return@LaunchedEffect
        val stored = loadedConfig ?: return@LaunchedEffect
        pendingTeamId = null
        val team = stored.teams.firstOrNull { it.id == id }
        if (team == null) MuseToast.show(missingTeam) else editingTeam = team
    }

    fun updateConfig(block: (MultiAgentConfig) -> MultiAgentConfig) {
        // M3: 用原子更新方法,避免读-改-写竞态
        scope.launch {
            resultOf { settings.updateMultiAgentConfig(block) }.onError { _, cause ->
                Logger.w("MultiAgentSettings", "Could not save collaboration settings", cause)
                MuseToast.show(saveFailed)
            }
        }
    }

    SettingsSubPageScaffold(
        title = stringResource(R.string.settings_multi_agent_title),
        onBack = onBack,
        headerActions = {
            if (loadedConfig?.teams?.isNotEmpty() == true) {
                MuseTactileButton(
                    icon = MuseIcons.plus,
                    onClick = { editingTeam = AgentTeam(id = "") },
                    contentDescription = stringResource(R.string.settings_multi_agent_new_team),
                    tint = MaterialTheme.colorScheme.primary,
                    size = MusePaddings.touchTarget,
                )
            }
        },
    ) {
        if (loadedConfig == null) {
            item(key = "multi_agent_loading") { MuseLoadingState() }
            return@SettingsSubPageScaffold
        }
        item(key = "multi_agent_enable") {
            CardGroup {
                switchItem(
                    key = "enable_multi_agent",
                    title = stringResource(R.string.settings_multi_agent_enable),
                    checked = config.enabled,
                    onCheckedChange = { v -> updateConfig { it.copy(enabled = v) } },
                    leadingContent = {
                        Icon(
                            imageVector = MuseIcons.users,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                )
            }
        }

        item(key = "multi_agent_team_header") {
            SectionLabel(stringResource(R.string.settings_multi_agent_team_list))
        }

        if (config.teams.isEmpty()) {
            item(key = "multi_agent_teams_empty") {
                MuseEmptyState(
                    icon = MuseIcons.users,
                    title = stringResource(R.string.settings_multi_agent_no_team),
                    actionText = stringResource(R.string.settings_multi_agent_new_team),
                    onAction = { editingTeam = AgentTeam(id = "") },
                )
            }
        } else {
            items(
                items = config.teams,
                key = { it.id },
            ) { team ->
                TeamCard(
                    team = team,
                    assistants = assistants ?: emptyList(),
                    onClick = { editingTeam = team },
                    onDelete = { teamToDelete = team },
                )
            }
        }

        item(key = "multi_agent_review") {
            val reviewSettings = review ?: return@item
            val reviewModelName = reviewSettings.modelSummary()
            CardGroup(title = { Text(stringResource(R.string.ui106_rolebook_review_section)) }) {
                switchItem(
                    key = "llm_review_toggle",
                    title = stringResource(R.string.multi_agent_llm_review_enabled),
                    checked = reviewSettings.enabled,
                    enabled = !reviewToggle.pending,
                    onCheckedChange = { enabled ->
                        reviewToggle.submit(onSuccess = {}) {
                            saveReviewSetting { settings.saveLlmReviewEnabled(enabled) }
                        }
                    },
                    leadingContent = {
                        Icon(
                            imageVector = MuseIcons.user,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                )
                navigationItem(
                    key = "llm_review_model",
                    title = stringResource(R.string.multi_agent_llm_review_model),
                    subtitle = reviewModelName,
                    leadingContent = {
                        Icon(
                            imageVector = MuseIcons.user,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                    onClick = { showReviewModelSheet = true },
                )
                if (reviewToggle.pending || reviewToggle.failed) {
                    content(key = "llm_review_toggle_feedback") {
                        ListActionFeedback(reviewToggle, R.string.common_save_failed)
                    }
                }
            }
        }

        if (onOpenAgentDm != null) {
            item(key = "multi_agent_handoffs") {
                CardGroup {
                    navigationItem(
                        key = "multi_agent_open_handoffs",
                        title = stringResource(R.string.ui107_rolebook_team_handoffs),
                        onClick = onOpenAgentDm,
                    )
                }
            }
        }

        item(key = "multi_agent_writing_template") {
            val writingTeamName = stringResource(R.string.settings_multi_agent_writing_team_name)
            val writingTeamDesc = stringResource(R.string.settings_multi_agent_writing_team_desc)
            CardGroup {
                navigationItem(
                    key = "writing_team_template",
                    title = stringResource(R.string.settings_multi_agent_writing_team_template),
                    leadingContent = {
                        Icon(
                            imageVector = MuseIcons.edit,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                    onClick = {
                        editingTeam = AgentTeam(id = "", name = writingTeamName, description = writingTeamDesc)
                    },
                )
            }
        }

        item(key = "multi_agent_pause_policy") {
            CardGroup(title = { Text(stringResource(R.string.delegation_pause_section_title)) }) {
                switchItem(
                    key = "pause_before_team",
                    title = stringResource(R.string.delegation_pause_before_team),
                    checked = config.pausePolicy.pauseBeforeTeam,
                    onCheckedChange = { v ->
                        updateConfig { it.copy(pausePolicy = it.pausePolicy.copy(pauseBeforeTeam = v)) }
                    },
                )
                switchItem(
                    key = "pause_before_member",
                    title = stringResource(R.string.delegation_pause_before_member),
                    checked = config.pausePolicy.pauseBeforeEachMember,
                    onCheckedChange = { v ->
                        updateConfig { it.copy(pausePolicy = it.pausePolicy.copy(pauseBeforeEachMember = v)) }
                    },
                )
                switchItem(
                    key = "pause_intermediate",
                    title = stringResource(R.string.delegation_pause_intermediate),
                    checked = config.pausePolicy.pauseOnIntermediateResult,
                    onCheckedChange = { v ->
                        updateConfig { it.copy(pausePolicy = it.pausePolicy.copy(pauseOnIntermediateResult = v)) }
                    },
                )
                switchItem(
                    key = "pause_high_risk",
                    title = stringResource(R.string.delegation_pause_high_risk),
                    checked = config.pausePolicy.pauseOnHighRisk,
                    onCheckedChange = { v ->
                        updateConfig { it.copy(pausePolicy = it.pausePolicy.copy(pauseOnHighRisk = v)) }
                    },
                )
                content(key = "pause_timeout") {
                    DelegationTimeoutSliderRow(
                        timeoutSec = config.pausePolicy.autoTimeoutSec,
                        onValueChange = { newSec ->
                            updateConfig { it.copy(pausePolicy = it.pausePolicy.copy(autoTimeoutSec = newSec)) }
                        },
                    )
                }
            }
        }
    }

    editingTeam?.let { team ->
        key(team.id) {
            TeamEditDialog(
                team = team,
                assistants = assistants.orEmpty(),
                onDismiss = { editingTeam = null },
                onSave = { saved ->
                    val now = System.currentTimeMillis()
                    val finalTeam = if (team.id.isBlank()) {
                        saved.copy(id = UUID.randomUUID().toString(), createdAt = now, updatedAt = now)
                    } else {
                        saved.copy(updatedAt = now)
                    }
                    settings.applyTeamChange { applyCollaborationTeamEdit(it, team, finalTeam) }
                },
            )
        }
    }

    teamToDelete?.let { team ->
        key(team.id) {
            val deletion = rememberListAction()
            ConfirmDeleteDialog(
                title = stringResource(R.string.settings_multi_agent_delete_team),
                itemName = team.name.ifBlank { unnamedTeam },
                onConfirm = {
                    deletion.submit(onSuccess = { teamToDelete = null }) {
                        settings.applyTeamChange { config ->
                            config.copy(
                                teams = config.teams.filterNot { it.id == team.id },
                                defaultTeamId = config.defaultTeamId.takeUnless { it == team.id },
                            )
                        }
                    }
                },
                onDismiss = { teamToDelete = null },
                deleting = deletion.pending,
                errorMessage = if (deletion.failed) stringResource(R.string.chat_message_delete_failed) else null,
            )
        }
    }

    val reviewSettings = review
    if (showReviewModelSheet && reviewSettings != null) {
        ReviewModelSheet(reviewSettings, onDismiss = { showReviewModelSheet = false }, save = settings::saveTeamReviewModel)
    }
}

@Composable
private fun ReviewModelSheet(review: TeamReviewSettings, onDismiss: () -> Unit, save: suspend (ModelReference?) -> Unit) {
    val action = rememberListAction()
    var browsedProvider by rememberSaveable { mutableStateOf(review.target?.provider?.id) }
    val provider = review.choices.firstOrNull { it.id == browsedProvider } ?: review.choices.firstOrNull()
    fun submit(reference: ModelReference?) {
        action.submit(onSuccess = onDismiss) { saveReviewSetting { save(reference) } }
    }
    fun select(modelId: String?) {
        if (provider != null && modelId != null) submit(ModelReference(provider.id, modelId))
    }
    ModelSwitchSheet(
        providers = review.choices,
        activeProviderId = provider?.id,
        selectedModelId = review.target?.takeIf { !review.followsMainModel && it.provider.id == provider?.id }?.model?.id,
        onPickProvider = { if (!action.pending) browsedProvider = it },
        onPickModel = ::select,
        onPickDefaultModel = { select(provider?.models?.firstOrNull()?.id) },
        onRefreshModels = null,
        isFetchingModels = false,
        fetchModelsError = null,
        onDismiss = { if (!action.pending) onDismiss() },
        markDefaultWhenUnspecified = false,
        dismissOnSelection = false,
        contentHeader = {
            MuseCapsuleButton(
                text = stringResource(R.string.multi_agent_llm_review_follow_main),
                onClick = { submit(null) },
                enabled = !action.pending,
                variant = IosCapsuleButtonVariant.Secondary,
            )
            Text(review.mainModel?.label() ?: stringResource(R.string.multi_agent_llm_review_unavailable))
            ListActionFeedback(action, R.string.common_save_failed)
        },
    )
}

@Composable
private fun TeamReviewSettings.modelSummary(): String {
    val name = target?.label() ?: stringResource(R.string.multi_agent_llm_review_unavailable)
    return if (followsMainModel) stringResource(R.string.multi_agent_llm_review_follow_summary, name) else name
}

@Composable
private fun TeamReviewTarget.label() = stringResource(R.string.multi_agent_llm_review_destination, providerName, modelName)

private suspend fun saveReviewSetting(save: suspend () -> Unit): Boolean =
    resultOf { save() }.onError { _, cause -> Logger.w("MultiAgentSettings", "Could not save review settings", cause) }.isSuccess

/**
 * 团队卡片把成员和委派方式放在描述前面。
 */
@Composable
private fun TeamCard(team: AgentTeam, assistants: List<AssistantEntity>, onClick: () -> Unit, onDelete: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    val unnamedTeam = stringResource(R.string.settings_multi_agent_unnamed_team)
    val members = remember(team.memberIds, assistants) {
        team.memberIds.mapNotNull { id -> assistants.find { it.id == id } }
    }

    MuseSurface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MuseShapes.largeCard)
            .combinedClickable(
                onClick = onClick,
                onLongClick = {
                    MuseHaptics.medium(haptic)
                    onDelete()
                },
            ),
        shape = MuseShapes.largeCard,
        color = MaterialTheme.colorScheme.surface,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = MusePaddings.touchTarget).padding(MusePaddings.cardInner),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            ) {
                Text(
                    text = team.name.ifBlank { unnamedTeam },
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = if (team.memberIds.isEmpty()) {
                        stringResource(R.string.settings_multi_agent_no_members)
                    } else {
                        stringResource(R.string.ui106_rolebook_members_count, team.memberIds.size)
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (members.isNotEmpty()) {
                    Text(
                        members.joinToString(", ") { it.name },
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = if (team.workflow?.nodes.isNullOrEmpty()) {
                        stringResource(R.string.settings_multi_agent_no_workflow)
                    } else {
                        stringResource(R.string.settings_multi_agent_workflow)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (team.description.isNotBlank()) {
                    Text(
                        text = team.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            MuseTactileButton(
                icon = MuseIcons.trash,
                onClick = onDelete,
                contentDescription = stringResource(R.string.settings_multi_agent_delete_team),
                size = MusePaddings.touchTarget,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * 团队创建/编辑弹窗:名称、描述、成员多选、工作流编排。
 *
 * v1.0.19: 此弹窗内嵌的工作流节点编辑(聚合策略 / 节点列表 / 节点增删改 / 依赖管理)
 *  为工作流编排的首选入口,用户体验连贯(无需跳转全屏页)。
 */
@Composable
private fun TeamEditDialog(
    team: AgentTeam,
    assistants: List<AssistantEntity>,
    onDismiss: () -> Unit,
    onSave: suspend (AgentTeam) -> Boolean,
) {
    // 前端修复 (持久化-9): 表单草稿改 rememberSaveable,key 用 team.id(稳定标识)而非 team 实例;
    // String 字段(name/description)直接 saveable
    var name by rememberSaveable(team.id) { mutableStateOf(team.name) }
    var description by rememberSaveable(team.id) { mutableStateOf(team.description) }
    // selectedIds(Set)/workflow 为复杂类型,无法直接 saveable,保持 remember(临时弹窗草稿,重建后回退原值可接受)
    var selectedIds by remember(team.id) { mutableStateOf(team.memberIds.toSet()) }
    var workflow by remember(team.id) { mutableStateOf(team.workflow ?: DelegationContract.TeamWorkflow()) }
    var editingNode by remember { mutableStateOf<DelegationContract.TeamWorkflowNode?>(null) }
    var nameError by remember { mutableStateOf(false) }
    var workflowError by remember { mutableStateOf(false) }
    val saving = rememberListAction()
    val dismiss = { if (!saving.pending) onDismiss() }

    MuseDialog(
        onDismissRequest = dismiss,
        title = if (team.id.isBlank()) {
            stringResource(
                R.string.settings_multi_agent_new_team,
            )
        } else {
            stringResource(R.string.settings_multi_agent_edit_team)
        },
        content = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                MuseTextField(
                    value = name,
                    enabled = !saving.pending,
                    onValueChange = {
                        name = it
                        nameError = it.isBlank()
                    },
                    label = { Text(stringResource(R.string.settings_multi_agent_team_name)) },
                    placeholder = { Text(stringResource(R.string.settings_multi_agent_team_name_hint)) },
                    singleLine = true,
                    isError = nameError,
                    supportingText = if (nameError) {
                        { Text(stringResource(R.string.settings_multi_agent_team_name_empty)) }
                    } else {
                        null
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                MuseTextField(
                    value = description,
                    enabled = !saving.pending,
                    onValueChange = { description = it },
                    label = { Text(stringResource(R.string.settings_multi_agent_description)) },
                    placeholder = { Text(stringResource(R.string.settings_multi_agent_description_hint)) },
                    minLines = 2,
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = stringResource(R.string.settings_multi_agent_select_members),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (assistants.isEmpty()) {
                    Text(
                        text = stringResource(R.string.settings_multi_agent_no_assistants),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    )
                } else {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        assistants.forEach { assistant ->
                            val selected = assistant.id in selectedIds
                            MuseChip(
                                selected = selected,
                                enabled = !saving.pending,
                                onClick = {
                                    selectedIds = if (selected) {
                                        selectedIds - assistant.id
                                    } else {
                                        selectedIds + assistant.id
                                    }
                                },
                                label = assistant.name,
                                leadingIcon = if (selected) {
                                    {
                                        Icon(
                                            imageVector = MuseIcons.check,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                } else {
                                    null
                                },
                            )
                        }
                    }
                }

                // 工作流编排
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.settings_multi_agent_workflow),
                    style = MaterialTheme.typography.titleSmallStrong,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.settings_multi_agent_workflow_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Text(
                    text = stringResource(R.string.settings_multi_agent_aggregation),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    modifier = Modifier.selectableGroup().fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    DelegationContract.TeamWorkflow.AggregationStrategy.entries.forEach { strategy ->
                        val selected = workflow.aggregationStrategy == strategy
                        MuseChip(
                            chipRole = MuseChipRole.RadioButton,
                            selected = selected,
                            enabled = !saving.pending,
                            onClick = { workflow = workflow.copy(aggregationStrategy = strategy) },
                            label = aggregationName(strategy),
                            leadingIcon = if (selected) {
                                {
                                    Icon(
                                        imageVector = MuseIcons.check,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            } else {
                                null
                            },
                        )
                    }
                }

                Text(
                    text = stringResource(R.string.settings_multi_agent_add_node),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (workflow.nodes.isEmpty()) {
                    Text(
                        text = stringResource(R.string.settings_multi_agent_no_workflow),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    )
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        workflow.nodes.forEach { node ->
                            WorkflowNodeRow(
                                node = node,
                                assistants = assistants,
                                onEdit = { if (!saving.pending) editingNode = node },
                                onDelete = {
                                    if (!saving.pending) {
                                        workflow = workflow.withoutCollaborationNode(node.id)
                                        workflowError = false
                                    }
                                },
                            )
                        }
                    }
                }
                MuseTactileButton(
                    icon = MuseIcons.plus,
                    enabled = !saving.pending,
                    onClick = {
                        editingNode = DelegationContract.TeamWorkflowNode(
                            id = "",
                            assistantId = "",
                        )
                    },
                    contentDescription = stringResource(R.string.settings_multi_agent_add_node),
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.align(Alignment.Start),
                )
                if (workflowError) {
                    Text(
                        stringResource(
                            if (!workflow.hasAssignedAssistants()) {
                                R.string.bot_team_node_assistant_required
                            } else {
                                R.string.settings_multi_agent_invalid_dependencies
                            },
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                ListActionFeedback(saving, R.string.common_save_failed)
            }
        },
        confirmText = stringResource(R.string.common_save),
        confirmEnabled = !saving.pending,
        onConfirm = {
            if (name.isBlank()) {
                nameError = true
                return@MuseDialog
            }
            if (!workflow.hasAssignedAssistants() || !workflow.hasResolvableDependencies()) {
                workflowError = true
                return@MuseDialog
            }
            val saved = team.copy(
                name = name.trim(),
                description = description.trim(),
                memberIds = selectedIds.toList(),
                workflow = workflow,
            )
            saving.submit(onSuccess = onDismiss) { onSave(saved) }
        },
        dismissText = stringResource(R.string.common_cancel),
        onDismiss = dismiss,
    )

    editingNode?.let { node ->
        WorkflowNodeEditDialog(
            node = node,
            assistants = assistants,
            existingNodeIds = workflow.nodes.map { it.id }.filter { it.isNotBlank() && it != node.id },
            onDismiss = { editingNode = null },
            onSave = { saved ->
                val finalNode = if (saved.id.isBlank()) {
                    saved.copy(id = "node-${UUID.randomUUID()}")
                } else {
                    saved
                }
                workflow = workflow.copy(
                    nodes = if (node.id.isBlank()) {
                        workflow.nodes + finalNode
                    } else {
                        workflow.nodes.map { if (it.id == node.id) finalNode else it }
                    },
                )
                workflowError = false
                editingNode = null
            },
        )
    }
}

@Composable
private fun WorkflowNodeRow(
    node: DelegationContract.TeamWorkflowNode,
    assistants: List<AssistantEntity>,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val assistant = remember(node.assistantId, assistants) {
        assistants.find { it.id == node.assistantId }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MuseShapes.medium)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Surface(
            shape = MuseShapes.small,
            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
            modifier = Modifier.size(width = 32.dp, height = 28.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = modeShortName(node.mode),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = node.name.ifBlank { stringResource(R.string.settings_multi_agent_unnamed_team) },
                style = MaterialTheme.typography.bodyMediumStrong,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = assistant?.name ?: stringResource(R.string.ux91_identity_assistant_unavailable),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        MuseTactileButton(
            icon = MuseIcons.edit,
            onClick = onEdit,
            contentDescription = stringResource(R.string.settings_multi_agent_edit_node),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            size = 48.dp,
            iconSize = 18.dp,
        )
        MuseTactileButton(
            icon = MuseIcons.trash,
            onClick = onDelete,
            contentDescription = stringResource(R.string.common_delete),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            size = 48.dp,
            iconSize = 18.dp,
        )
    }
}

@Composable
private fun WorkflowNodeEditDialog(
    node: DelegationContract.TeamWorkflowNode,
    assistants: List<AssistantEntity>,
    existingNodeIds: List<String>,
    onDismiss: () -> Unit,
    onSave: (DelegationContract.TeamWorkflowNode) -> Unit,
) {
    var name by remember(node.id) { mutableStateOf(node.name) }
    var taskTemplate by remember(node.id) { mutableStateOf(node.taskTemplate) }
    var assistantId by remember(node.id) { mutableStateOf(node.assistantId) }
    var mode by remember(node.id) { mutableStateOf(node.mode) }
    var dependencies by remember(node.id) { mutableStateOf(node.dependsOn.toSet()) }
    val availableAssistants = assistants.filter { it.enabled }
    val assistantUnavailable = assistantId.isNotBlank() && availableAssistants.none { it.id == assistantId }

    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.settings_multi_agent_edit_node),
        content = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                MuseTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.settings_multi_agent_node_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                MuseTextField(
                    value = taskTemplate,
                    onValueChange = { taskTemplate = it },
                    label = { Text(stringResource(R.string.settings_multi_agent_node_task)) },
                    minLines = 2,
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
                MuseDropdown(
                    value = if (assistantUnavailable) stringResource(R.string.ux91_identity_assistant_unavailable) else assistantId,
                    onValueChange = { assistantId = it },
                    label = stringResource(R.string.settings_multi_agent_node_assistant),
                    options = availableAssistants.map { it.id to it.name },
                    modifier = Modifier.fillMaxWidth(),
                )

                Text(
                    text = stringResource(R.string.settings_multi_agent_node_mode),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    modifier = Modifier.selectableGroup().fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    DelegationContract.TeamWorkflowNode.Mode.entries.forEach { entry ->
                        val selected = mode == entry
                        MuseChip(
                            chipRole = MuseChipRole.RadioButton,
                            selected = selected,
                            onClick = { mode = entry },
                            label = modeName(entry),
                            leadingIcon = if (selected) {
                                {
                                    Icon(
                                        imageVector = MuseIcons.check,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            } else {
                                null
                            },
                        )
                    }
                }

                if (existingNodeIds.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.settings_multi_agent_node_dependencies),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        existingNodeIds.forEach { id ->
                            val selected = id in dependencies
                            MuseChip(
                                selected = selected,
                                onClick = {
                                    dependencies = if (selected) {
                                        dependencies - id
                                    } else {
                                        dependencies + id
                                    }
                                },
                                label = id,
                                leadingIcon = if (selected) {
                                    {
                                        Icon(
                                            imageVector = MuseIcons.check,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                } else {
                                    null
                                },
                            )
                        }
                    }
                }
            }
        },
        confirmText = stringResource(R.string.common_save),
        confirmEnabled = assistantId.isNotBlank() && !assistantUnavailable,
        onConfirm = {
            onSave(
                node.copy(
                    name = name.trim(),
                    taskTemplate = taskTemplate.trim(),
                    assistantId = assistantId,
                    mode = mode,
                    dependsOn = dependencies.toList(),
                ),
            )
        },
        dismissText = stringResource(R.string.common_cancel),
        onDismiss = onDismiss,
    )
}

@Composable
private fun aggregationName(strategy: DelegationContract.TeamWorkflow.AggregationStrategy): String = when (strategy) {
    DelegationContract.TeamWorkflow.AggregationStrategy.MERGE -> stringResource(R.string.audit_aggregation_merge)
    DelegationContract.TeamWorkflow.AggregationStrategy.VOTE -> stringResource(R.string.audit_aggregation_vote)
    DelegationContract.TeamWorkflow.AggregationStrategy.EXPERT_REVIEW -> stringResource(R.string.audit_aggregation_expert)
    DelegationContract.TeamWorkflow.AggregationStrategy.FIRST_SUCCESS -> stringResource(R.string.audit_aggregation_first)
    DelegationContract.TeamWorkflow.AggregationStrategy.LLM_REVIEW -> stringResource(R.string.audit_aggregation_llm)
}

@Composable
private fun modeName(mode: DelegationContract.TeamWorkflowNode.Mode): String = when (mode) {
    DelegationContract.TeamWorkflowNode.Mode.SEQUENTIAL -> stringResource(R.string.audit_mode_sequential)
    DelegationContract.TeamWorkflowNode.Mode.PARALLEL -> stringResource(R.string.audit_mode_parallel)
    DelegationContract.TeamWorkflowNode.Mode.CONDITIONAL -> stringResource(R.string.audit_mode_conditional)
}

@Composable
private fun modeShortName(mode: DelegationContract.TeamWorkflowNode.Mode): String = when (mode) {
    DelegationContract.TeamWorkflowNode.Mode.SEQUENTIAL -> stringResource(R.string.audit_mode_sequential_short)
    DelegationContract.TeamWorkflowNode.Mode.PARALLEL -> stringResource(R.string.audit_mode_parallel_short)
    DelegationContract.TeamWorkflowNode.Mode.CONDITIONAL -> stringResource(R.string.audit_mode_conditional_short)
}

/**
 * v1.201: 委派暂停超时滑块行(标题 + 当前值 + 滑块)。
 *
 * 取值范围 60-600 秒,步进 30,共 19 个离散点(steps = 17)。
 * CMP-10: 行布局不再自绘,统一委托 [SettingsSliderRow](无图标形态),
 * 与 [SettingsSwitchRow] 同样的 padding,使其在 [SettingsGroup] 内视觉对齐。
 */
@Composable
private fun DelegationTimeoutSliderRow(timeoutSec: Int, onValueChange: (Int) -> Unit) {
    val secUnit = stringResource(R.string.delegation_pause_sec)
    SettingsSliderRow(
        title = stringResource(R.string.delegation_pause_timeout),
        value = timeoutSec.toFloat(),
        valueRange = 60f..600f,
        steps = 17, // 60, 90, ..., 600 共 19 个取值,steps = 19 - 2 = 17
        valueText = "$timeoutSec $secUnit",
        onValueChange = { v -> onValueChange(v.toInt()) },
    )
}
