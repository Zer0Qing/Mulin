package io.zer0.muse.ui.agentbot

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.computenode.BotLiveNodeChoice
import io.zer0.muse.computenode.BotLiveNodeCommand
import io.zer0.muse.computenode.BotLiveNodeControl
import io.zer0.muse.computenode.BotLiveNodePhase
import io.zer0.muse.computenode.BotLiveNodeResult
import io.zer0.muse.computenode.BotLiveNodeView
import io.zer0.muse.computenode.botLiveNodeOrigin
import io.zer0.muse.data.agentbot.BotLiveFeatures
import io.zer0.muse.data.agentbot.BotLivePhase
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun BotLiveNodePanel(row: BotLiveRow) {
    val state = row.state
    val binding = state.binding
    val flags by remember(binding.botId) { BotLiveFeatures.observe(binding.botId) }.collectAsStateWithLifecycle()
    val nodes by remember { BotLiveNodeControl.observeNodes() }.collectAsStateWithLifecycle(emptyList())
    val lease by remember(binding) { BotLiveNodeControl.observe(binding) }.collectAsStateWithLifecycle(null)
    val needsPhone by remember(binding.taskId) {
        BotLiveNodeControl.observePhone(binding.taskId)
    }.collectAsStateWithLifecycle(false)
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val scope = rememberCoroutineScope()
    var choose by remember(binding) { mutableStateOf(false) }
    var selected by remember(binding) { mutableStateOf<BotLiveNodeChoice?>(null) }
    var site by remember(binding) { mutableStateOf("") }
    var confirm by remember(state.stateVersion, state.controlSequence, binding) { mutableStateOf(false) }
    var cancel by remember(state.stateVersion, state.controlSequence, binding) { mutableStateOf(false) }
    var busy by remember(binding) { mutableStateOf(false) }
    var showSetup by remember(binding) { mutableStateOf(false) }
    var fingerprint by remember(binding) { mutableStateOf<String?>(null) }
    var result by remember(binding) { mutableStateOf<BotLiveNodeResult?>(null) }
    var desktopInterrupted by remember(binding) { mutableStateOf(false) }
    var desktopAcknowledgedHere by remember(binding) { mutableStateOf(false) }
    val current = flags.enabled && flags.web && state.phase == BotLivePhase.RUNNING && !state.revoked &&
        !state.hasPendingControl && state.unresolvedActions == 0 && binding.runId.isNotBlank()
    val confirmed = lease
    val canChoose = current && !needsPhone && (confirmed == null || confirmed.phase?.closed == true)

    LaunchedEffect(binding, confirmed?.phase, current, lifecycle, desktopInterrupted, desktopAcknowledgedHere) {
        if (confirmed?.phase != BotLiveNodePhase.HUMAN) return@LaunchedEffect
        if (!current || lifecycle != Lifecycle.State.RESUMED) {
            desktopInterrupted = true
            return@LaunchedEffect
        }
        if (desktopInterrupted || !desktopAcknowledgedHere || confirmed.needsReconciliation) return@LaunchedEffect
        while (true) {
            delay(8_000)
            if (!BotLiveNodeControl.keepDesktop(binding)) {
                desktopInterrupted = true
                break
            }
        }
    }

    LaunchedEffect(showSetup) {
        if (!showSetup) return@LaunchedEffect
        try {
            fingerprint = BotLiveNodeControl.fingerprint()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w("BotLiveNode", "Task browser device key could not be read")
            result = BotLiveNodeResult.UNSUPPORTED
        }
    }

    if (!canChoose && confirmed == null) return
    val dispatch: (BotLiveNodeCommand) -> Unit = { command ->
        if (!busy) {
            busy = true
            scope.launch {
                try {
                    val response = BotLiveNodeControl.control(state, command)
                    result = response
                    if (response == BotLiveNodeResult.ACKNOWLEDGED && command == BotLiveNodeCommand.TAKEOVER) {
                        desktopInterrupted = false
                        desktopAcknowledgedHere = true
                    }
                } finally {
                    busy = false
                }
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm), modifier = Modifier.fillMaxWidth()) {
        BotLivePanelHeading(stringResource(R.string.bot_live_node_title))
        if (confirmed != null) {
            val nodeName = nodes.firstOrNull { it.id == confirmed.nodeId }?.name.orEmpty()
            val source = nodeName.ifBlank { stringResource(R.string.bot_live_node_unnamed) }
            val canContinue = current && !busy && !confirmed.needsReconciliation &&
                confirmed.phase != BotLiveNodePhase.HUMAN
            Text(
                text = stringResource(R.string.audit14_device_source, source),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(
                    if (canContinue) R.string.audit14_device_can_send else R.string.audit14_device_cannot_send,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (confirmed.checkedAt > 0) {
                Text(
                    text = stringResource(R.string.audit14_device_last_sync, botLiveTime(confirmed.checkedAt)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!canContinue) {
                Text(
                    text = stringResource(R.string.audit14_switch_to_phone),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (nodeName.isNotBlank()) Text(nodeName, style = MaterialTheme.typography.bodyMedium)
            Text(confirmed.origin, style = MaterialTheme.typography.bodyMedium)
            BotLiveNodeControls(
                view = confirmed,
                mayStart = current,
                uncertain = confirmed.needsReconciliation ||
                    (confirmed.phase == BotLiveNodePhase.HUMAN && (desktopInterrupted || !desktopAcknowledgedHere)),
                busy = busy,
                onControl = { command ->
                    if (command == BotLiveNodeCommand.CANCEL) cancel = true else dispatch(command)
                },
            )
        }
        if (canChoose) {
            BotLiveNodeSelection(
                nodes = if (confirmed == null) nodes else nodes.filter { it.id == confirmed.nodeId },
                expanded = choose,
                selected = selected,
                site = site,
                busy = busy,
                onExpand = { choose = true },
                onSelect = {
                    selected = it
                    choose = false
                },
                onSite = { site = it },
                onConfirm = { confirm = true },
                onSetup = { showSetup = !showSetup },
            )
        }
        when (result) {
            BotLiveNodeResult.STALE -> BotLivePanelNote(stringResource(R.string.bot_live_node_stale))
            BotLiveNodeResult.UNSUPPORTED -> BotLivePanelNote(stringResource(R.string.bot_live_node_unsupported))
            BotLiveNodeResult.UNCERTAIN -> BotLivePanelNote(stringResource(R.string.bot_live_node_unknown))
            BotLiveNodeResult.ACKNOWLEDGED, null -> Unit
        }
        if (showSetup) {
            BotLivePanelNote(stringResource(R.string.bot_live_node_setup))
            fingerprint?.let { SelectionContainer { Text(it, style = MaterialTheme.typography.bodySmall) } }
        }
    }

    val approvedSite = botLiveNodeOrigin(site)
    val approvedNode = selected?.takeIf { choice -> nodes.any { it.id == choice.id } }
    if (confirm && canChoose && approvedNode != null && approvedSite != null) {
        val nodeLabel = approvedNode.name.ifBlank { stringResource(R.string.bot_live_node_unnamed) }
        MuseDialog(
            onDismissRequest = { confirm = false },
            title = stringResource(R.string.bot_live_node_approve),
            content = {
                BotLivePanelNote(stringResource(R.string.bot_live_node_scope, nodeLabel, approvedSite))
            },
            confirmText = stringResource(R.string.bot_live_node_approve),
            confirmEnabled = !busy,
            onConfirm = {
                confirm = false
                busy = true
                scope.launch {
                    try {
                        result = BotLiveNodeControl.approve(state, approvedNode.id, approvedSite)
                    } finally {
                        busy = false
                    }
                }
            },
        )
    }
    if (cancel && confirmed != null) {
        MuseDialog(
            onDismissRequest = { cancel = false },
            title = stringResource(R.string.bot_live_node_cancel),
            content = { BotLivePanelNote(stringResource(R.string.bot_live_node_cancel_note)) },
            confirmText = stringResource(R.string.bot_live_node_cancel),
            onConfirm = {
                cancel = false
                dispatch(BotLiveNodeCommand.CANCEL)
            },
            destructive = true,
        )
    }
}

@Composable
private fun BotLiveNodeSelection(
    nodes: List<BotLiveNodeChoice>,
    expanded: Boolean,
    selected: BotLiveNodeChoice?,
    site: String,
    busy: Boolean,
    onExpand: () -> Unit,
    onSelect: (BotLiveNodeChoice) -> Unit,
    onSite: (String) -> Unit,
    onConfirm: () -> Unit,
    onSetup: () -> Unit,
) {
    if (nodes.isEmpty()) {
        BotLivePanelNote(stringResource(R.string.bot_live_node_empty))
        return
    }
    if (expanded) {
        nodes.forEach { node ->
            MuseCapsuleButton(
                text = node.name.ifBlank { stringResource(R.string.bot_live_node_unnamed) },
                enabled = !busy,
                onClick = { onSelect(node) },
                modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                variant = IosCapsuleButtonVariant.Secondary,
                labelMaxLines = Int.MAX_VALUE,
            )
        }
    } else {
        val name = selected?.name.orEmpty()
        MuseCapsuleButton(
            text = name.ifBlank { stringResource(R.string.bot_live_node_choose) },
            onClick = onExpand,
            enabled = !busy,
            modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget).testTag("bot_live_node_choose"),
            variant = IosCapsuleButtonVariant.Secondary,
            labelMaxLines = Int.MAX_VALUE,
        )
    }
    if (selected != null) {
        MuseTextField(
            value = site,
            onValueChange = onSite,
            label = { Text(stringResource(R.string.bot_live_node_site)) },
            placeholder = { Text("https://example.com") },
            enabled = !busy,
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("bot_live_node_site"),
        )
        BotLiveNodeButton(R.string.bot_live_node_review, !busy && botLiveNodeOrigin(site) != null, onConfirm)
    }
    BotLiveNodeButton(R.string.bot_live_node_setup_button, !busy, onSetup)
}

@Composable
internal fun BotLiveNodeControls(
    view: BotLiveNodeView,
    mayStart: Boolean,
    uncertain: Boolean,
    busy: Boolean,
    onControl: (BotLiveNodeCommand) -> Unit,
) {
    val phase = view.phase
    val label = if (uncertain && phase?.closed != true) {
        R.string.bot_live_node_unknown
    } else {
        when (phase) {
            BotLiveNodePhase.AGENT -> R.string.bot_live_node_agent
            BotLiveNodePhase.HUMAN -> R.string.bot_live_node_human
            BotLiveNodePhase.PAUSED -> R.string.bot_live_node_paused
            BotLiveNodePhase.CANCELLED -> R.string.bot_live_node_cancelled
            BotLiveNodePhase.EXPIRED -> R.string.bot_live_node_expired
            BotLiveNodePhase.MANUAL -> R.string.bot_live_node_manual
            BotLiveNodePhase.STOPPING, BotLiveNodePhase.UNKNOWN, null -> R.string.bot_live_node_unknown
        }
    }
    BotLivePanelNote(stringResource(label))
    if (view.checkedAt > 0) {
        BotLivePanelNote(stringResource(R.string.bot_live_node_checked, botLiveTime(view.checkedAt)))
    }
    if (view.pageStatus != 0) {
        BotLivePanelNote(stringResource(R.string.bot_live_node_page_status, view.pageStatus))
    }
    if (phase?.closed != true) {
        BotLiveNodeButton(R.string.bot_live_node_check, !busy, { onControl(BotLiveNodeCommand.STATUS) }, "check")
        if (phase == BotLiveNodePhase.AGENT || phase == BotLiveNodePhase.HUMAN) {
            BotLiveNodeButton(R.string.bot_live_node_pause, !busy, { onControl(BotLiveNodeCommand.PAUSE) }, "pause")
        }
        if (mayStart && !uncertain) {
            if (phase == BotLiveNodePhase.HUMAN) {
                BotLiveNodeButton(R.string.bot_live_node_return, !busy, { onControl(BotLiveNodeCommand.RETURN) }, "return")
            } else if (phase == BotLiveNodePhase.AGENT || phase == BotLiveNodePhase.PAUSED) {
                BotLiveNodeButton(R.string.bot_live_node_takeover, !busy, { onControl(BotLiveNodeCommand.TAKEOVER) }, "takeover")
            }
        }
        BotLiveNodeButton(R.string.bot_live_node_cancel, !busy, { onControl(BotLiveNodeCommand.CANCEL) }, "cancel")
    }
    if (uncertain || phase == BotLiveNodePhase.MANUAL || phase == BotLiveNodePhase.EXPIRED) {
        BotLivePanelNote(stringResource(R.string.bot_live_node_manual_path))
    }
}

@Composable
private fun BotLiveNodeButton(@StringRes label: Int, enabled: Boolean, click: () -> Unit, tag: String = "") {
    MuseCapsuleButton(
        text = stringResource(label),
        onClick = click,
        enabled = enabled,
        modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget).testTag("bot_live_node_$tag"),
        variant = IosCapsuleButtonVariant.Secondary,
        labelMaxLines = Int.MAX_VALUE,
    )
}
