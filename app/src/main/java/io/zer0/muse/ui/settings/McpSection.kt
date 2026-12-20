package io.zer0.muse.ui.settings

import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.material3.MuseDropdownMenu
import io.zer0.material3.MuseDropdownOption
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.extension.ExtensionRunHistory
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.mcp.MCP_HEADER_NAME
import io.zer0.muse.mcp.McpConfigImport
import io.zer0.muse.mcp.McpConnectionState
import io.zer0.muse.mcp.McpFeishuAuthConfig
import io.zer0.muse.mcp.McpOAuthStatus
import io.zer0.muse.mcp.McpRegistry
import io.zer0.muse.mcp.McpServerConfig
import io.zer0.muse.mcp.McpServerTemplate
import io.zer0.muse.mcp.McpServerTemplates
import io.zer0.muse.mcp.McpStdioCommand
import io.zer0.muse.mcp.McpTransportType
import io.zer0.muse.mcp.isMcpEnvironmentName
import io.zer0.muse.tools.ToolApprovalPolicy
import io.zer0.muse.tools.ToolConfigStore
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseActionSheetRow
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseCheckbox
import io.zer0.muse.ui.common.form.MuseChoiceRow
import io.zer0.muse.ui.common.form.MusePropertyOptions
import io.zer0.muse.ui.common.form.MuseSwitch
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.CardGroupScope
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.common.surface.actionItem
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

/**
 * 阶段 7: MCP server 管理 section — 分组列表。
 *
 * 每个 server 渲染为 [SettingsGroup] 内的一行,显示名称/URL/状态,
 * 右侧 trailing 放重连 + 删除按钮,行间细分割线。
 * 添加按钮放在分组外(对齐系统列表底部的"添加"操作)。
 */
@Composable
internal fun McpSection(
    openAddTrigger: Int = 0,
    focusServerId: String? = null,
    onOpenRuntime: () -> Unit,
    onOpenChatDraft: (String, String) -> Unit,
) {
    val mcpRegistry: McpRegistry = koinInject()
    val assistantRepository: AssistantRepository = koinInject()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val servers by mcpRegistry.servers.collectAsStateWithLifecycle()
    val statuses by mcpRegistry.serverStatuses.collectAsStateWithLifecycle()
    val assistants by assistantRepository.observeAll.collectAsStateWithLifecycle<List<AssistantEntity>?>(initialValue = null)
    val readFailed by mcpRegistry.readFailed.collectAsStateWithLifecycle()
    var showAddDialog by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<McpServerConfig?>(null) }
    var detailsServerId by remember(focusServerId) { mutableStateOf(focusServerId) }
    var contentTarget by remember { mutableStateOf<Pair<String, McpContentBrowserKind>?>(null) }

    LaunchedEffect(openAddTrigger) {
        if (openAddTrigger > 0) showAddDialog = true
    }

    var riskNoteExpanded by remember { mutableStateOf(false) }
    if (readFailed) {
        CardGroup {
            content(key = "mcp_read_failed") {
                Text(
                    stringResource(R.string.mcp_read_failed),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(MusePaddings.cardInner),
                )
            }
            actionItem(key = "retry", title = stringResource(R.string.common_retry), onClick = mcpRegistry::startAll)
        }
    }
    val history by mcpRegistry.runHistory.state.collectAsStateWithLifecycle()
    val groups = servers.groupBy { server ->
        val state = ui106ExtensionMcpState(server, statuses[server.id])
        if (state == Ui106ExtensionMcpState.Available && history.recentMcpIssue(ExtensionRunHistory.key(server.id)) != null) {
            Ui106ExtensionMcpState.Issue
        } else {
            state
        }
    }
    val listState = McpServerListState(
        statuses = statuses,
        assistants = assistants.orEmpty(),
        assistantRepository = assistantRepository,
        registry = mcpRegistry,
        scope = scope,
        context = context,
    )
    for (group in Ui106ExtensionMcpState.entries) {
        val members = groups[group].orEmpty()
        if (members.isEmpty()) continue
        androidx.compose.runtime.key(group) {
            CardGroup(
                title = { Text(stringResource(group.title)) },
                modifier = Modifier.padding(top = MusePaddings.cardGap),
            ) {
                McpServerList(
                    servers = members,
                    state = listState,
                    onOpenDetails = { detailsServerId = it },
                    onEdit = { id -> editing = servers.firstOrNull { it.id == id } },
                    onBrowse = { id, kind -> contentTarget = id to kind },
                )
            }
        }
    }
    CardGroup(modifier = Modifier.padding(top = MusePaddings.cardGap)) {
        if (servers.isEmpty() && !readFailed) {
            content(key = "mcp_empty") {
                Text(
                    stringResource(R.string.ui106_extension_no_mcp),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(MusePaddings.cardInner),
                )
            }
        }
        actionItem(key = "mcp_add", title = stringResource(R.string.settings_mcp_add_action), onClick = { showAddDialog = true })
        actionItem(key = "mcp_import", title = stringResource(R.string.mcp_import_action), onClick = { showImportDialog = true })
        content(key = "mcp_risk_note") {
            McpRiskNote(expanded = riskNoteExpanded, onToggle = { riskNoteExpanded = !riskNoteExpanded })
        }
    }
    contentTarget?.let { (id, kind) ->
        servers.firstOrNull { it.id == id }?.let { server ->
            val target = assistants.orEmpty().firstOrNull {
                it.enabled && id in assistantRepository.parseMcpServerIds(it)
            }
            McpContentBrowser(
                server = server,
                kind = kind,
                registry = mcpRegistry,
                onDismiss = { contentTarget = null },
                onDraft = target?.let { assistant ->
                    { draft ->
                        contentTarget = null
                        onOpenChatDraft(assistant.id, draft)
                    }
                },
            )
        }
    }
    val original = editing
    val details = servers.firstOrNull { it.id == detailsServerId }
    McpSectionDialogs(
        data = McpSectionDialogData(
            registry = mcpRegistry,
            statuses = statuses,
            assistants = assistants,
            assistantRepository = assistantRepository,
            scope = scope,
            context = context,
        ),
        visibility = McpSectionDialogVisibility(
            showImport = showImportDialog,
            showAdd = showAddDialog,
            editing = editing,
            details = details,
        ),
        actions = McpSectionDialogActions(
            onOpenRuntime = onOpenRuntime,
            onOpenChatDraft = onOpenChatDraft,
            onDismissImport = { showImportDialog = false },
            onImportSaved = {
                showImportDialog = false
                detailsServerId = it
            },
            onDismissAdd = {
                showAddDialog = false
                editing = null
            },
            onSave = { config ->
                val saved = if (original == null) {
                    mcpRegistry.addServer(config)
                } else {
                    mcpRegistry.updateServer(config, original)
                }
                if (saved) {
                    showAddDialog = false
                    editing = null
                    detailsServerId = config.id
                }
                saved
            },
            onDismissDetails = { detailsServerId = null },
            onOpenRuntimeFromDetails = {
                detailsServerId = null
                onOpenRuntime()
            },
            onEditDetails = { editing = details },
        ),
    )
}

private data class McpSectionDialogData(
    val registry: McpRegistry,
    val statuses: Map<String, McpRegistry.ServerStatus>,
    val assistants: List<AssistantEntity>?,
    val assistantRepository: AssistantRepository,
    val scope: kotlinx.coroutines.CoroutineScope,
    val context: android.content.Context,
)

private data class McpSectionDialogVisibility(
    val showImport: Boolean,
    val showAdd: Boolean,
    val editing: McpServerConfig?,
    val details: McpServerConfig?,
)

private data class McpSectionDialogActions(
    val onOpenRuntime: () -> Unit,
    val onOpenChatDraft: (String, String) -> Unit,
    val onDismissImport: () -> Unit,
    val onImportSaved: (String?) -> Unit,
    val onDismissAdd: () -> Unit,
    val onSave: suspend (McpServerConfig) -> Boolean,
    val onDismissDetails: () -> Unit,
    val onOpenRuntimeFromDetails: () -> Unit,
    val onEditDetails: () -> Unit,
)

@Composable
private fun McpSectionDialogs(data: McpSectionDialogData, visibility: McpSectionDialogVisibility, actions: McpSectionDialogActions) {
    if (visibility.showImport) {
        McpImportDialog(
            onDismiss = actions.onDismissImport,
            onImport = { configs ->
                val saved = data.registry.addServers(configs)
                if (saved) actions.onImportSaved(configs.firstOrNull()?.id)
                saved
            },
        )
    }
    if (visibility.showAdd || visibility.editing != null) {
        McpServerAddDialog(
            existing = visibility.editing,
            onOpenRuntime = actions.onOpenRuntime,
            onDismiss = actions.onDismissAdd,
            onSave = actions.onSave,
        )
    }
    val details = visibility.details
    if (details != null && visibility.editing == null && !visibility.showAdd) {
        McpServerDetailsDialog(
            state = McpServerDetailsState(
                details = details,
                status = data.statuses[details.id] ?: McpRegistry.ServerStatus(),
                assistants = data.assistants,
                assistantRepository = data.assistantRepository,
                registry = data.registry,
                scope = data.scope,
                context = data.context,
            ),
            actions = McpServerDetailsActions(
                onDismiss = actions.onDismissDetails,
                onOpenRuntime = actions.onOpenRuntimeFromDetails,
                onEdit = actions.onEditDetails,
                onOpenChatDraft = actions.onOpenChatDraft,
            ),
        )
    }
}

/**
 * 单个 MCP server 行(状态点 + 名称/URL/状态 + 启停开关 + 更多菜单 + 重连/删除按钮)。
 *
 * 抽出为独立 Composable 是为了让"更多"下拉菜单与 Resources/Prompts 浏览 dialog 的
 * 状态能够按行独立持有(避免在 forEach 中共享 remember 状态)。
 */
private data class McpServerRowSpec(
    val server: McpServerConfig,
    val status: McpRegistry.ServerStatus,
    val registry: McpRegistry,
    val boundNames: List<String>,
    val actions: McpServerRowActions,
    val onBrowse: (McpContentBrowserKind) -> Unit,
    val onDelete: () -> Unit,
)

private data class McpServerDetailsState(
    val details: McpServerConfig,
    val status: McpRegistry.ServerStatus,
    val assistants: List<AssistantEntity>?,
    val assistantRepository: AssistantRepository,
    val registry: McpRegistry,
    val scope: kotlinx.coroutines.CoroutineScope,
    val context: android.content.Context,
)

private data class McpServerDetailsActions(
    val onDismiss: () -> Unit,
    val onOpenRuntime: () -> Unit,
    val onEdit: () -> Unit,
    val onOpenChatDraft: (String, String) -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun McpServerRow(spec: McpServerRowSpec) {
    val server = spec.server
    val status = spec.status
    val mcpRegistry = spec.registry
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var menuExpanded by remember { mutableStateOf(false) }
    // 删除是不可撤销的配置丢失，必须先二次确认再执行。
    var confirmDelete by remember { mutableStateOf(false) }
    val connectionState = status.connection
    val authorize = rememberMcpAuthorize(server.id, mcpRegistry)
    val oauthSupported = server.enabled &&
        (connectionState == McpConnectionState.NEEDS_AUTH || server.oauthConfig.enabled)
    // 状态描述字符串(需在 @Composable 上下文中提取,不能在 semantics{} lambda 内调用 stringResource)
    val stateEnabledText = stringResource(R.string.common_state_enabled)
    val stateDisabledText = stringResource(R.string.common_state_disabled)

    val rowData = McpServerRowData(
        server = server,
        status = status,
        boundNames = spec.boundNames,
        stateEnabledText = stateEnabledText,
        stateDisabledText = stateDisabledText,
        oauthSupported = oauthSupported,
    )
    McpServerRowHeader(rowData, spec.actions) { menuExpanded = true }
    McpServerRowMenu(
        state = McpServerRowMenuState(
            data = rowData,
            actions = spec.actions,
            registry = mcpRegistry,
            authorize = authorize,
            scope = scope,
            context = context,
            expanded = menuExpanded,
            callbacks = McpServerRowMenuCallbacks(
                onDismiss = { menuExpanded = false },
                onOpenContent = spec.onBrowse,
                onConfirmDelete = { confirmDelete = true },
            ),
        ),
    )

    if (confirmDelete) {
        McpDeleteServerDialog(
            serverName = server.name.ifBlank { server.id },
            onDismiss = { confirmDelete = false },
            onDelete = {
                confirmDelete = false
                spec.onDelete()
            },
        )
    }

}

private data class McpServerListState(
    val statuses: Map<String, McpRegistry.ServerStatus>,
    val assistants: List<io.zer0.muse.data.assistant.AssistantEntity>,
    val assistantRepository: AssistantRepository,
    val registry: McpRegistry,
    val scope: kotlinx.coroutines.CoroutineScope,
    val context: android.content.Context,
)

@Composable
private fun McpRiskNote(expanded: Boolean, onToggle: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MusePaddings.touchTarget)
            .clickable(onClick = onToggle)
            .padding(MusePaddings.cardInner),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            Text(
                text = stringResource(R.string.settings_mcp_risk_note_title),
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.weight(1f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(
                imageVector = if (expanded) MuseIcons.chevronUp else MuseIcons.chevronDown,
                contentDescription = stringResource(
                    if (expanded) R.string.settings_common_collapse else R.string.common_expand,
                ),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(MuseIconSizes.iconSmall),
            )
        }
        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(animationSpec = MuseMotion.tween(MuseAnimation.FAST_NORMAL_MS)) +
                expandVertically(animationSpec = MuseMotion.tween(MuseAnimation.NORMAL_MS)),
            exit = fadeOut(animationSpec = MuseMotion.tween(MuseAnimation.FAST_MS)) +
                shrinkVertically(animationSpec = MuseMotion.tween(MuseAnimation.FAST_NORMAL_MS)),
        ) {
            Text(
                text = stringResource(R.string.mcp_external_tool_policy),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = MuseSpacing.sm),
            )
        }
    }
}

@Composable
private fun CardGroupScope.McpServerList(
    servers: List<McpServerConfig>,
    state: McpServerListState,
    onOpenDetails: (String) -> Unit,
    onEdit: (String) -> Unit,
    onBrowse: (String, McpContentBrowserKind) -> Unit,
) {
    servers.forEach { server ->
        val status = state.statuses[server.id] ?: McpRegistry.ServerStatus()
        val bound = state.assistants.filter { server.id in state.assistantRepository.parseMcpServerIds(it) }
        content(key = "mcp_server_${server.id}") {
            McpServerRow(
                spec = McpServerRowSpec(
                    server = server,
                    status = status,
                    registry = state.registry,
                    boundNames = bound.map { it.name },
                    actions = McpServerRowActions(
                        onOpen = { onOpenDetails(server.id) },
                        onEdit = { onEdit(server.id) },
                        onToggleEnabled = { enabled ->
                            state.scope.launch {
                                resultOf { state.registry.setEnabled(server.id, enabled) }
                                    .onError { _, _ -> MuseToast.show(state.context.getString(R.string.mcp_save_failed)) }
                            }
                        },
                        onReconnect = {
                            if (!state.registry.reconnect(server.id)) {
                                MuseToast.show(state.context.getString(R.string.mcp_status_failed))
                            }
                        },
                    ),
                    onBrowse = { kind -> onBrowse(server.id, kind) },
                    onDelete = {
                        state.scope.launch {
                            resultOf { state.registry.removeServer(server.id) }
                                .onError { _, _ -> MuseToast.show(state.context.getString(R.string.mcp_save_failed)) }
                        }
                    },
                ),
            )
        }
    }
}

@Composable
private fun McpServerDetailsDialog(state: McpServerDetailsState, actions: McpServerDetailsActions) {
    val details = state.details
    val status = state.status
    val assistants = state.assistants.orEmpty()
    val loaded = state.assistants != null
    val assistantRepository = state.assistantRepository
    val registry = state.registry
    val scope = state.scope
    val context = state.context
    val onOpenRuntime = actions.onOpenRuntime
    val onEdit = actions.onEdit
    val reconnect: () -> Unit = {
        if (!registry.reconnect(details.id)) MuseToast.show(context.getString(R.string.mcp_status_failed))
    }
    val onOpenChatDraft = actions.onOpenChatDraft
    val current = assistants.filter { details.id in assistantRepository.parseMcpServerIds(it) }.map { it.id }.toSet()
    var selected by remember(details.id, current) { mutableStateOf(current) }
    var saving by remember(details.id) { mutableStateOf(false) }
    val onDismiss = { if (!saving) actions.onDismiss() }
    val policies by koinInject<ToolConfigStore>().policiesFlow
        .collectAsStateWithLifecycle<Map<String, ToolApprovalPolicy>?>(initialValue = null)
    val deniedTools = policies.orEmpty().filterValues { it == ToolApprovalPolicy.ALWAYS_DENY }.keys
    val authorize = rememberMcpAuthorize(details.id, registry)
    var browser by remember(details.id) { mutableStateOf<McpContentBrowserKind?>(null) }
    var toolName by remember(details.id) { mutableStateOf<String?>(null) }
    val browserKind = browser
    if (browserKind != null) {
        val assistant = assistants.firstOrNull { it.enabled && it.id in current }
        McpContentBrowser(
            server = details,
            kind = browserKind,
            registry = registry,
            onDismiss = { browser = null },
            onDraft = assistant?.let { target ->
                { draft ->
                    browser = null
                    onDismiss()
                    onOpenChatDraft(target.id, draft)
                }
            },
        )
        return
    }
    val openToolName = toolName
    if (openToolName != null) {
        McpToolDetailsDialog(
            server = details,
            status = status,
            toolName = openToolName,
            assistants = assistants,
            assistantRepository = assistantRepository,
            registry = registry,
            policies = policies,
            onBack = { toolName = null },
        )
        return
    }
    MuseDialog(
        onDismissRequest = onDismiss,
        title = details.name.ifBlank { details.id },
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                Text(
                    mcpStatusText(details, status),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                val lastConnection = maxOf(details.lastConnectedAt, status.lastConnectedAt)
                if (lastConnection > 0) {
                    val date = DateUtils.formatDateTime(
                        context,
                        lastConnection,
                        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME,
                    )
                    Text(stringResource(R.string.ui106_extension_last_connected, date), style = MaterialTheme.typography.bodySmall)
                }
                status.protocolVersion?.let { version ->
                    Text(stringResource(R.string.mcp_connection_protocol_version, version), style = MaterialTheme.typography.bodySmall)
                }
                McpAuthorizationStatus(details.id, registry)
                if (status.connection == McpConnectionState.FAILED && status.issue != McpRegistry.ConnectionIssue.TIMED_OUT) {
                    status.issue?.let { Text(stringResource(it.label()), style = MaterialTheme.typography.bodySmall) }
                }
                McpRecoveryActions(
                    status = status,
                    enabled = details.enabled && !saving,
                    onAuthorize = authorize,
                    onInstallRuntime = onOpenRuntime,
                    onEdit = onEdit,
                    onRetry = reconnect,
                )
                if (details.enabled && status.issue == null &&
                    status.connection in setOf(McpConnectionState.CONNECTED, McpConnectionState.DISCONNECTED)
                ) {
                    MuseActionSheetRow(
                        text = stringResource(R.string.ui106_extension_check_connection),
                        enabled = !saving && details.isConnectable(),
                        onClick = reconnect,
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                    MuseActionSheetRow(
                        text = stringResource(R.string.mcp_resource_browser),
                        enabled = !saving,
                        onClick = { browser = McpContentBrowserKind.RESOURCES },
                    )
                    MuseActionSheetRow(
                        text = stringResource(R.string.mcp_prompt_browser),
                        enabled = !saving,
                        onClick = { browser = McpContentBrowserKind.PROMPTS },
                    )
                }
                val owner = ExtensionRunHistory.key(details.id)
                ExtensionRunHistorySection(
                    registry.runHistory, owner, operations = MCP_CHECK_OPERATIONS,
                    startExpanded = status.issue != null,
                )
                McpToolsList(
                    server = details,
                    status = status,
                    assistants = assistants,
                    assistantsLoaded = loaded,
                    assistantRepository = assistantRepository,
                    policies = policies,
                    onOpenTool = { toolName = it },
                )
                ExtensionRunHistorySection(registry.runHistory, owner, operations = MCP_REQUEST_OPERATIONS)
                McpAssistantBindingList(assistants, selected, enabled = loaded && !saving) { assistantId ->
                    if (saving) return@McpAssistantBindingList
                    selected = if (assistantId in selected) selected - assistantId else selected + assistantId
                }
                val boundAssistants = assistants.filter { it.enabled && it.id in current }
                val trialAssistant = boundAssistants.firstOrNull {
                    registry.trialAccess(details.id, it, deniedTools) == McpRegistry.TrialAccess.Ready
                }
                if (trialAssistant != null) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.mcp_tool_trial, trialAssistant.name),
                        onClick = {
                            if (saving) return@MuseCapsuleButton
                            saving = true
                            scope.launch {
                                try {
                                    if (registry.canOpenAssistantTrial(details.id, trialAssistant.id)) {
                                        actions.onDismiss()
                                        onOpenChatDraft(
                                            trialAssistant.id,
                                            context.getString(R.string.mcp_tool_trial_message, details.name),
                                        )
                                    } else {
                                        MuseToast.show(context.getString(R.string.mcp_tool_trial_failed))
                                    }
                                } finally {
                                    saving = false
                                }
                            }
                        },
                        fillWidth = false,
                        enabled = !saving,
                    )
                } else if (boundAssistants.isNotEmpty() && !status.tools.isNullOrEmpty()) {
                    Text(stringResource(R.string.ui107_mcp_trial_permissions), style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmText = stringResource(R.string.common_save),
        confirmEnabled = loaded && !saving,
        onConfirm = {
            if (saving || !loaded) return@MuseDialog
            val selectedIds = selected.toSet()
            saving = true
            scope.launch {
                resultOf { registry.setAssistantBindings(details.id, selectedIds, current) }
                    .onSuccess { actions.onDismiss() }
                    .onError { _, _ -> MuseToast.show(context.getString(R.string.mcp_save_failed)) }
                saving = false
            }
        },
        dismissText = if (saving) null else stringResource(R.string.common_close),
        onDismiss = onDismiss,
    )
}

@Composable
internal fun McpAssistantBindingList(
    assistants: List<io.zer0.muse.data.assistant.AssistantEntity>,
    selected: Set<String>,
    enabled: Boolean,
    onToggle: (String) -> Unit,
) {
    Text(stringResource(R.string.mcp_choose_assistants), style = MaterialTheme.typography.titleSmall)
    assistants.forEach { assistant ->
        val checked = assistant.id in selected
        MuseListItem(
            onClick = if (enabled) ({ onToggle(assistant.id) }) else null,
            headlineContent = { Text(assistant.name) },
            trailingContent = { MuseCheckbox(checked = checked, onCheckedChange = null, enabled = enabled) },
        )
    }
}

private data class McpServerRowData(
    val server: McpServerConfig,
    val status: McpRegistry.ServerStatus,
    val boundNames: List<String>,
    val stateEnabledText: String,
    val stateDisabledText: String,
    val oauthSupported: Boolean,
)

private data class McpServerRowActions(
    val onOpen: () -> Unit,
    val onEdit: () -> Unit,
    val onToggleEnabled: (Boolean) -> Unit,
    val onReconnect: () -> Unit,
)

private data class McpServerRowMenuState(
    val data: McpServerRowData,
    val actions: McpServerRowActions,
    val registry: McpRegistry,
    val authorize: () -> Unit,
    val scope: kotlinx.coroutines.CoroutineScope,
    val context: android.content.Context,
    val expanded: Boolean,
    val callbacks: McpServerRowMenuCallbacks,
)

private data class McpServerRowMenuCallbacks(
    val onDismiss: () -> Unit,
    val onOpenContent: (McpContentBrowserKind) -> Unit,
    val onConfirmDelete: () -> Unit,
)

@Composable
private fun McpServerRowHeader(data: McpServerRowData, actions: McpServerRowActions, onOpenMenu: () -> Unit) {
    val server = data.server
    val status = data.status
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(MusePaddings.cardInner),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
    ) {
        io.zer0.muse.ui.common.settings.StatusDot(
            color = when (status.connection) {
                McpConnectionState.CONNECTED -> MaterialTheme.colorScheme.primary
                McpConnectionState.CONNECTING -> MaterialTheme.colorScheme.tertiary
                McpConnectionState.FAILED -> MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.outline
            },
            size = MuseSpacing.xs,
            pulse = status.connection == McpConnectionState.CONNECTING,
        )
        Column(
            modifier = Modifier.weight(1f)
                .heightIn(min = MusePaddings.touchTarget)
                .clickable(onClick = actions.onOpen),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = server.name.ifBlank { server.id },
                style = MaterialTheme.typography.bodyLarge,
                color = if (server.enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline,
            )
            Text(
                text = mcpStatusText(server, status),
                style = MaterialTheme.typography.labelMedium,
                color = if (status.issue != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (data.boundNames.isNotEmpty()) {
                Text(
                    text = data.boundNames.joinToString(", "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        MuseSwitch(
            contentDescription = server.name.ifBlank { server.id },
            checked = server.enabled,
            onCheckedChange = actions.onToggleEnabled,
            modifier = Modifier.semantics {
                stateDescription = if (server.enabled) data.stateEnabledText else data.stateDisabledText
            },
        )
        MuseTactileButton(
            icon = MuseIcons.moreVertical,
            onClick = onOpenMenu,
            contentDescription = stringResource(R.string.settings_mcp_more),
        )
    }
}

@Composable
private fun McpServerRowMenu(state: McpServerRowMenuState) {
    if (!state.expanded) return
    val data = state.data
    val actions = state.actions
    val registry = state.registry
    val authorize = state.authorize
    val scope = state.scope
    val context = state.context
    val onDismiss = state.callbacks.onDismiss
    val onOpenContent = state.callbacks.onOpenContent
    val onConfirmDelete = state.callbacks.onConfirmDelete
    val server = data.server
    MuseDialog(
        onDismissRequest = onDismiss,
        title = server.name.ifBlank { server.id },
        content = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                McpServerAction(textRes = R.string.mcp_edit_server, onDismiss = onDismiss, onClick = actions.onEdit)
                McpServerAction(textRes = R.string.mcp_use_assistants, onDismiss = onDismiss, onClick = actions.onOpen)
                if (data.oauthSupported) {
                    McpServerAction(textRes = R.string.mcp_authorize_action, onDismiss = onDismiss, onClick = authorize)
                    McpServerAction(
                        textRes = R.string.settings_mcp_oauth_revoke,
                        onDismiss = onDismiss,
                        onClick = {
                            scope.launch {
                                resultOf { registry.revokeOAuth(server.id) }
                                    .onSuccess { MuseToast.show(context.getString(R.string.settings_mcp_oauth_revoked)) }
                                    .onError { _, t ->
                                        MuseToast.show(
                                            context.getString(R.string.settings_mcp_oauth_revoke_failed, t?.message),
                                        )
                                    }
                            }
                        },
                    )
                }
                McpServerAction(
                    textRes = R.string.mcp_resource_browser,
                    onDismiss = onDismiss,
                    onClick = { onOpenContent(McpContentBrowserKind.RESOURCES) },
                )
                McpServerAction(
                    textRes = R.string.mcp_prompt_browser,
                    onDismiss = onDismiss,
                    onClick = { onOpenContent(McpContentBrowserKind.PROMPTS) },
                )
                McpServerAction(
                    textRes = R.string.settings_mcp_reconnect,
                    enabled = server.isConnectable(),
                    onDismiss = onDismiss,
                    onClick = actions.onReconnect,
                )
                MuseActionSheetRow(
                    text = stringResource(R.string.common_delete),
                    contentColor = MaterialTheme.colorScheme.error,
                    onClick = {
                        onDismiss()
                        onConfirmDelete()
                    },
                )
            }
        },
        confirmText = stringResource(R.string.common_close),
        onConfirm = onDismiss,
        onDismiss = onDismiss,
    )
}

@Composable
private fun McpServerAction(textRes: Int, onDismiss: () -> Unit, onClick: () -> Unit, enabled: Boolean = true) {
    MuseActionSheetRow(text = stringResource(textRes), enabled = enabled) {
        onDismiss()
        onClick()
    }
}

@Composable
private fun McpDeleteServerDialog(serverName: String, onDismiss: () -> Unit, onDelete: () -> Unit) {
    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.settings141_scope_delete_mcp),
        content = {
            Text(
                text = stringResource(R.string.settings141_scope_delete_mcp_effect, serverName),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        confirmText = stringResource(R.string.settings141_scope_delete_mcp),
        destructive = true,
        onConfirm = onDelete,
        dismissText = stringResource(R.string.common_cancel),
        onDismiss = onDismiss,
    )
}

@Composable
private fun mcpStatusText(server: McpServerConfig, status: McpRegistry.ServerStatus): String {
    if (!server.enabled) return stringResource(R.string.mcp_status_disabled)
    return when (status.connection) {
        McpConnectionState.DISCONNECTED -> stringResource(
            if (server.lastConnectedAt == 0L) R.string.mcp_connection_saved_waiting else R.string.mcp_status_disconnected,
        )
        McpConnectionState.CONNECTING -> stringResource(R.string.mcp_status_connecting)
        McpConnectionState.RECONNECTING -> stringResource(R.string.mcp_status_reconnecting)
        McpConnectionState.NEEDS_AUTH -> stringResource(R.string.mcp_status_auth)
        McpConnectionState.FAILED -> stringResource(
            if (status.issue == McpRegistry.ConnectionIssue.TIMED_OUT) {
                R.string.mcp_status_timed_out
            } else {
                R.string.mcp_status_failed
            },
        )
        McpConnectionState.CONNECTED -> when {
            status.issue != null -> stringResource(status.issue.label())
            status.tools == null -> stringResource(R.string.mcp_status_fetching)
            status.tools.isEmpty() -> stringResource(R.string.mcp_status_no_tools)
            else -> stringResource(R.string.mcp_status_tools, status.tools.size)
        }
    }
}

private fun McpRegistry.ConnectionIssue.label(): Int = when (this) {
    McpRegistry.ConnectionIssue.INVALID_ADDRESS -> R.string.mcp_issue_invalid_address
    McpRegistry.ConnectionIssue.DnsFailed -> R.string.mcp_issue_dns
    McpRegistry.ConnectionIssue.ADDRESS_BLOCKED -> R.string.mcp_issue_address_blocked
    McpRegistry.ConnectionIssue.RUNTIME_REQUIRED -> R.string.mcp_issue_runtime
    McpRegistry.ConnectionIssue.START_FAILED -> R.string.mcp_issue_start
    McpRegistry.ConnectionIssue.HANDSHAKE_FAILED -> R.string.mcp_issue_handshake
    McpRegistry.ConnectionIssue.PROTOCOL_UNSUPPORTED -> R.string.mcp_issue_protocol_unsupported
    McpRegistry.ConnectionIssue.TIMED_OUT -> R.string.mcp_status_timed_out
    McpRegistry.ConnectionIssue.TOOLS_FAILED -> R.string.mcp_issue_tools
}

internal fun McpTransportType.label(): Int = when (this) {
    McpTransportType.STREAMABLE_HTTP -> R.string.mcp_transport_http
    McpTransportType.SSE -> R.string.mcp_transport_sse
    McpTransportType.STDIO -> R.string.mcp_transport_stdio
}

@Composable
private fun McpAuthorizationStatus(serverId: String, registry: McpRegistry) {
    val flow = registry.oauthStatus(serverId) ?: return
    val status by flow.collectAsStateWithLifecycle()
    val label = when (status) {
        McpOAuthStatus.LAUNCHING -> R.string.mcp_auth_waiting
        McpOAuthStatus.DENIED, McpOAuthStatus.FAILED -> R.string.mcp_auth_problem
        McpOAuthStatus.IDLE, McpOAuthStatus.REQUIRED, McpOAuthStatus.AUTHORIZED -> return
    }
    Text(text = stringResource(label), style = MaterialTheme.typography.bodySmall)
}

@Composable
internal fun rememberMcpAuthorize(serverId: String, registry: McpRegistry): () -> Unit {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var pending by remember(serverId) { mutableStateOf(false) }
    return {
        if (!pending) {
            pending = true
            scope.launch {
                resultOf {
                    val url = registry.authorize(serverId)
                    if (url == null) {
                        MuseToast.show(context.getString(R.string.mcp_authorize_failed))
                    } else {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        MuseToast.show(context.getString(R.string.mcp_auth_browser_return))
                    }
                }.onError { _, _ ->
                    registry.cancelOAuthFlow(serverId)
                    MuseToast.show(context.getString(R.string.mcp_authorize_failed))
                }
                pending = false
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun McpRecoveryActions(
    status: McpRegistry.ServerStatus,
    enabled: Boolean,
    onAuthorize: () -> Unit,
    onInstallRuntime: () -> Unit,
    onEdit: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!enabled || status.connection == McpConnectionState.CONNECTING ||
        status.connection == McpConnectionState.RECONNECTING ||
        (status.issue == null && status.connection != McpConnectionState.NEEDS_AUTH &&
            status.connection != McpConnectionState.FAILED)
    ) return
    FlowRow(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
        when {
            status.connection == McpConnectionState.NEEDS_AUTH -> MuseCapsuleButton(
                text = stringResource(R.string.mcp_authorize_action),
                onClick = onAuthorize,
                fillWidth = false,
            )
            status.issue == McpRegistry.ConnectionIssue.RUNTIME_REQUIRED -> {
                MuseCapsuleButton(
                    text = stringResource(R.string.mcp_install_runtime),
                    onClick = onInstallRuntime,
                    fillWidth = false,
                )
                MuseCapsuleButton(
                    text = stringResource(R.string.common_retry),
                    onClick = onRetry,
                    variant = IosCapsuleButtonVariant.Text,
                    fillWidth = false,
                )
            }
            else -> {
                MuseCapsuleButton(
                    text = stringResource(R.string.mcp_edit_server),
                    onClick = onEdit,
                    variant = IosCapsuleButtonVariant.Text,
                    fillWidth = false,
                )
                MuseCapsuleButton(
                    text = stringResource(R.string.common_retry),
                    onClick = onRetry,
                    variant = IosCapsuleButtonVariant.Text,
                    fillWidth = false,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun McpServerAddDialog(
    existing: McpServerConfig?,
    onOpenRuntime: () -> Unit,
    onDismiss: () -> Unit,
    onSave: suspend (McpServerConfig) -> Boolean,
) = key(existing?.id) {
    var name by remember { mutableStateOf(existing?.name.orEmpty()) }
    var url by remember { mutableStateOf(existing?.url.orEmpty()) }
    var command by remember { mutableStateOf(existing?.command.orEmpty()) }
    var transportType by remember { mutableStateOf(existing?.transportType ?: McpTransportType.STREAMABLE_HTTP) }
    var credentials by remember(existing) { mutableStateOf(McpDraftCredentials.from(existing)) }
    var addError by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var runtimeReady by remember { mutableStateOf<Boolean?>(null) }
    var showAdvanced by remember { mutableStateOf(false) }
    var autoReconnect by remember { mutableStateOf(existing?.autoReconnect ?: true) }
    var maxReconnectAttempts by remember { mutableStateOf((existing?.maxReconnectAttempts ?: 5).toString()) }
    var reconnectBaseMs by remember { mutableStateOf((existing?.reconnectBaseMs ?: 3000L).toString()) }
    var requestTimeoutMs by remember { mutableStateOf((existing?.requestTimeoutMs ?: 30000L).toString()) }
    var toolsReadyTimeoutMs by remember { mutableStateOf((existing?.toolsReadyTimeoutMs ?: 5000L).toString()) }
    var selectedTemplateId by remember {
        mutableStateOf(if (existing?.feishuAuth?.enabled == true) "feishu_remote" else McpServerTemplates.CUSTOM_ID)
    }
    var templateMenuExpanded by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val selectedTemplate = remember(selectedTemplateId) { McpServerTemplates.find(selectedTemplateId) }
    LaunchedEffect(transportType) {
        runtimeReady = if (transportType == McpTransportType.STDIO) {
            withContext(Dispatchers.IO) { io.zer0.muse.runtime.MuseRuntime.isReady(context) }
        } else {
            null
        }
    }

    val state = McpServerDraftState(
        connection = McpConnectionDraftState(
            name = name,
            url = url,
            command = command,
            transportType = transportType,
            authToken = credentials.authToken,
            environmentText = credentials.environmentText,
            runtimeReady = runtimeReady,
            targetChanged = credentials.targetChanged,
        ),
        advanced = McpAdvancedDraftState(
            showAdvanced = showAdvanced,
            headersText = credentials.headersText,
            headerAction = credentials.headerAction,
            hasSavedHeaders = existing?.headers?.isNotEmpty() == true,
            autoReconnect = autoReconnect,
            maxReconnectAttempts = maxReconnectAttempts,
            reconnectBaseMs = reconnectBaseMs,
            requestTimeoutMs = requestTimeoutMs,
            toolsReadyTimeoutMs = toolsReadyTimeoutMs,
        ),
        template = McpTemplateDraftState(
            feishuAppId = credentials.feishuAppId,
            feishuAppSecret = credentials.feishuAppSecret,
            selectedTemplate = selectedTemplate,
            templateMenuExpanded = templateMenuExpanded,
        ),
        addError = addError,
        saving = saving,
    )
    val actions = McpServerDraftActions(
        text = McpDraftTextActions(
            onNameChange = { name = it },
            onUrlChange = {
                if (url.trim() != it.trim()) credentials = McpDraftCredentials.reset(selectedTemplate)
                url = it
            },
            onCommandChange = {
                if (command.trim() != it.trim()) credentials = McpDraftCredentials.reset(selectedTemplate)
                command = it
            },
            onAuthTokenChange = { credentials = credentials.copy(authToken = it) },
            onHeadersChange = { credentials = credentials.copy(headersText = it) },
            onHeaderAction = { credentials = credentials.copy(headersText = "", headerAction = it) },
            onEnvironmentChange = { credentials = credentials.copy(environmentText = it) },
        ),
        numeric = McpDraftNumericActions(
            onAutoReconnectChange = { autoReconnect = it },
            onMaxReconnectAttemptsChange = { maxReconnectAttempts = it.filter(Char::isDigit) },
            onReconnectBaseMsChange = { reconnectBaseMs = it.filter(Char::isDigit) },
            onRequestTimeoutChange = { requestTimeoutMs = it.filter(Char::isDigit) },
            onToolsReadyTimeoutChange = { toolsReadyTimeoutMs = it.filter(Char::isDigit) },
        ),
        template = McpDraftTemplateActions(
            onFeishuAppIdChange = { credentials = credentials.copy(feishuAppId = it) },
            onFeishuAppSecretChange = { credentials = credentials.copy(feishuAppSecret = it) },
            onTemplateSelected = { template ->
                selectedTemplateId = template.id
                name = if (template.id == McpServerTemplates.CUSTOM_ID) {
                    ""
                } else {
                    template.displayNameResId
                        ?.let { context.getString(it) } ?: template.displayName
                }
                url = ""
                command = template.commandPlaceholder.takeIf { template.transportType == McpTransportType.STDIO }.orEmpty()
                credentials = McpDraftCredentials.reset(template)
                transportType = template.transportType
                addError = null
                templateMenuExpanded = false
            },
            onTemplateMenuChange = { templateMenuExpanded = it },
        ),
        dialog = McpDraftDialogActions(
            onTransportChange = {
                if (transportType != it) credentials = McpDraftCredentials.reset(selectedTemplate)
                transportType = it
            },
            onAdvancedChange = { showAdvanced = it },
            onErrorChange = { addError = it },
            onSavingChange = { next ->
                val changed = saving != next
                saving = next
                changed
            },
        ),
    )
    McpServerAddDialogContent(
        existing = existing,
        state = state,
        actions = actions,
        host = McpServerDialogHost(context, scope, onOpenRuntime, onSave, onDismiss),
    )
}

internal enum class McpHeaderAction { KEEP, REPLACE, REMOVE }

internal data class McpDraftCredentials(
    val authToken: String = "",
    val headersText: String = "",
    val headerAction: McpHeaderAction = McpHeaderAction.REPLACE,
    val environmentText: String = "",
    val feishuAppId: String = "",
    val feishuAppSecret: String = "",
    val targetChanged: Boolean = false,
) {
    companion object {
        fun from(config: McpServerConfig?) = McpDraftCredentials(
            authToken = config?.authToken.orEmpty(),
            headerAction = if (config?.headers?.isNotEmpty() == true) McpHeaderAction.KEEP else McpHeaderAction.REPLACE,
            environmentText = config?.environment?.entries?.joinToString("\n") { "${it.key}=${it.value}" }.orEmpty(),
            feishuAppId = config?.feishuAuth?.appId.orEmpty(),
            feishuAppSecret = config?.feishuAuth?.appSecret.orEmpty(),
        )

        fun reset(template: McpServerTemplate) = McpDraftCredentials(
            headersText = template.defaultHeaders.entries.joinToString("\n") { "${it.key}: ${it.value}" },
            targetChanged = true,
        )
    }
}

private data class McpConnectionDraftState(
    val name: String,
    val url: String,
    val command: String,
    val transportType: McpTransportType,
    val authToken: String,
    val environmentText: String,
    val runtimeReady: Boolean?,
    val targetChanged: Boolean,
)

private data class McpAdvancedDraftState(
    val showAdvanced: Boolean,
    val headersText: String,
    val headerAction: McpHeaderAction,
    val hasSavedHeaders: Boolean,
    val autoReconnect: Boolean,
    val maxReconnectAttempts: String,
    val reconnectBaseMs: String,
    val requestTimeoutMs: String,
    val toolsReadyTimeoutMs: String,
)

private data class McpTemplateDraftState(
    val feishuAppId: String,
    val feishuAppSecret: String,
    val selectedTemplate: McpServerTemplate,
    val templateMenuExpanded: Boolean,
)

private data class McpServerDraftState(
    val connection: McpConnectionDraftState,
    val advanced: McpAdvancedDraftState,
    val template: McpTemplateDraftState,
    val addError: String?,
    val saving: Boolean,
) {
    val name get() = connection.name
    val url get() = connection.url
    val command get() = connection.command
    val transportType get() = connection.transportType
    val authToken get() = connection.authToken
    val environmentText get() = connection.environmentText
    val runtimeReady get() = connection.runtimeReady
    val showAdvanced get() = advanced.showAdvanced
    val headersText get() = advanced.headersText
    val headerAction get() = advanced.headerAction
    val canKeepSavedHeaders get() = advanced.hasSavedHeaders && !connection.targetChanged
    val autoReconnect get() = advanced.autoReconnect
    val maxReconnectAttempts get() = advanced.maxReconnectAttempts
    val reconnectBaseMs get() = advanced.reconnectBaseMs
    val requestTimeoutMs get() = advanced.requestTimeoutMs
    val toolsReadyTimeoutMs get() = advanced.toolsReadyTimeoutMs
    val feishuAppId get() = template.feishuAppId
    val feishuAppSecret get() = template.feishuAppSecret
    val selectedTemplate get() = template.selectedTemplate
    val templateMenuExpanded get() = template.templateMenuExpanded
}

private data class McpDraftTextActions(
    val onNameChange: (String) -> Unit,
    val onUrlChange: (String) -> Unit,
    val onCommandChange: (String) -> Unit,
    val onAuthTokenChange: (String) -> Unit,
    val onHeadersChange: (String) -> Unit,
    val onHeaderAction: (McpHeaderAction) -> Unit,
    val onEnvironmentChange: (String) -> Unit,
)

private data class McpDraftNumericActions(
    val onAutoReconnectChange: (Boolean) -> Unit,
    val onMaxReconnectAttemptsChange: (String) -> Unit,
    val onReconnectBaseMsChange: (String) -> Unit,
    val onRequestTimeoutChange: (String) -> Unit,
    val onToolsReadyTimeoutChange: (String) -> Unit,
)

private data class McpDraftTemplateActions(
    val onFeishuAppIdChange: (String) -> Unit,
    val onFeishuAppSecretChange: (String) -> Unit,
    val onTemplateSelected: (McpServerTemplate) -> Unit,
    val onTemplateMenuChange: (Boolean) -> Unit,
)

private data class McpDraftDialogActions(
    val onTransportChange: (McpTransportType) -> Unit,
    val onAdvancedChange: (Boolean) -> Unit,
    val onErrorChange: (String?) -> Unit,
    val onSavingChange: (Boolean) -> Boolean,
)

private data class McpServerDraftActions(
    val text: McpDraftTextActions,
    val numeric: McpDraftNumericActions,
    val template: McpDraftTemplateActions,
    val dialog: McpDraftDialogActions,
) {
    val onNameChange get() = text.onNameChange
    val onUrlChange get() = text.onUrlChange
    val onCommandChange get() = text.onCommandChange
    val onAuthTokenChange get() = text.onAuthTokenChange
    val onHeadersChange get() = text.onHeadersChange
    val onHeaderAction get() = text.onHeaderAction
    val onEnvironmentChange get() = text.onEnvironmentChange
    val onAutoReconnectChange get() = numeric.onAutoReconnectChange
    val onMaxReconnectAttemptsChange get() = numeric.onMaxReconnectAttemptsChange
    val onReconnectBaseMsChange get() = numeric.onReconnectBaseMsChange
    val onRequestTimeoutChange get() = numeric.onRequestTimeoutChange
    val onToolsReadyTimeoutChange get() = numeric.onToolsReadyTimeoutChange
    val onFeishuAppIdChange get() = template.onFeishuAppIdChange
    val onFeishuAppSecretChange get() = template.onFeishuAppSecretChange
    val onTemplateSelected get() = template.onTemplateSelected
    val onTemplateMenuChange get() = template.onTemplateMenuChange
    val onTransportChange get() = dialog.onTransportChange
    val onAdvancedChange get() = dialog.onAdvancedChange
    val onErrorChange get() = dialog.onErrorChange
    val onSavingChange get() = dialog.onSavingChange
}

private data class McpServerDialogHost(
    val context: android.content.Context,
    val scope: kotlinx.coroutines.CoroutineScope,
    val onOpenRuntime: () -> Unit,
    val onSave: suspend (McpServerConfig) -> Boolean,
    val onDismiss: () -> Unit,
)

private sealed interface McpDraftValidation {
    data class Invalid(val messageRes: Int) : McpDraftValidation
    data class Valid(val config: McpServerConfig) : McpDraftValidation
}

internal fun resolveMcpDraftHeaders(
    saved: Map<String, String>,
    action: McpHeaderAction,
    draft: String,
): Map<String, String>? = when (action) {
    McpHeaderAction.KEEP -> saved
    McpHeaderAction.REPLACE -> parseConfigPairs(draft, ':', MCP_HEADER_NAME::matches)
        ?.takeIf { it.isNotEmpty() || saved.isEmpty() }
    McpHeaderAction.REMOVE -> emptyMap()
}

/** 把 [McpStdioCommand.syntaxError] 的结果映射到界面提示资源；无错误返回 null。 */
internal fun mcpCommandValidationRes(command: String): Int? = when (McpStdioCommand.syntaxError(command)) {
    null -> null
    McpStdioCommand.ParseError.EMPTY -> R.string.settings_mcp_stdio_command_required
    McpStdioCommand.ParseError.UNTERMINATED_DOUBLE_QUOTE -> R.string.mcp_stdio_error_double_quote
    McpStdioCommand.ParseError.UNTERMINATED_SINGLE_QUOTE -> R.string.mcp_stdio_error_single_quote
    McpStdioCommand.ParseError.TRAILING_ESCAPE -> R.string.mcp_stdio_error_trailing_escape
}

private fun validateMcpDraft(existing: McpServerConfig?, state: McpServerDraftState): McpDraftValidation {
    val local = state.transportType == McpTransportType.STDIO
    val sameEndpoint = existing != null && !state.connection.targetChanged && existing.transportType == state.transportType &&
        if (local) existing.command.trim() == state.command.trim() else existing.url.trim() == state.url.trim()
    val address = io.zer0.muse.mcp.parseMcpRemoteAddress(state.url)
    val environment = if (local) parseConfigPairs(state.environmentText, '=', ::isMcpEnvironmentName) else emptyMap()
    val headers = if (local) emptyMap() else resolveMcpDraftHeaders(
        saved = existing?.headers.orEmpty().takeIf { sameEndpoint }.orEmpty(),
        action = state.headerAction,
        draft = state.headersText,
    )
    val commandError = if (local) mcpCommandValidationRes(state.command) else null
    val error = when {
        local && state.command.isBlank() -> R.string.settings_mcp_stdio_command_required
        commandError != null -> commandError
        !local && address == null -> R.string.mcp_issue_invalid_address
        environment == null -> R.string.mcp_env_invalid
        headers == null -> R.string.mcp_headers_invalid
        state.selectedTemplate.id == "feishu_remote" && state.transportType != McpTransportType.STDIO &&
            (state.feishuAppId.isBlank() || state.feishuAppSecret.isBlank()) -> R.string.audit_mcp_feishu_credentials
        else -> null
    }
    if (error != null) return McpDraftValidation.Invalid(error)
    val id = existing?.id ?: "mcp-" + java.util.UUID.randomUUID().toString().take(12)
    val base = existing ?: McpServerConfig(id = id, name = "")
    return McpDraftValidation.Valid(
        base.copy(
            name = state.name.trim().ifBlank {
                if (local) state.command.trim().substringBefore(' ') else address?.host.orEmpty()
            },
            transportType = state.transportType,
            url = if (local) "" else state.url.trim(),
            command = if (local) state.command.trim() else "",
            authToken = if (local) "" else state.authToken.trim(),
            headers = headers.orEmpty(),
            environment = environment.orEmpty(),
            autoReconnect = state.autoReconnect,
            maxReconnectAttempts = state.maxReconnectAttempts.toIntOrNull()?.coerceIn(1, 10) ?: 5,
            reconnectBaseMs = state.reconnectBaseMs.toLongOrNull()?.coerceIn(250L, 60_000L) ?: 3000L,
            requestTimeoutMs = state.requestTimeoutMs.toLongOrNull()?.coerceIn(1000L, 120_000L) ?: 30_000L,
            toolsReadyTimeoutMs = state.toolsReadyTimeoutMs.toLongOrNull()?.coerceIn(1000L, 120_000L) ?: 5_000L,
            oauthConfig = if (sameEndpoint) base.oauthConfig else io.zer0.muse.mcp.McpOAuthConfig(),
            feishuAuth = McpFeishuAuthConfig(
                enabled = state.selectedTemplate.id == "feishu_remote" && !local,
                appId = state.feishuAppId.trim().takeIf { state.selectedTemplate.id == "feishu_remote" && !local }.orEmpty(),
                appSecret = state.feishuAppSecret.trim().takeIf { state.selectedTemplate.id == "feishu_remote" && !local }.orEmpty(),
            ),
            lastConnectedAt = if (sameEndpoint) base.lastConnectedAt else 0L,
        ),
    )
}

@Composable
private fun McpServerAddDialogContent(
    existing: McpServerConfig?,
    state: McpServerDraftState,
    actions: McpServerDraftActions,
    host: McpServerDialogHost,
) {
    MuseDialog(
        onDismissRequest = { if (!state.saving) host.onDismiss() },
        title = if (existing == null) {
            stringResource(R.string.settings_mcp_add_action)
        } else {
            stringResource(R.string.settings141_scope_edit_mcp, existing.name.ifBlank { existing.id })
        },
        properties = DialogProperties(
            securePolicy = SecureFlagPolicy.SecureOn,
            decorFitsSystemWindows = false,
            usePlatformDefaultWidth = false,
        ),
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                state.addError?.let { InlineError(message = it, onDismiss = { actions.onErrorChange(null) }) }
                McpServerConnectionFields(state, actions, host.context)
                McpTemplatePicker(state, actions, host.context)
                Text(
                    text = state.selectedTemplate.summaryResId?.let { host.context.getString(it) }
                        ?: state.selectedTemplate.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                McpServerAdvancedFields(state, actions)
            }
        },
        confirmText = stringResource(
            if (existing?.enabled == false) {
                R.string.common_save
            } else if (state.transportType == McpTransportType.STDIO && state.runtimeReady == false) {
                R.string.mcp_save_install
            } else {
                R.string.mcp_save_connect
            },
        ),
        confirmEnabled = !state.saving,
        onConfirm = {
            when (val result = validateMcpDraft(existing, state)) {
                is McpDraftValidation.Invalid -> actions.onErrorChange(host.context.getString(result.messageRes))
                is McpDraftValidation.Valid -> {
                    actions.onErrorChange(null)
                    if (!actions.onSavingChange(true)) return@MuseDialog
                    host.scope.launch {
                        resultOf { host.onSave(result.config) }
                            .onSuccess { saved ->
                                if (!saved) {
                                    actions.onErrorChange(host.context.getString(R.string.mcp_save_failed))
                                } else if (result.config.enabled && state.transportType == McpTransportType.STDIO && state.runtimeReady == false) {
                                    host.onOpenRuntime()
                                }
                            }
                            .onError { _, _ -> actions.onErrorChange(host.context.getString(R.string.mcp_save_failed)) }
                        actions.onSavingChange(false)
                    }
                }
            }
        },
        dismissText = if (state.saving) null else stringResource(R.string.common_cancel),
        onDismiss = { if (!state.saving) host.onDismiss() },
    )
}

@Composable
private fun McpTemplatePicker(state: McpServerDraftState, actions: McpServerDraftActions, context: android.content.Context) {
    val label = stringResource(R.string.code_gap_mcp_config_template)
    Box {
        MuseChoiceRow(
            title = state.selectedTemplate.displayNameResId?.let { context.getString(it) }
                ?: state.selectedTemplate.displayName,
            caption = label,
            trailingIcon = MuseIcons.chevronDown,
            enabled = !state.saving,
            onClick = { actions.onTemplateMenuChange(true) },
        )
        MuseDropdownMenu(
            expanded = state.templateMenuExpanded && !state.saving,
            onDismissRequest = { actions.onTemplateMenuChange(false) },
        ) {
            (listOf(McpServerTemplates.custom) + McpServerTemplates.all).forEach { template ->
                MuseDropdownOption(
                    selected = template == state.selectedTemplate,
                    onClick = { actions.onTemplateSelected(template) },
                    text = {
                        Column {
                            Text(template.displayNameResId?.let { context.getString(it) } ?: template.displayName)
                            Text(
                                text = template.summaryResId?.let { context.getString(it) } ?: template.summary,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun McpServerConnectionFields(state: McpServerDraftState, actions: McpServerDraftActions, context: android.content.Context) {
    SettingField(
        enabled = !state.saving,
        label = stringResource(R.string.settings_mcp_display_name),
        value = state.name,
        onValueChange = actions.onNameChange,
        placeholder = stringResource(R.string.settings_mcp_display_name_placeholder),
    )
    if (state.transportType == McpTransportType.STDIO) {
        val commandError = if (state.command.isNotBlank()) mcpCommandValidationRes(state.command) else null
        SettingField(
            label = stringResource(R.string.settings_mcp_stdio_command),
            enabled = !state.saving,
            value = state.command,
            onValueChange = actions.onCommandChange,
            placeholder = stringResource(R.string.mcp_stdio_example),
            error = commandError?.let { stringResource(it) },
        )
        val commandArgs = if (commandError == null) McpStdioCommand.arguments(state.command) else null
        if (!commandArgs.isNullOrEmpty()) {
            Text(
                text = stringResource(R.string.mcp_stdio_args_label),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = McpStdioCommand.formatArgs(commandArgs),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = stringResource(R.string.mcp_stdio_help),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    } else {
        SettingField(
            label = stringResource(R.string.mcp_address),
            enabled = !state.saving,
            value = state.url,
            onValueChange = actions.onUrlChange,
            placeholder = state.selectedTemplate.urlPlaceholderResId?.let { context.getString(it) }
                ?: state.selectedTemplate.urlPlaceholder,
        )
    }
    if (state.saving) {
        Text(stringResource(state.transportType.label()), style = MaterialTheme.typography.bodyMedium)
    } else {
        McpTransportSelector(selected = state.transportType, onSelect = actions.onTransportChange)
    }
    if (state.transportType == McpTransportType.STDIO) {
        MuseTextField(
            enabled = !state.saving,
            value = state.environmentText,
            onValueChange = actions.onEnvironmentChange,
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.mcp_env_label)) },
            singleLine = false,
            visualTransformation = McpEnvironmentMask,
        )
        if (state.runtimeReady == false) {
            Text(stringResource(R.string.mcp_issue_runtime), style = MaterialTheme.typography.bodySmall)
        }
    }
    if (state.selectedTemplate.id == "feishu_remote" && state.transportType != McpTransportType.STDIO) {
        SettingField(
            label = stringResource(R.string.code_gap_feishu_app_id),
            enabled = !state.saving,
            value = state.feishuAppId,
            onValueChange = actions.onFeishuAppIdChange,
            placeholder = "cli_xxxxx",
        )
        SettingField(
            label = stringResource(R.string.code_gap_feishu_app_secret),
            enabled = !state.saving,
            value = state.feishuAppSecret,
            onValueChange = actions.onFeishuAppSecretChange,
            visualTransformation = PasswordVisualTransformation(),
        )
        Text(
            text = stringResource(R.string.code_gap_feishu_token_refresh_hint),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
        )
    } else if (state.transportType != McpTransportType.STDIO) {
        SettingField(
            label = stringResource(R.string.settings_mcp_bearer_token),
            enabled = !state.saving,
            value = state.authToken,
            onValueChange = actions.onAuthTokenChange,
            visualTransformation = PasswordVisualTransformation(),
        )
    }
}

@Composable
internal fun McpTransportSelector(selected: McpTransportType, onSelect: (McpTransportType) -> Unit) {
    val transports = McpTransportType.entries
    val transportLabel = stringResource(R.string.settings_mcp_transport_type)
    Text(transportLabel, style = MaterialTheme.typography.labelMedium)
    MusePropertyOptions(
        title = transportLabel,
        options = transports.map { stringResource(it.label()) },
        selectedIndex = transports.indexOf(selected),
        onSelect = { onSelect(transports[it]) },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun McpCustomHeaderFields(state: McpServerDraftState, actions: McpServerDraftActions) {
    if (state.canKeepSavedHeaders) {
        val status = when (state.headerAction) {
            McpHeaderAction.KEEP -> R.string.ui107_mcp_headers_saved
            McpHeaderAction.REPLACE -> R.string.ui107_mcp_headers_replacing
            McpHeaderAction.REMOVE -> R.string.ui107_mcp_headers_removing
        }
        Text(stringResource(status), style = MaterialTheme.typography.bodySmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
            McpHeaderAction.entries.filter { it != state.headerAction }.forEach { action ->
                val label = when (action) {
                    McpHeaderAction.KEEP -> R.string.ui107_mcp_headers_keep
                    McpHeaderAction.REPLACE -> R.string.ui107_mcp_headers_replace
                    McpHeaderAction.REMOVE -> R.string.ui107_mcp_headers_remove
                }
                MuseCapsuleButton(
                    text = stringResource(label),
                    enabled = !state.saving,
                    onClick = { actions.onHeaderAction(action) },
                    variant = IosCapsuleButtonVariant.Text,
                    fillWidth = false,
                    labelMaxLines = 2,
                )
            }
        }
    } else if (state.advanced.hasSavedHeaders) {
        Text(stringResource(R.string.ui107_mcp_headers_target_changed), style = MaterialTheme.typography.bodySmall)
    }
    if (state.headerAction == McpHeaderAction.REPLACE) {
        MuseTextField(
            enabled = !state.saving,
            value = state.headersText,
            onValueChange = actions.onHeadersChange,
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.settings_mcp_custom_headers)) },
            supportingText = { Text(stringResource(R.string.ui107_mcp_headers_format)) },
            visualTransformation = McpHeaderMask,
        )
    }
}

@Composable
private fun McpServerAdvancedFields(state: McpServerDraftState, actions: McpServerDraftActions) {
    val enabledState = stringResource(R.string.common_state_enabled)
    val disabledState = stringResource(R.string.common_state_disabled)
    MuseDivider(startIndent = 0.dp, modifier = Modifier.padding(vertical = 4.dp))
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !state.saving) { actions.onAdvancedChange(!state.showAdvanced) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = stringResource(R.string.settings_common_advanced),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Icon(
            imageVector = if (state.showAdvanced) MuseIcons.chevronUp else MuseIcons.chevronDown,
            contentDescription = stringResource(
                if (state.showAdvanced) R.string.settings_common_collapse else R.string.common_expand,
            ),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
    if (state.showAdvanced) {
        if (state.transportType != McpTransportType.STDIO) {
            McpCustomHeaderFields(state, actions)
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = !state.saving) { actions.onAutoReconnectChange(!state.autoReconnect) },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            Text(
                text = stringResource(R.string.settings_mcp_auto_reconnect),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            MuseSwitch(
                contentDescription = stringResource(R.string.settings_mcp_auto_reconnect),
                checked = state.autoReconnect,
                onCheckedChange = if (state.saving) null else actions.onAutoReconnectChange,
                modifier = Modifier.semantics {
                    stateDescription = if (state.autoReconnect) enabledState else disabledState
                },
            )
        }
        TimeoutField(
            R.string.settings_mcp_max_reconnect,
            state.maxReconnectAttempts,
            actions.onMaxReconnectAttemptsChange,
            "5",
            !state.saving,
        )
        TimeoutField(R.string.settings_mcp_reconnect_base, state.reconnectBaseMs, actions.onReconnectBaseMsChange, "3000", !state.saving)
        TimeoutField(R.string.settings_mcp_request_timeout, state.requestTimeoutMs, actions.onRequestTimeoutChange, "30000", !state.saving)
        TimeoutField(
            R.string.settings_mcp_tools_ready_timeout,
            state.toolsReadyTimeoutMs,
            actions.onToolsReadyTimeoutChange,
            "5000",
            !state.saving,
        )
    }
}

@Composable
private fun TimeoutField(labelRes: Int, value: String, onValueChange: (String) -> Unit, placeholder: String, enabled: Boolean) {
    SettingField(
        enabled = enabled,
        label = stringResource(labelRes),
        value = value,
        onValueChange = onValueChange,
        placeholder = placeholder,
    )
}

@Composable
private fun McpImportDialog(onDismiss: () -> Unit, onImport: suspend (List<McpServerConfig>) -> Boolean) {
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<List<McpServerConfig>?>(null) }
    var invalid by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    MuseDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = stringResource(R.string.mcp_import_action),
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                if (invalid) Text(stringResource(R.string.mcp_import_failed), color = MaterialTheme.colorScheme.error)
                val configs = preview
                if (configs == null) {
                    MuseTextField(
                        value = input,
                        onValueChange = {
                            input = it.take(100_001)
                            invalid = false
                        },
                        singleLine = false,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.mcp_import_json)) },
                    )
                } else {
                    Text(stringResource(R.string.mcp_import_review))
                    configs.forEach { config ->
                        Text(config.name, style = MaterialTheme.typography.titleSmall)
                        Text(
                            stringResource(if (config.enabled) R.string.common_state_enabled else R.string.common_state_disabled),
                            style = MaterialTheme.typography.labelSmall,
                        )
                        val destination = if (config.transportType == McpTransportType.STDIO) {
                            config.command
                        } else {
                            runCatching { java.net.URI(config.url).host }.getOrNull().orEmpty()
                        }
                        Text(destination, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmText = stringResource(
            when {
                preview == null -> R.string.mcp_content_preview
                preview.orEmpty().none { it.enabled } -> R.string.common_save
                else -> R.string.mcp_save_connect
            },
        ),
        confirmEnabled = input.isNotBlank() && !saving,
        onConfirm = {
            if (saving) return@MuseDialog
            val configs = preview
            if (configs == null) {
                preview = McpConfigImport.parse(input)
                invalid = preview == null
            } else {
                saving = true
                scope.launch {
                    resultOf { onImport(configs) }
                        .onSuccess { invalid = !it }
                        .onError { _, _ -> invalid = true }
                    saving = false
                }
            }
        },
        dismissText = stringResource(if (preview != null) R.string.mcp_content_back else R.string.common_cancel),
        onDismiss = {
            if (saving) return@MuseDialog
            if (preview == null) onDismiss() else preview = null
        },
    )
}

@Composable
private fun InlineError(message: String, onDismiss: () -> Unit) {
    Surface(
        shape = MuseShapes.medium,
        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.6f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = MuseIcons.info,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clickable { onDismiss() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = MuseIcons.x,
                    contentDescription = stringResource(R.string.common_close),
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

/**
 * 把"每行 key:value"的文本解析成 headers Map。
 * 空行 / 无冒号的行被忽略,空文本返回空 map。
 */
internal fun parseConfigPairs(raw: String, separator: Char, validName: (String) -> Boolean): Map<String, String>? {
    val parsed = mutableMapOf<String, String>()
    for (line in raw.lineSequence().filter(String::isNotBlank)) {
        val index = line.indexOf(separator)
        if (index < 1) return null
        val name = line.substring(0, index).trim()
        if (!validName(name) || parsed.containsKey(name)) return null
        val value = line.substring(index + 1)
        parsed[name] = if (separator == '=') value else value.trim()
    }
    return parsed
}

private val McpEnvironmentMask = maskMcpValues('=')
private val McpHeaderMask = maskMcpValues(':')

private fun maskMcpValues(separator: Char) = VisualTransformation { source ->
    var inValue = false
    val masked = buildString(source.length) {
        for (char in source.text) {
            when {
                char == '\n' -> {
                    inValue = false
                    append(char)
                }
                inValue -> append('•')
                else -> {
                    append(char)
                    if (char == separator) inValue = true
                }
            }
        }
    }
    TransformedText(AnnotatedString(masked), OffsetMapping.Identity)
}
