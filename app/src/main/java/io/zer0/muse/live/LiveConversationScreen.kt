package io.zer0.muse.live

import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.outlined.Headset
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository.Companion.BUILT_IN_ASSISTANT_AVATAR_PATH
import io.zer0.muse.data.assistant.AssistantRepository.Companion.BUILT_IN_ASSISTANT_ID
import io.zer0.muse.ui.common.form.voiceControlKeys
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.AssistantAvatar
import io.zer0.muse.ui.theme.MuseActionColors
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.pill

internal data class LiveCallChoice(val id: String, val label: String)

internal data class LiveCallSetup(
    val providers: List<LiveCallChoice> = emptyList(),
    val providerId: String? = null,
    val materials: List<LiveCallChoice> = emptyList(),
    val materialId: String? = null,
    @StringRes val providerIssue: Int? = null,
    val microphoneDenied: Boolean = false,
    val microphoneNeedsSettings: Boolean = false,
    /** 模型或播报不可用时，给出一条真正可用的听写退路。 */
    val offerDictationFallback: Boolean = false,
)

internal data class LiveCallActions(
    val minimize: () -> Unit = {},
    val hangUp: () -> Unit = {},
    val start: () -> Unit = {},
    val openProviderSettings: () -> Unit = {},
    val openAppSettings: () -> Unit = {},
    val chooseProvider: (String) -> Unit = {},
    val chooseMaterial: (String?) -> Unit = {},
    val mute: () -> Unit = {},
    val chooseRoute: (LiveRoute) -> Unit = {},
    val changeMode: () -> Unit = {},
    val manualDown: () -> Boolean = { false },
    val manualUp: () -> Unit = {},
    val manualCancel: () -> Unit = {},
    val interrupt: () -> Unit = {},
    val share: (LiveShareMode) -> Unit = {},
    val stopSharing: () -> Unit = {},
    val setBackground: (Boolean) -> Unit = {},
    val saveUtterance: (String) -> Unit = {},
    val approve: (LiveApproval, Boolean) -> Unit = { _, _ -> },
    val openReceipt: (String) -> Unit = {},
    /** 退出通话并回到输入框开始听写（文字进草稿，不直接发送）。 */
    val startDictation: () -> Unit = {},
)

private enum class CallPanel { CAPTIONS, OPTIONS, OUTPUT }

@Composable
internal fun LiveConversationScreen(
    assistant: AssistantEntity?,
    state: LiveState,
    duration: String?,
    setup: LiveCallSetup,
    actions: LiveCallActions,
    modifier: Modifier = Modifier,
    share: LiveShareState? = null,
    requestingShare: Boolean = false,
    background: LiveBackground = LiveBackground.OFF,
    savedUtterance: String = "",
    savingUtterance: Boolean = false,
) {
    var panel by rememberSaveable { mutableStateOf<CallPanel?>(null) }
    val canSetUp = !state.connected && state.phase != LivePhase.CONNECTING
    val name = assistant?.name?.takeIf(String::isNotBlank) ?: stringResource(R.string.assistant_repo_default_name)
    val microphoneBlocked = canSetUp && setup.providerIssue == null && setup.microphoneDenied
    val status = when {
        microphoneBlocked -> R.string.live_call_mic_denied
        state.phase == LivePhase.IDLE && setup.providerIssue != null -> R.string.live_call_setup_status
        else -> state.status()
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(modifier.fillMaxSize().padding(horizontal = MusePaddings.screen)) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Box(Modifier.align(Alignment.CenterStart)) {
                    CallIconButton(
                        icon = if (canSetUp) MuseIcons.x else MuseIcons.chevronDown,
                        label = stringResource(if (canSetUp) R.string.common_close else R.string.live_call_minimize),
                        onClick = if (canSetUp) actions.hangUp else actions.minimize,
                    )
                }
                if (duration != null) {
                    Text(
                        text = duration,
                        modifier = Modifier.padding(horizontal = MuseIconSizes.touchTarget),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                        textAlign = TextAlign.Center,
                    )
                }
            }

            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                val viewportHeight = maxHeight
                val compact = viewportHeight < MuseIconSizes.touchTarget * 9 || maxWidth < MuseIconSizes.touchTarget * 7
                Column(
                    modifier = Modifier.widthIn(max = MuseIconSizes.touchTarget * 11).fillMaxWidth()
                        .verticalScroll(rememberScrollState()).heightIn(min = viewportHeight)
                        .padding(top = MuseSpacing.md, bottom = MuseSpacing.lg),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                ) {
                    Spacer(Modifier.weight(1f))
                    CallIdentity(
                        name,
                        assistant,
                        state,
                        status,
                        error = microphoneBlocked || state.phase == LivePhase.FAILED,
                        compact = compact,
                        modifier = Modifier.align(Alignment.CenterHorizontally),
                    )
                    Spacer(Modifier.weight(1f))

                    state.failure?.let { failure -> CallNotice(stringResource(failure.message())) }
                    if (state.routeFailed) CallNotice(stringResource(R.string.live_call_output_error))
                    if (state.shortRecording && state.connected) CallNotice(stringResource(R.string.audio_live_too_short))
                    if (canSetUp) {
                        CallSetup(setup, actions)
                        if (state.failure == LiveFailure.ACCESS && setup.providerIssue == null) {
                            CallButton(R.string.live_call_open_providers, actions.openProviderSettings)
                        }
                    }
                    if (state.connected) {
                        if (share != null || requestingShare) {
                            SharingNotice(share, actions.stopSharing, requestingShare)
                        }
                        state.approval?.let { ApprovalCard(it, state.saving, actions.approve) }
                        state.receipt?.let { receipt ->
                            CallButton(R.string.live_open_receipt, { actions.openReceipt(receipt) }, icon = MuseIcons.clipboard)
                        }
                        if (!state.handsFree && !state.muted) ManualVoiceControl(state.recording, actions)
                        if (state.phase == LivePhase.THINKING || state.phase == LivePhase.SPEAKING) {
                            CallButton(R.string.live_interrupt, actions.interrupt, icon = MuseIcons.stop)
                        }
                        panel?.let { current ->
                            val panelStart = remember { BringIntoViewRequester() }
                            Column(Modifier.bringIntoViewRequester(panelStart)) {
                                when (current) {
                                    CallPanel.CAPTIONS -> CaptionsPanel(name, state, savedUtterance, savingUtterance, actions.saveUtterance)
                                    CallPanel.OPTIONS -> OptionsPanel(state, share != null || requestingShare, background, actions)
                                    CallPanel.OUTPUT -> OutputPanel(state, actions.chooseRoute)
                                }
                            }
                            LaunchedEffect(current) {
                                withFrameNanos {}
                                panelStart.bringIntoView()
                            }
                        }
                    }
                }
            }

            if (canSetUp) {
                if (setup.providerIssue == null) {
                    val label = when {
                        setup.microphoneNeedsSettings -> R.string.live_call_mic_settings
                        setup.microphoneDenied -> R.string.live_call_mic_again
                        state.phase == LivePhase.FAILED -> R.string.common_retry
                        else -> R.string.live_call_start
                    }
                    CallButton(
                        label,
                        if (setup.microphoneNeedsSettings) actions.openAppSettings else actions.start,
                        primary = true,
                        icon = when (label) {
                            R.string.live_call_mic_settings -> MuseIcons.sliders
                            R.string.live_call_mic_again -> MuseIcons.microphone
                            R.string.common_retry -> MuseIcons.refresh
                            else -> MuseIcons.phone
                        },
                        modifier = Modifier.align(Alignment.CenterHorizontally).widthIn(max = MuseIconSizes.touchTarget * 11),
                    )
                }
            } else {
                CallDock(
                    state = state,
                    panel = panel,
                    onPanel = { panel = if (panel == it) null else it },
                    mute = actions.mute,
                    hangUp = actions.hangUp,
                )
            }
            Spacer(Modifier.size(MuseSpacing.md))
        }
    }
}

@Composable
private fun CallIdentity(
    name: String,
    assistant: AssistantEntity?,
    state: LiveState,
    @StringRes status: Int,
    error: Boolean,
    compact: Boolean,
    modifier: Modifier,
) {
    val portraitSize = MuseIconSizes.touchTarget * if (compact) 2 else 3
    val scheme = MaterialTheme.colorScheme
    val active = state.connected && !state.muted
    val emphasized = state.phase == LivePhase.SPEAKING || state.phase == LivePhase.THINKING || state.recording
    val sweep = when {
        state.phase == LivePhase.CONNECTING -> 46f
        state.phase == LivePhase.FAILED || state.muted -> 0f
        emphasized -> 118f
        active -> 66f
        else -> 0f
    }
    val arc by animateFloatAsState(sweep, MuseMotion.tween(MuseAnimation.NORMAL_MS), label = "Call portrait")
    val ringColor = if (error) scheme.error else scheme.outlineVariant
    Column(
        modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        Box(Modifier.size(portraitSize + MuseSpacing.xxxl + MuseSpacing.sm), contentAlignment = Alignment.Center) {
            PortraitRing(portraitSize, ringColor, scheme.primary, if (MuseMotion.isReducedMotion()) sweep else arc)
            CallPortrait(assistant, portraitSize)
        }
        Text(
            name,
            modifier = Modifier.semantics { heading() },
            style = if (compact) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.headlineMedium,
            textAlign = TextAlign.Center,
        )
        Text(
            stringResource(status),
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = if (error) scheme.error else scheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun PortraitRing(portraitSize: Dp, track: Color, accent: Color, sweep: Float) {
    Canvas(Modifier.fillMaxSize()) {
        val radius = (portraitSize / 2 + MuseSpacing.sm).toPx()
        val bounds = Size(radius * 2, radius * 2)
        val origin = center - Offset(radius, radius)
        drawCircle(track, radius = radius, style = Stroke(MuseSpacing.xxs.toPx()))
        if (sweep > 0f) {
            val stroke = Stroke(MuseSpacing.xxs.toPx(), cap = StrokeCap.Round)
            drawArc(accent, -90f - sweep / 2, sweep, false, origin, bounds, style = stroke)
            drawArc(accent, 90f - sweep / 2, sweep, false, origin, bounds, style = stroke)
        }
    }
}

@Composable
private fun CallPortrait(assistant: AssistantEntity?, size: Dp) {
    val packageName = LocalContext.current.packageName
    val builtInPortrait = "android.resource://$packageName/$BUILT_IN_ASSISTANT_AVATAR_PATH"
    val customAvatar = assistant?.takeUnless {
        it.id == BUILT_IN_ASSISTANT_ID && (it.avatarImageUrl.isBlank() || it.avatarImageUrl == builtInPortrait) && it.avatarEmoji.isBlank()
    }
    if (customAvatar == null) {
        Image(
            painterResource(R.drawable.xiaomu_bot_avatar),
            contentDescription = null,
            modifier = Modifier.size(size).clip(CircleShape),
            contentScale = ContentScale.Crop,
        )
    } else {
        val portrait = if (customAvatar.id == BUILT_IN_ASSISTANT_ID && customAvatar.avatarImageUrl == builtInPortrait) {
            customAvatar.copy(avatarImageUrl = "")
        } else {
            customAvatar
        }
        AssistantAvatar(portrait, Modifier.clearAndSetSemantics {}, avatarSize = size)
    }
}

@Composable
private fun CallDock(state: LiveState, panel: CallPanel?, onPanel: (CallPanel) -> Unit, mute: () -> Unit, hangUp: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    HorizontalDivider(color = colors.outlineVariant)
    if (state.connected) {
        Row(
            Modifier.fillMaxWidth().padding(top = MuseSpacing.xs),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DockShortcut(
                stringResource(if (panel == CallPanel.CAPTIONS) R.string.live_call_caption_collapse else R.string.live_call_captions),
                MuseIcons.messages,
                panel == CallPanel.CAPTIONS,
                { onPanel(CallPanel.CAPTIONS) },
                Modifier.weight(1f),
            )
            DockShortcut(
                stringResource(R.string.live_call_turn_controls),
                MuseIcons.moreHorizontal,
                panel == CallPanel.OPTIONS,
                { onPanel(CallPanel.OPTIONS) },
                Modifier.weight(1f),
            )
        }
    }
    Row(
        Modifier.fillMaxWidth().padding(top = MuseSpacing.sm),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.Top,
    ) {
        if (state.connected) {
            DockAction(
                label = stringResource(if (state.muted) R.string.live_unmute else R.string.live_mute),
                icon = if (state.muted) Icons.Outlined.MicOff else MuseIcons.microphone,
                onClick = mute,
                selected = state.muted,
                modifier = Modifier.weight(1f),
            )
            DockAction(
                label = stringResource(R.string.live_call_output),
                icon = if (state.route?.kind == LiveRoute.Kind.HEADSET) Icons.Outlined.Headset else MuseIcons.volume,
                onClick = { onPanel(CallPanel.OUTPUT) },
                selected = panel == CallPanel.OUTPUT,
                description = stringResource(state.route.label()),
                modifier = Modifier.weight(1f),
            )
        }
        DockAction(
            stringResource(R.string.live_call_end),
            Icons.Filled.CallEnd,
            hangUp,
            danger = true,
            modifier = if (state.connected) Modifier.weight(1f) else Modifier,
        )
    }
}

@Composable
private fun DockShortcut(label: String, icon: ImageVector, selected: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = modifier.semantics {
            role = Role.Button
            this.selected = selected
        },
        shape = MuseShapes.pill,
        color = if (selected) scheme.secondaryContainer else scheme.surface,
        contentColor = if (selected) scheme.onSecondaryContainer else scheme.onSurfaceVariant,
    ) {
        Row(
            Modifier.heightIn(min = MuseIconSizes.touchTarget).padding(horizontal = MuseSpacing.sm),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, null, Modifier.size(MuseIconSizes.iconMedium))
            Text(label, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun DockAction(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    danger: Boolean = false,
    selected: Boolean = false,
    description: String? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val background = when {
        danger -> scheme.error
        selected -> scheme.primaryContainer
        else -> scheme.surfaceContainerHigh
    }
    val foreground = when {
        danger -> scheme.onError
        selected -> scheme.onPrimaryContainer
        else -> scheme.onSurface
    }
    Surface(
        onClick = onClick,
        modifier = modifier.semantics {
            role = Role.Button
            if (description != null) stateDescription = description
        },
        shape = MuseShapes.medium,
        color = scheme.surface,
    ) {
        Column(
            Modifier.padding(horizontal = MuseSpacing.xs, vertical = MuseSpacing.xxs),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            Box(
                Modifier.size(MuseIconSizes.fab).background(background, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, null, Modifier.size(MuseIconSizes.icon), tint = foreground)
            }
            Text(label, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun CallIconButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = Modifier.semantics { role = Role.Button },
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Box(Modifier.size(MuseIconSizes.touchTarget), contentAlignment = Alignment.Center) {
            Icon(icon, label, Modifier.size(MuseIconSizes.icon))
        }
    }
}

@Composable
private fun CallSetup(setup: LiveCallSetup, actions: LiveCallActions) {
    var showProviders by rememberSaveable { mutableStateOf(false) }
    var showMaterials by rememberSaveable { mutableStateOf(false) }
    if (setup.providerIssue != null) {
        CallNotice(stringResource(setup.providerIssue), error = setup.providerIssue != R.string.live_call_provider_loading)
        if (setup.providerIssue != R.string.live_call_provider_loading) {
            CallButton(R.string.live_call_open_providers, actions.openProviderSettings)
            if (setup.offerDictationFallback) {
                CallButton(R.string.live_call_fallback_dictation, actions.startDictation, icon = MuseIcons.microphone)
            }
            CallButton(R.string.live_call_fallback_text_chat, actions.hangUp, icon = MuseIcons.chat)
        }
        return
    }
    Surface(shape = MuseShapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(
            Modifier.fillMaxWidth().padding(MuseSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            val provider = setup.providers.firstOrNull { it.id == setup.providerId }
            if (provider != null) {
                CallSectionTitle(stringResource(R.string.live_call_provider))
                Text(provider.label, style = MaterialTheme.typography.bodyMedium)
                if (setup.providers.size > 1) {
                    CallButton(R.string.live_call_pick_provider, { showProviders = !showProviders })
                }
                if (showProviders) {
                    setup.providers.forEach { choice ->
                        CallChoiceRow(choice.label, choice.id == setup.providerId) {
                            actions.chooseProvider(choice.id)
                            showProviders = false
                        }
                    }
                }
            }
            Text(stringResource(R.string.live_consent), style = MaterialTheme.typography.bodyMedium)
            val material = setup.materials.firstOrNull { it.id == setup.materialId }
            if (material != null) {
                Text(stringResource(R.string.quick_task_inbox_live_consent, material.label), style = MaterialTheme.typography.bodyMedium)
                CallButton(R.string.quick_task_inbox_live_clear, { actions.chooseMaterial(null) })
            } else if (setup.materials.isNotEmpty()) {
                CallButton(R.string.quick_task_inbox_choose, { showMaterials = !showMaterials }, icon = MuseIcons.paperclip)
                if (showMaterials) {
                    setup.materials.forEach { choice ->
                        CallChoiceRow(choice.label, false) {
                            actions.chooseMaterial(choice.id)
                            showMaterials = false
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SharingNotice(share: LiveShareState?, stop: () -> Unit, requesting: Boolean) {
    if (share?.failed == true) return
    CallPanelSurface {
        CallSectionTitle(stringResource(if (share?.ready == true) R.string.live_sharing else R.string.live_sharing_wait))
        if (!requesting) CallButton(R.string.live_share_stop, stop, icon = MuseIcons.stop)
    }
}

@Composable
private fun OutputPanel(state: LiveState, choose: (LiveRoute) -> Unit) {
    CallPanelSurface {
        CallSectionTitle(stringResource(R.string.live_call_output))
        if (state.routes.isEmpty()) Text(stringResource(R.string.live_call_output_default), style = MaterialTheme.typography.bodyMedium)
        state.routes.forEach { route ->
            val base = route.name.ifBlank { stringResource(route.label()) }
            val label = if (route.deviceId != null && state.routes.count { it.kind == route.kind && it.name == route.name } > 1) {
                "$base (${route.deviceId})"
            } else {
                base
            }
            CallChoiceRow(label, state.route == route) { choose(route) }
        }
    }
}

@Composable
private fun OptionsPanel(state: LiveState, sharing: Boolean, background: LiveBackground, actions: LiveCallActions) {
    CallPanelSurface {
        CallSectionTitle(stringResource(R.string.live_call_mode))
        CallButton(
            if (state.handsFree) R.string.live_manual else R.string.live_automatic,
            actions.changeMode,
            enabled = state.phase == LivePhase.LISTENING && !state.recording,
        )
        if (!sharing) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            CallSectionTitle(stringResource(R.string.live_call_share))
            Text(stringResource(R.string.live_call_share_once_info), style = MaterialTheme.typography.bodyMedium)
            CallButton(R.string.live_share_once, { actions.share(LiveShareMode.ONCE) }, icon = MuseIcons.computer)
            Text(stringResource(R.string.live_call_share_continuous_info), style = MaterialTheme.typography.bodyMedium)
            CallButton(R.string.live_share_continuous, { actions.share(LiveShareMode.CONTINUOUS) }, icon = MuseIcons.computer)
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        CallSectionTitle(stringResource(R.string.live_call_background))
        when (background) {
            LiveBackground.OFF -> CallButton(R.string.live_call_background_on, { actions.setBackground(true) })
            LiveBackground.STARTING -> Text(stringResource(R.string.live_call_background_starting))
            LiveBackground.ACTIVE -> CallButton(R.string.live_call_background_off, { actions.setBackground(false) })
            LiveBackground.UNAVAILABLE -> {
                Text(stringResource(R.string.live_call_background_unavailable), style = MaterialTheme.typography.bodyMedium)
                CallButton(R.string.live_call_background_on, { actions.setBackground(true) })
                CallButton(R.string.live_call_app_settings, actions.openAppSettings)
            }
        }
    }
}

@Composable
private fun ManualVoiceControl(recording: Boolean, actions: LiveCallActions) {
    val latest by rememberUpdatedState(actions)
    val focused = LocalWindowInfo.current.isWindowFocused
    DisposableEffect(focused) { onDispose { latest.manualCancel() } }
    fun activate(): Boolean {
        if (!focused) return false
        if (!recording) return latest.manualDown()
        latest.manualUp()
        return true
    }

    fun cancel(): Boolean {
        if (recording) latest.manualCancel()
        return recording
    }

    val actionLabel = stringResource(if (recording) R.string.chat_voice_send_accessible else R.string.chat_voice_start_accessible)
    val cancelLabel = stringResource(R.string.live_call_cancel_recording)
    val label = stringResource(if (recording) R.string.live_call_release_or_cancel else R.string.live_hold)
    Surface(
        Modifier.fillMaxWidth()
            .semantics {
                role = Role.Button
                contentDescription = label
                onClick(actionLabel) { activate() }
                if (recording) customActions = listOf(CustomAccessibilityAction(cancelLabel) { cancel() })
            }
            .voiceControlKeys(::activate, ::cancel)
            .pointerInput(focused) {
                if (!focused) return@pointerInput
                detectTapGestures(onPress = {
                    if (!latest.manualDown()) return@detectTapGestures
                    var released = false
                    try {
                        released = tryAwaitRelease()
                    } finally {
                        if (released) latest.manualUp() else latest.manualCancel()
                    }
                })
            },
        shape = MuseShapes.pill,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        Text(
            label,
            Modifier.clearAndSetSemantics {}.padding(MuseSpacing.lg),
            style = MaterialTheme.typography.labelLarge,
            textAlign = TextAlign.Center,
        )
    }
    if (recording) CallButton(R.string.live_call_cancel_recording, actions.manualCancel)
}

@Composable
private fun ApprovalCard(approval: LiveApproval, saving: Boolean, approve: (LiveApproval, Boolean) -> Unit) {
    var expanded by rememberSaveable(approval.id) { mutableStateOf(false) }
    CallPanelSurface {
        CallSectionTitle(stringResource(R.string.live_checklist_review))
        Text(approval.checklist.title, style = MaterialTheme.typography.bodyLarge)
        CallButton(
            if (expanded) R.string.live_call_collapse_review else R.string.live_call_review,
            { expanded = !expanded },
            icon = if (expanded) MuseIcons.chevronUp else MuseIcons.chevronDown,
        )
        if (expanded) {
            approval.checklist.items.forEachIndexed { index, item ->
                Text(stringResource(R.string.live_checklist_item, index + 1, item), style = MaterialTheme.typography.bodyMedium)
            }
            CallButton(R.string.live_create_checklist, { approve(approval, true) }, enabled = !saving, primary = true)
            CallButton(R.string.live_call_decline, { approve(approval, false) }, enabled = !saving)
        }
    }
}

@Composable
private fun CaptionsPanel(assistant: String, state: LiveState, saved: String, saving: Boolean, onSave: (String) -> Unit) {
    val turns = state.captions
    val draft = state.caption.takeIf { it.isNotBlank() && turns.lastOrNull()?.text != it }
    CallPanelSurface {
        CallSectionTitle(stringResource(R.string.live_call_captions))
        if (turns.isEmpty() && draft == null) {
            Text(stringResource(R.string.live_call_no_captions), style = MaterialTheme.typography.bodyMedium)
        }
        Column(
            Modifier.heightIn(max = MuseIconSizes.touchTarget * 5).verticalScroll(rememberScrollState(), reverseScrolling = true),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
        ) {
            turns.forEach { turn ->
                CaptionTurn(if (turn.isUser) stringResource(R.string.live_call_caption_you) else assistant, turn.text, turn.interrupted)
            }
            if (draft != null) CaptionTurn(assistant, draft)
        }
        if (state.userCaption.isNotBlank()) {
            val isSaved = saved == state.userCaption
            CallButton(
                if (isSaved) R.string.quick_task_inbox_live_saved else R.string.quick_task_inbox_save,
                { onSave(state.userCaption) },
                enabled = !isSaved && !saving,
                icon = MuseIcons.inbox,
            )
        }
    }
}

@Composable
private fun CaptionTurn(speaker: String, text: String, interrupted: Boolean = false) {
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
        Text(speaker, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        if (text.isNotBlank()) Text(text, style = MaterialTheme.typography.bodyLarge)
        if (interrupted) {
            Text(
                stringResource(R.string.live_call_caption_interrupted),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun CallPanelSurface(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Surface(shape = MuseShapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(
            Modifier.fillMaxWidth().padding(MuseSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            content = content,
        )
    }
}

@Composable
private fun CallChoiceRow(label: String, selected: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().semantics { this.selected = selected },
        shape = MuseShapes.medium,
        color = if (selected) scheme.secondaryContainer else scheme.surfaceContainerHigh,
        contentColor = if (selected) scheme.onSecondaryContainer else scheme.onSurface,
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget).padding(MuseSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            if (selected) Icon(MuseIcons.check, null, Modifier.size(MuseIconSizes.iconMedium))
        }
    }
}

@Composable
private fun CallSectionTitle(text: String) {
    Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
}

@Composable
private fun CallNotice(text: String, error: Boolean = true) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = MuseShapes.medium,
        color = if (error) scheme.errorContainer else scheme.surfaceContainerLow,
        contentColor = if (error) scheme.onErrorContainer else scheme.onSurfaceVariant,
    ) {
        Text(
            text,
            Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }.padding(MuseSpacing.lg),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun CallButton(
    @StringRes label: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    primary: Boolean = false,
) {
    val background = if (primary) MuseActionColors.container else MuseActionColors.tonalContainer
    val foreground = if (primary) MuseActionColors.content else MuseActionColors.tonalContent
    Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().semantics { role = Role.Button },
        enabled = enabled,
        shape = MuseShapes.pill,
        color = if (enabled) background else background.copy(alpha = MuseActionColors.disabledAlpha),
        contentColor = if (enabled) foreground else MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Row(
            Modifier.heightIn(min = MuseIconSizes.touchTarget).padding(horizontal = MuseSpacing.lg, vertical = MuseSpacing.sm),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) Icon(icon, null, Modifier.size(MuseIconSizes.iconMedium))
            Text(
                stringResource(label),
                Modifier.weight(1f, fill = false),
                style = MaterialTheme.typography.labelLarge,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@StringRes
private fun LiveState.status(): Int = when (phase) {
    LivePhase.IDLE -> R.string.live_idle
    LivePhase.CONNECTING -> R.string.live_connecting
    LivePhase.LISTENING -> when {
        muted -> R.string.live_muted
        recording -> R.string.live_call_recording
        !handsFree -> R.string.live_call_waiting
        else -> R.string.live_listening
    }
    LivePhase.THINKING -> R.string.live_thinking
    LivePhase.SPEAKING -> R.string.live_speaking
    LivePhase.FAILED -> R.string.live_disconnected
}

@StringRes
private fun LiveFailure.message(): Int = when (this) {
    LiveFailure.CONNECTION -> R.string.live_network_error
    LiveFailure.ACCESS -> R.string.live_access_error
    LiveFailure.AUDIO -> R.string.live_audio_error
    LiveFailure.STORAGE -> R.string.live_save_error
    LiveFailure.SCREEN -> R.string.live_share_error
    LiveFailure.BACKGROUND -> R.string.live_call_ended_in_background
}

@StringRes
private fun LiveRoute?.label(): Int = when (this?.kind) {
    LiveRoute.Kind.SPEAKER -> R.string.live_call_output_speaker
    LiveRoute.Kind.EARPIECE -> R.string.live_call_output_earpiece
    LiveRoute.Kind.HEADSET -> R.string.live_call_output_headset
    null -> R.string.live_call_output_default
}
