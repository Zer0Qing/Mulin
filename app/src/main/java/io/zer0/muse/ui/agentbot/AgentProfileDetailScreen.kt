package io.zer0.muse.ui.agentbot

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.LiveMissionProgressBus.ActiveVirtualDisplay
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.computenode.ComputeNodeStatus
import io.zer0.muse.runtime.RuntimeState
import io.zer0.muse.ui.common.MuseFloatingActionItem
import io.zer0.muse.ui.common.MuseFloatingActionMenu
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseSettingsIcon
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.AssistantAvatar
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.screen.DrawerFloatingCircleButton
import io.zer0.muse.ui.theme.GlassIsland
import io.zer0.muse.ui.theme.GlassRole
import io.zer0.muse.ui.theme.LocalLiquidGlass
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseBotHeaderSizes
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors
import io.zer0.muse.ui.theme.botDetailName
import io.zer0.muse.ui.theme.pill

enum class AgentProfileDestination {
    CHANNELS,
    MINI_PHONE,
    MCP,
    EXTENSIONS,
    PLUGINS,
    KNOWLEDGE,
    MEMORY,
    PERMISSIONS,
    APPROVALS,
    ASSISTANT_SETTINGS,
}

internal data class AgentProfileStatus(
    @param:StringRes val label: Int,
    val detail: String = "",
    val ready: Boolean = false,
    @param:StringRes val issue: Int? = null,
)

internal data class AgentProfileEnvironment(
    @param:StringRes val badge: Int,
    val status: AgentProfileStatus,
    val live: Boolean = false,
)

internal fun AgentForegroundStatus.toProfileStatus(): AgentProfileStatus = AgentProfileStatus(
    label = when (availability) {
        AgentForegroundAvailability.Checking -> R.string.agent_profile_model_checking
        AgentForegroundAvailability.ReadFailed -> R.string.agent_profile_model_failed
        is AgentForegroundAvailability.Ready -> R.string.agent_profile_model_ready
        is AgentForegroundAvailability.NeedsSetup -> R.string.agent_profile_model_setup
    },
    detail = modelLabel,
    ready = availability is AgentForegroundAvailability.Ready,
    issue = (availability as? AgentForegroundAvailability.NeedsSetup)?.issue
        ?.messageRes(io.zer0.muse.data.agentbot.AgentModelRouter.Role.FOREGROUND),
)

internal fun agentProfileEnvironment(
    runtime: RuntimeState?,
    installing: Boolean,
    nodeName: String,
    nodeStatus: ComputeNodeStatus?,
    display: ActiveVirtualDisplay?,
    hasNode: Boolean,
): AgentProfileEnvironment {
    if (display != null) {
        return AgentProfileEnvironment(
            badge = R.string.agent_profile_local,
            status = AgentProfileStatus(R.string.agent_profile_live_display, display.action.ifBlank { display.packageName }, ready = true),
            live = true,
        )
    }
    val badge = when {
        hasNode && runtime is RuntimeState.Ready -> R.string.agent_profile_local_and_cloud
        hasNode -> R.string.agent_profile_cloud
        else -> R.string.agent_profile_local
    }
    if (hasNode) {
        val label = when (nodeStatus) {
            ComputeNodeStatus.ONLINE -> R.string.agent_profile_cloud_live
            ComputeNodeStatus.OFFLINE -> R.string.compute_node_status_offline
            ComputeNodeStatus.BOOTSTRAPPING -> R.string.agent_profile_cloud_waking
            ComputeNodeStatus.ERROR -> R.string.compute_node_status_error
            ComputeNodeStatus.UNINITIALIZED, null -> R.string.compute_node_status_uninitialized
        }
        return AgentProfileEnvironment(
            badge,
            AgentProfileStatus(label, nodeName, ready = nodeStatus == ComputeNodeStatus.ONLINE),
            live = nodeStatus == ComputeNodeStatus.ONLINE,
        )
    }
    val label = when {
        installing -> R.string.agent_profile_local_installing
        else -> when (runtime) {
            null -> R.string.agent_profile_local_checking
            is RuntimeState.Ready -> R.string.agent_profile_local_ready
            is RuntimeState.Broken -> R.string.agent_profile_local_broken
            RuntimeState.NotInstalled -> R.string.agent_profile_local_missing
        }
    }
    return AgentProfileEnvironment(badge, AgentProfileStatus(label, ready = label == R.string.agent_profile_local_ready))
}

@Composable
internal fun AgentProfileDetailScreen(
    assistant: AssistantEntity,
    modelStatus: AgentProfileStatus,
    environment: AgentProfileEnvironment,
    channelsConfigured: Boolean,
    mcpConfigured: Boolean,
    onBack: () -> Unit,
    onShare: (() -> Unit)?,
    onOpenEnvironment: () -> Unit,
    onOpenLive: (() -> Unit)?,
    onOpenRuntime: (() -> Unit)?,
    onOpenWorkspace: (() -> Unit)?,
    onOpenWorkbench: () -> Unit,
    onSwitchAssistant: () -> Unit,
    onOpenPersona: () -> Unit,
    onOpenModelRouting: () -> Unit,
    onNavigate: (AgentProfileDestination) -> Unit,
    modifier: Modifier = Modifier,
    pendingTaskCount: Int = 0,
    onOpenStatus: (() -> Unit)? = null,
    avatarMotion: AgentProfileAvatarMotion? = null,
) {
    val colors = MaterialTheme.colorScheme
    var configMenu by rememberSaveable(assistant.id) { mutableStateOf<AgentProfileConfigMenu?>(null) }
    val settingsLabel = stringResource(R.string.agent_profile_settings)
    val workbenchLabel = stringResource(R.string.agent_hub_open_workbench)
    val switchLabel = stringResource(R.string.agent_hub_switch_bot)
    Column(
        modifier.fillMaxSize().background(colors.background)
            .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
            .statusBarsPadding().navigationBarsPadding(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.xs),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DrawerFloatingCircleButton(MuseIcons.chevronLeft, stringResource(R.string.action_back), onBack)
            AgentProfileActions(
                onShare,
                listOf(MuseFloatingActionItem("switch", MuseIcons.robot, switchLabel, onClick = onSwitchAssistant)),
            )
        }
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = MusePaddings.screen)
                .padding(bottom = MusePaddings.sectionGap),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.sectionGap),
        ) {
            Ui106BotDeskSurface {
                Row(
                    Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AssistantAvatar(
                        assistant,
                        modifier = Modifier.agentProfileAvatar(avatarMotion),
                        avatarSize = MuseBotHeaderSizes.detailAvatar,
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                        Text(
                            assistant.name,
                            style = MaterialTheme.typography.botDetailName,
                            modifier = Modifier.semantics { heading() },
                        )
                        AgentStatusLine(modelStatus)
                    }
                }
            }

            val statusLabel = stringResource(R.string.chat_status_title)
            CardGroup(title = { Text(stringResource(R.string.ui106_botdesk_profile_activity)) }) {
                onOpenStatus?.let { openStatus ->
                    navigationItem(
                        title = statusLabel,
                        onClick = openStatus,
                        value = pendingTaskCount.takeIf { it > 0 }?.toString(),
                        icon = MuseIcons.activity,
                    )
                }
                navigationItem(workbenchLabel, onOpenWorkbench, icon = MuseIcons.computer)
            }

            CardGroup(title = { Text(stringResource(R.string.agent_profile_environment)) }) {
                val environmentStatus = stringResource(environment.status.label)
                val environmentIssue = environment.status.issue?.let { stringResource(it) }
                val environmentSummary = listOfNotNull(
                    environmentStatus, environmentIssue, environment.status.detail.takeIf(String::isNotBlank),
                ).joinToString(" · ")
                navigationItem(
                    title = stringResource(R.string.agent_profile_computer, assistant.name),
                    subtitle = if (onOpenLive == null) environmentSummary else stringResource(environment.badge),
                    icon = MuseIcons.computer,
                    onClick = onOpenEnvironment,
                )
                if (onOpenLive != null) {
                    val liveTitle = stringResource(R.string.agent_profile_live_display)
                    navigationItem(
                        title = liveTitle,
                        subtitle = environmentSummary.takeUnless { it == liveTitle },
                        icon = MuseIcons.activity,
                        onClick = onOpenLive,
                    )
                }
                if (onOpenRuntime != null) {
                    navigationItem(stringResource(R.string.agent_profile_local), onOpenRuntime, icon = MuseIcons.terminal)
                }
                if (onOpenWorkspace != null) {
                    navigationItem(stringResource(R.string.home_drawer_hub_workspace), onOpenWorkspace, icon = MuseIcons.code)
                }
            }

            val extensionsLabel = stringResource(R.string.agent_profile_extensions)
            val memoryLabel = stringResource(R.string.agent_profile_memory)
            val personaLabel = stringResource(R.string.agent_profile_persona)
            val modelLabel = stringResource(R.string.agent_profile_model_routing)
            val permissionsLabel = stringResource(R.string.agent_profile_permissions)
            CardGroup(title = { Text(stringResource(R.string.agent_profile_configuration)) }) {
                navigationItem(
                    settingsLabel,
                    { onNavigate(AgentProfileDestination.ASSISTANT_SETTINGS) },
                    subtitle = stringResource(R.string.user_persona_picker_scope, assistant.name),
                    icon = MuseIcons.sliders,
                )
                val unconfiguredLabel = stringResource(R.string.agent_profile_not_configured)
                val sharedLabel = stringResource(R.string.settings141_scope_shared)
                navigationItem(
                    stringResource(R.string.channel_page_title),
                    { onNavigate(AgentProfileDestination.CHANNELS) },
                    value = if (channelsConfigured) null else unconfiguredLabel,
                    icon = MuseIcons.messages,
                )
                navigationItem(
                    stringResource(R.string.section_mcp),
                    { onNavigate(AgentProfileDestination.MCP) },
                    value = if (mcpConfigured) sharedLabel else unconfiguredLabel,
                    icon = MuseIcons.plug,
                )
                if (io.zer0.muse.feature.FeatureFlags.MINI_PHONE_PROFILE_ENTRY) {
                    navigationItem(
                        stringResource(R.string.home_miniphone_cd),
                        { onNavigate(AgentProfileDestination.MINI_PHONE) },
                        icon = MuseIcons.deviceMobile,
                    )
                }
                navigationItem(extensionsLabel, { configMenu = AgentProfileConfigMenu.EXTENSIONS }) {
                    MuseSettingsIcon(MuseIcons.box)
                }
                navigationItem(memoryLabel, { configMenu = AgentProfileConfigMenu.MEMORY }) {
                    MuseSettingsIcon(MuseIcons.bookOpen)
                }
                navigationItem(personaLabel, onOpenPersona) { MuseSettingsIcon(MuseIcons.user) }
                navigationItem(modelLabel, onOpenModelRouting, subtitle = stringResource(R.string.settings141_scope_local_routes)) {
                    MuseSettingsIcon(MuseIcons.memoryChip)
                }
                navigationItem(permissionsLabel, { configMenu = AgentProfileConfigMenu.PERMISSIONS }) {
                    MuseSettingsIcon(MuseIcons.shieldCheck)
                }
            }
        }
    }
    configMenu?.let { menu ->
        MuseBottomSheet(onDismissRequest = { configMenu = null }) {
            CardGroup(title = { Text(stringResource(menu.title)) }) {
                menu.destinations.forEach { (destination, label, icon) ->
                    val scope = when (destination) {
                        AgentProfileDestination.EXTENSIONS, AgentProfileDestination.MEMORY,
                        AgentProfileDestination.ASSISTANT_SETTINGS -> assistant.name
                        AgentProfileDestination.PLUGINS, AgentProfileDestination.KNOWLEDGE,
                        AgentProfileDestination.CHANNELS, AgentProfileDestination.MCP -> stringResource(R.string.settings141_scope_shared)
                        AgentProfileDestination.PERMISSIONS -> stringResource(R.string.settings141_scope_device)
                        AgentProfileDestination.APPROVALS, AgentProfileDestination.MINI_PHONE -> null
                    }
                    navigationItem(stringResource(label), {
                        configMenu = null
                        onNavigate(destination)
                    }, value = scope) { MuseSettingsIcon(icon) }
                }
            }
        }
    }
}

private data class AgentProfileConfigLink(
    val destination: AgentProfileDestination,
    @param:StringRes val label: Int,
    val icon: ImageVector,
)

private enum class AgentProfileConfigMenu(
    @param:StringRes val title: Int,
    val destinations: List<AgentProfileConfigLink>,
) {
    EXTENSIONS(
        R.string.agent_profile_extensions,
        listOf(
            AgentProfileConfigLink(AgentProfileDestination.EXTENSIONS, R.string.agent_profile_assistant_extensions, MuseIcons.box),
            AgentProfileConfigLink(AgentProfileDestination.PLUGINS, R.string.agent_profile_installed_plugins, MuseIcons.plug),
        ),
    ),
    MEMORY(
        R.string.agent_profile_memory,
        listOf(
            AgentProfileConfigLink(AgentProfileDestination.KNOWLEDGE, R.string.knowledge_title, MuseIcons.bookOpen),
            AgentProfileConfigLink(AgentProfileDestination.MEMORY, R.string.assistant_detail_memory, MuseIcons.brain),
        ),
    ),
    PERMISSIONS(
        R.string.agent_profile_permissions,
        listOf(
            AgentProfileConfigLink(AgentProfileDestination.PERMISSIONS, R.string.permission_wizard_title, MuseIcons.shieldCheck),
            AgentProfileConfigLink(AgentProfileDestination.APPROVALS, R.string.settings_nav_approval, MuseIcons.sliders),
        ),
    ),
}

@Composable
private fun AgentProfileActions(onShare: (() -> Unit)?, items: List<MuseFloatingActionItem>) {
    val colors = MaterialTheme.colorScheme
    val glass = LocalLiquidGlass.current
    var expanded by remember { mutableStateOf(false) }
    Box {
        val actions: @Composable () -> Unit = {
            Row(Modifier.padding(horizontal = MuseSpacing.xxs)) {
                MuseTactileButton(
                    icon = MuseIcons.share,
                    contentDescription = stringResource(R.string.common_share),
                    enabled = onShare != null,
                    onClick = { onShare?.invoke() },
                )
                MuseTactileButton(
                    icon = MuseIcons.moreHorizontal,
                    contentDescription = stringResource(R.string.action_more),
                    onClick = { expanded = true },
                )
            }
        }
        if (glass.enabled) {
            GlassIsland(glass, MuseShapes.pill, colors.surface, contentPadding = PaddingValues(), role = GlassRole.NAVIGATION) {
                actions()
            }
        } else {
            Surface(
                shape = MuseShapes.pill,
                color = colors.surface,
                shadowElevation = MuseElevation.low,
                border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                content = actions,
            )
        }
        if (expanded) {
            MuseFloatingActionMenu(
                items.map { item ->
                    item.copy(onClick = {
                        expanded = false
                        item.onClick()
                    })
                },
                onDismiss = { expanded = false },
            )
        }
    }
}

@Composable
private fun AgentStatusLine(status: AgentProfileStatus) {
    val label = stringResource(status.label)
    val colors = MaterialTheme.colorScheme
    Column {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            if (status.ready) {
                Box(
                    Modifier.size(MuseBotHeaderSizes.statusDot).background(MaterialTheme.accentColors.accent, CircleShape),
                )
            }
            Text(label, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        status.issue?.let { reason ->
            Text(stringResource(reason), style = MaterialTheme.typography.bodySmall, color = colors.error)
        }
        if (status.detail.isNotBlank()) {
            Text(
                status.detail,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
