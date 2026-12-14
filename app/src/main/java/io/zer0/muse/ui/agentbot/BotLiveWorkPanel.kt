package io.zer0.muse.ui.agentbot

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.agentbot.BotLiveEnvironment
import io.zer0.muse.data.agentbot.BotLiveFeatures
import io.zer0.muse.data.agentbot.BotLiveWorkAvailability
import io.zer0.muse.data.agentbot.BotLiveWorkFence
import io.zer0.muse.data.agentbot.BotLiveWorkGate
import io.zer0.muse.data.agentbot.BotLiveWorkWorkspace
import io.zer0.muse.data.agentbot.botLiveWorkAttempt
import io.zer0.muse.data.agentbot.botLiveWorkMailIntent
import io.zer0.muse.data.agentbot.botLiveWorkProvider
import io.zer0.muse.data.agentbot.executionSpaceId
import io.zer0.muse.data.agentbot.inspectBotLiveWorkWorkspace
import io.zer0.muse.data.agentbot.isBotLiveWorkPreview
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.web.WebSearchConfig
import io.zer0.muse.workspace.WorkspaceManager
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

private enum class BotLiveWorkSection { SEARCH, FORM, MAIL, CALENDAR, ROUTINES }

@Composable
internal fun BotLiveWorkPanel(row: BotLiveRow) {
    val state = row.state
    val binding = state.binding
    val task = row.task
    if (!task.nativeLive || task.taskId != binding.taskId || task.revision != binding.revision ||
        task.botId != binding.botId || task.originSessionId != binding.originSessionId ||
        task.requestMessageId != binding.requestMessageId || task.executionSpaceId() != binding.spaceId
    ) {
        return
    }
    if (!row.ux89CanShowWork() || !BotLiveWorkFence.permitsWork(state)) return
    val ledger = BotLiveEnvironment.repository.liveLedger ?: return
    val flags by remember(binding.botId) { BotLiveFeatures.observe(binding.botId) }.collectAsStateWithLifecycle()
    if (!flags.enabled) return
    val settings: SettingsRepository = koinInject()
    val workspace: WorkspaceManager = koinInject()
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val fence = remember(state) { BotLiveWorkFence(state) }
    val attached = remember(fence, lifecycle) { AtomicBoolean(true) }
    DisposableEffect(attached) {
        onDispose { attached.set(false) }
    }
    val gate = remember(ledger, attached) {
        BotLiveWorkGate(
            fence,
            enabled = { attached.get() && BotLiveFeatures.enabled(binding.botId) },
            ownsOrigin = {
                lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && BotLiveEnvironment.isCurrent(it)
            },
            readState = ledger::get,
        )
    }
    val config by settings.webSearchConfigFlow.collectAsStateWithLifecycle(initialValue = WebSearchConfig())
    val routinesFlow = remember(binding) {
        BotLiveEnvironment.repository.observeRoutines(binding.botId)
            .map { routines -> routines.filter { it.isBotLiveWorkPreview(binding) } }
            .catch { Logger.w("BotLiveWork", "Could not list task workflow previews") }
    }
    val routines by routinesFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val canWork = gate.locallyEnabled()
    val workspaceStatus by produceState<BotLiveWorkWorkspace?>(null, fence, canWork) {
        value = if (canWork && botLiveWorkAttempt({ false }) { gate.current() }) {
            botLiveWorkAttempt({ BotLiveWorkWorkspace.UNAVAILABLE }) {
                inspectBotLiveWorkWorkspace(workspace, binding.originSessionId)
            }
        } else {
            null
        }
    }
    val mailAvailable = remember(context, fence) {
        botLiveWorkAttempt({ false }) { botLiveWorkMailIntent().resolveActivity(context.packageManager) != null }
    }
    val provider = config.botLiveWorkProvider()
    val searchState = when {
        !flags.web -> BotLiveWorkAvailability.LOCKED
        provider == null -> BotLiveWorkAvailability.CONNECT
        else -> BotLiveWorkAvailability.READ
    }

    key(fence) {
        var open by remember { mutableStateOf<BotLiveWorkSection?>(null) }
        var failed by remember { mutableStateOf(false) }
        var checking by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        fun select(section: BotLiveWorkSection) {
            if (checking) return
            if (open == section) {
                open = null
                return
            }
            checking = true
            scope.launch {
                try {
                    failed = !botLiveWorkAttempt({ false }) { gate.current() }
                    if (!failed) open = section
                } finally {
                    checking = false
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
            Text(stringResource(R.string.bot_live_work_title), style = MaterialTheme.typography.titleSmall)
            if (!canWork || failed) {
                BotLiveWorkNote(R.string.ux89_tasks_work_changed)
                return@Column
            }
            if (checking) MuseSpinner()
            Ui106BotDeskSurface {
                Column {
                    val controlsEnabled = canWork && !checking
                    BotLiveWorkChoice(R.string.bot_live_work_search, searchState, controlsEnabled, "search",
                        expanded = open == BotLiveWorkSection.SEARCH) { select(BotLiveWorkSection.SEARCH) }
                    if (open == BotLiveWorkSection.SEARCH) {
                        Column(Modifier.padding(MuseSpacing.md)) {
                            BotLiveWorkSearchPanel(fence, gate, settings, provider, canWork && flags.web)
                        }
                    }
                    MuseDivider(startIndent = MuseSpacing.md)
                    BotLiveWorkChoice(R.string.bot_live_work_form, BotLiveWorkAvailability.DRAFT, controlsEnabled, "form",
                        expanded = open == BotLiveWorkSection.FORM) { select(BotLiveWorkSection.FORM) }
                    if (open == BotLiveWorkSection.FORM) {
                        Column(Modifier.padding(MuseSpacing.md)) {
                            BotLiveWorkDraftPanel(BotLiveWorkDraftKind.FORM, fence, gate, canWork)
                        }
                    }
                    MuseDivider(startIndent = MuseSpacing.md)
                    BotLiveWorkChoice(
                        R.string.bot_live_work_mail,
                        if (mailAvailable) BotLiveWorkAvailability.PERSON else BotLiveWorkAvailability.DRAFT,
                        controlsEnabled, "mail", expanded = open == BotLiveWorkSection.MAIL,
                    ) { select(BotLiveWorkSection.MAIL) }
                    if (open == BotLiveWorkSection.MAIL) {
                        Column(Modifier.padding(MuseSpacing.md)) {
                            BotLiveWorkDraftPanel(BotLiveWorkDraftKind.MAIL, fence, gate, canWork, mailAvailable)
                        }
                    }
                    MuseDivider(startIndent = MuseSpacing.md)
                    BotLiveWorkChoice(
                        R.string.bot_live_work_calendar, BotLiveWorkAvailability.PERSON, controlsEnabled, "calendar",
                        expanded = open == BotLiveWorkSection.CALENDAR,
                    ) { select(BotLiveWorkSection.CALENDAR) }
                    if (open == BotLiveWorkSection.CALENDAR) {
                        Column(Modifier.padding(MuseSpacing.md)) {
                            BotLiveWorkDraftPanel(BotLiveWorkDraftKind.CALENDAR, fence, gate, canWork)
                        }
                    }
                    MuseDivider(startIndent = MuseSpacing.md)
                    BotLiveWorkChoice(
                        R.string.bot_live_work_routine,
                        if (routines.isEmpty()) BotLiveWorkAvailability.UNSUPPORTED else BotLiveWorkAvailability.READ,
                        controlsEnabled, "routine", expanded = open == BotLiveWorkSection.ROUTINES,
                    ) { select(BotLiveWorkSection.ROUTINES) }
                    if (open == BotLiveWorkSection.ROUTINES) {
                        Column(Modifier.padding(MuseSpacing.md)) {
                            BotLiveWorkRoutinePanel(fence, gate, canWork, routines)
                        }
                    }
                }
            }
            workspaceStatus?.let { access ->
                BotLiveWorkNote(
                    when (access) {
                        BotLiveWorkWorkspace.NOT_SELECTED -> R.string.bot_live_work_workspace_unselected
                        BotLiveWorkWorkspace.UNAVAILABLE -> R.string.bot_live_work_workspace_unavailable
                        BotLiveWorkWorkspace.READ -> R.string.bot_live_work_workspace_read
                        BotLiveWorkWorkspace.WRITE -> R.string.bot_live_work_workspace_write
                    },
                )
            }
        }
    }
}

@Composable
internal fun BotLiveWorkChoice(
    title: Int,
    availability: BotLiveWorkAvailability,
    enabled: Boolean,
    id: String,
    expanded: Boolean? = null,
    onClick: () -> Unit,
) {
    val statusLabel = stringResource(
        when (availability) {
            BotLiveWorkAvailability.READ -> R.string.bot_live_work_read
            BotLiveWorkAvailability.DRAFT -> R.string.bot_live_work_write_draft
            BotLiveWorkAvailability.CONNECT -> R.string.bot_live_work_connect
            BotLiveWorkAvailability.PERSON -> R.string.bot_live_work_person
            BotLiveWorkAvailability.UNSUPPORTED -> R.string.bot_live_work_unsupported
            BotLiveWorkAvailability.LOCKED -> R.string.bot_live_work_closed
        },
    )
    Ui106BotDeskRow(
        title = stringResource(title),
        detail = statusLabel,
        modifier = Modifier.testTag("bot_live_work_$id"),
        expanded = expanded,
        enabled = enabled && availability !in setOf(
            BotLiveWorkAvailability.LOCKED, BotLiveWorkAvailability.CONNECT, BotLiveWorkAvailability.UNSUPPORTED,
        ),
        onClick = onClick,
    )
}

@Composable
internal fun BotLiveWorkButton(label: String, tag: String, enabled: Boolean, onClick: () -> Unit) {
    MuseCapsuleButton(
        text = label,
        onClick = onClick,
        enabled = enabled,
        variant = IosCapsuleButtonVariant.Secondary,
        labelMaxLines = 3,
        modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget).testTag(tag),
    )
}

@Composable
internal fun BotLiveWorkField(
    label: Int,
    value: String,
    enabled: Boolean,
    tag: String,
    singleLine: Boolean = true,
    placeholder: String? = null,
    onChange: (String) -> Unit,
) {
    MuseTextField(
        value = value,
        onValueChange = onChange,
        enabled = enabled,
        label = { Text(stringResource(label)) },
        placeholder = { if (placeholder != null) Text(placeholder) },
        singleLine = singleLine,
        maxLines = if (singleLine) 1 else 6,
        modifier = Modifier.fillMaxWidth().testTag(tag),
    )
}

@Composable
internal fun BotLiveWorkNote(label: Int) {
    BotLiveWorkText(stringResource(label))
}

@Composable
internal fun BotLiveWorkText(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
