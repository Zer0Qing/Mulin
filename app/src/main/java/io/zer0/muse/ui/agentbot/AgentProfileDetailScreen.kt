package io.zer0.muse.ui.agentbot

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.agentbot.LiveMissionProgressBus.ActiveVirtualDisplay
import io.zer0.muse.data.computenode.ComputeNodeStatus
import io.zer0.muse.runtime.RuntimeState
import io.zer0.muse.ui.common.MuseFloatingActionItem
import io.zer0.muse.ui.common.MuseFloatingActionMenu
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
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
import io.zer0.muse.ui.theme.MuseAvatarSize
import io.zer0.muse.ui.theme.MuseActionColors
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseBotHeaderSizes
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors
import io.zer0.muse.ui.theme.botDetailName
import io.zer0.muse.ui.theme.menuOutline
import io.zer0.muse.ui.theme.pill

enum class AgentProfileDestination {
    CHANNELS, MINI_PHONE, MCP, EXTENSIONS, PLUGINS, KNOWLEDGE, MEMORY, PERMISSIONS, APPROVALS, ASSISTANT_SETTINGS,
}

internal data class AgentProfileStatus(
    @param:StringRes val label: Int,
    val detail: String = "",
    val ready: Boolean = false,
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

@OptIn(ExperimentalLayoutApi::class)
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
) {
    val colors = MaterialTheme.colorScheme
    var configMenu by remember { mutableStateOf<AgentProfileConfigMenu?>(null) }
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
                listOf(
                    MuseFloatingActionItem("workbench", MuseIcons.computer, workbenchLabel, onClick = onOpenWorkbench),
                    MuseFloatingActionItem("switch", MuseIcons.robot, switchLabel, onClick = onSwitchAssistant),
                    MuseFloatingActionItem("settings", MuseIcons.sliders, settingsLabel) {
                        onNavigate(AgentProfileDestination.ASSISTANT_SETTINGS)
                    },
                ),
            )
        }
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = MusePaddings.screen)
                .padding(bottom = MusePaddings.sectionGap),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.sectionGap),
        ) {
            Column(
                Modifier.fillMaxWidth().padding(top = MuseSpacing.xs),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                Surface(shape = CircleShape, shadowElevation = MuseElevation.low, color = colors.surface) {
                    AssistantAvatar(assistant, avatarSize = MuseBotHeaderSizes.detailAvatar)
                }
                Text(
                    assistant.name,
                    style = MaterialTheme.typography.botDetailName,
                    textAlign = TextAlign.Center,
                )
                AgentStatusLine(modelStatus)
            }

            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FlowRow(
                        Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
                    ) {
                        Text(
                            stringResource(R.string.agent_profile_computer, assistant.name),
                            modifier = Modifier.align(Alignment.CenterVertically),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Surface(
                            modifier = Modifier.align(Alignment.CenterVertically),
                            shape = MuseShapes.pill,
                            color = colors.surfaceContainer,
                        ) {
                            Text(
                                stringResource(environment.badge),
                                modifier = Modifier.padding(horizontal = MuseSpacing.sm, vertical = MuseSpacing.xxs),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                    val environmentLabel = stringResource(R.string.agent_profile_environment)
                    val localLabel = stringResource(R.string.agent_profile_local)
                    val workspaceLabel = stringResource(R.string.home_drawer_hub_workspace)
                    AgentActionMenu(buildList {
                        add(MuseFloatingActionItem("computer", MuseIcons.computer, environmentLabel, onClick = onOpenEnvironment))
                        onOpenRuntime?.let { add(MuseFloatingActionItem("runtime", MuseIcons.terminal, localLabel, onClick = it)) }
                        onOpenWorkspace?.let { add(MuseFloatingActionItem("workspace", MuseIcons.code, workspaceLabel, onClick = it)) }
                    })
                }
                AgentEnvironmentStage(assistant, environment, onOpenLive)
                MuseCapsuleButton(
                    text = stringResource(R.string.agent_profile_environment),
                    onClick = onOpenEnvironment,
                    modifier = Modifier.heightIn(min = MuseBotHeaderSizes.envCtaHeight),
                    variant = IosCapsuleButtonVariant.Secondary,
                    leadingIcon = MuseIcons.computer,
                    labelMaxLines = 2,
                )
            }

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                AgentCapabilityTile(
                    MuseIcons.messages, R.string.agent_profile_channels, channelsConfigured, Modifier.weight(1f),
                ) { onNavigate(AgentProfileDestination.CHANNELS) }
                AgentCapabilityTile(
                    MuseIcons.plug, R.string.agent_profile_mcp, mcpConfigured, Modifier.weight(1f),
                ) { onNavigate(AgentProfileDestination.MCP) }
                if (io.zer0.muse.feature.FeatureFlags.MINI_PHONE && io.zer0.muse.feature.FeatureFlags.MINI_PHONE_ENTRY) {
                    AgentCapabilityTile(
                        MuseIcons.deviceMobile, R.string.home_miniphone_cd, true, Modifier.weight(1f),
                    ) { onNavigate(AgentProfileDestination.MINI_PHONE) }
                }
            }

            val statusLabel = stringResource(R.string.chat_status_title)
            val extensionsLabel = stringResource(R.string.agent_profile_extensions)
            val memoryLabel = stringResource(R.string.agent_profile_memory)
            val personaLabel = stringResource(R.string.agent_profile_persona)
            val modelLabel = stringResource(R.string.agent_profile_model_routing)
            val permissionsLabel = stringResource(R.string.agent_profile_permissions)
            CardGroup(title = { Text(stringResource(R.string.agent_profile_configuration)) }) {
                onOpenStatus?.let { openStatus ->
                    navigationItem(
                        title = statusLabel,
                        onClick = openStatus,
                        value = pendingTaskCount.takeIf { it > 0 }?.toString(),
                    ) { MuseSettingsIcon(MuseIcons.activity) }
                }
                navigationItem(extensionsLabel, { configMenu = AgentProfileConfigMenu.EXTENSIONS }) {
                    MuseSettingsIcon(MuseIcons.box)
                }
                navigationItem(memoryLabel, { configMenu = AgentProfileConfigMenu.MEMORY }) {
                    MuseSettingsIcon(MuseIcons.bookOpen)
                }
                navigationItem(personaLabel, onOpenPersona) { MuseSettingsIcon(MuseIcons.user) }
                navigationItem(modelLabel, onOpenModelRouting) {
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
                    navigationItem(stringResource(label), {
                        configMenu = null
                        onNavigate(destination)
                    }) { MuseSettingsIcon(icon) }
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
            AgentProfileConfigLink(AgentProfileDestination.APPROVALS, R.string.tools_settings_title, MuseIcons.sliders),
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
                items.map { item -> item.copy(onClick = { expanded = false; item.onClick() }) },
                onDismiss = { expanded = false },
            )
        }
    }
}

@Composable
private fun AgentEnvironmentStage(
    assistant: AssistantEntity,
    environment: AgentProfileEnvironment,
    onOpenLive: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(MuseBotHeaderSizes.envStageRadius)
    Surface(
        modifier = Modifier.fillMaxWidth().heightIn(min = MuseBotHeaderSizes.envStageHeight)
            .clip(shape).then(if (onOpenLive != null) Modifier.clickable(role = Role.Button, onClick = onOpenLive) else Modifier),
        shape = shape,
        color = colors.surface,
        border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
    ) {
        Column(
            Modifier.padding(MusePaddings.cardInner),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm, Alignment.CenterVertically),
        ) {
            if (environment.live) {
                Icon(MuseIcons.activity, null, Modifier.size(MuseIconSizes.iconLarge), tint = colors.onSurface)
            } else {
                AssistantAvatar(assistant, avatarSize = MuseAvatarSize.list)
            }
            AgentStatusLine(environment.status)
        }
    }
}

@Composable
private fun AgentStatusLine(status: AgentProfileStatus) {
    val label = stringResource(status.label)
    val colors = MaterialTheme.colorScheme
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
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
        if (status.detail.isNotBlank()) {
            Text(
                status.detail,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun AgentCapabilityTile(
    icon: ImageVector,
    @StringRes label: Int,
    configured: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val radius = MuseBotHeaderSizes.capabilityTileRadius
    val shape = MuseShapes.large
    val unconfiguredLabel = stringResource(R.string.agent_profile_not_configured)
    val outline = colors.menuOutline
    val stroke = if (configured) {
        Modifier.border(MuseBorderWidth.hairline, colors.outlineVariant, shape)
    } else {
        Modifier.drawWithCache {
            val width = MuseBorderWidth.thin.toPx()
            val dash = MuseBotHeaderSizes.capabilityDash.toPx()
            val dashStroke = Stroke(width, pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash)))
            val inset = width / 2
            onDrawBehind {
                drawRoundRect(
                    color = outline,
                    topLeft = Offset(inset, inset),
                    size = Size(size.width - width, size.height - width),
                    cornerRadius = CornerRadius(radius.toPx() - inset),
                    style = dashStroke,
                )
            }
        }
    }
    Column(
        modifier.heightIn(min = MuseBotHeaderSizes.capabilityTileHeight)
            .clip(shape).background(if (configured) colors.surface else Color.Transparent).then(stroke)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { if (!configured) stateDescription = unconfiguredLabel }
            .padding(vertical = MuseSpacing.sm, horizontal = MuseSpacing.xs),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm, Alignment.CenterVertically),
    ) {
        Box {
            Icon(icon, null, Modifier.padding(MuseSpacing.xs).size(MuseIconSizes.icon), tint = colors.onSurface)
            if (!configured) {
                Box(
                    Modifier.align(Alignment.BottomEnd).size(MuseBotHeaderSizes.capabilityBadgeSize)
                        .background(MuseActionColors.container, CircleShape)
                        .border(MuseBorderWidth.hairline, colors.background, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(MuseIcons.plus, null, Modifier.size(MuseIconSizes.iconTiny), tint = MuseActionColors.content)
                }
            }
        }
        Text(stringResource(label), style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
    }
}
