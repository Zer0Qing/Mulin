package io.zer0.muse.ui.common.chat

import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.animation.MuseInkGlyph
import io.zer0.muse.ui.common.form.MuseSwitch
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.surface.MuseDialogWindowEffect
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors
import io.zer0.muse.ui.theme.labelLargeStrong
import io.zer0.muse.ui.theme.labelMediumStrong
import io.zer0.muse.ui.theme.largeCard
import kotlinx.coroutines.launch

internal enum class ConversationStatusKind(@StringRes val label: Int, val icon: ImageVector) {
    ACTION(R.string.chat_status_action, MuseIcons.bell),
    THINKING(R.string.chat_status_thinking, MuseIcons.sparkle),
    COLLABORATION(R.string.chat_status_collaboration, MuseIcons.users),
    BROWSER(R.string.chat_status_browser, MuseIcons.computer),
}

internal data class ConversationStatusEvent(
    val id: String,
    val kind: ConversationStatusKind,
    val detail: String,
    val actionLabel: String? = null,
    val action: (() -> Unit)? = null,
    val statusNote: String? = null,
    val dismissible: Boolean = false,
)

internal data class ConversationStatusPresentation(
    val visible: List<ConversationStatusEvent>,
    val open: () -> Unit,
    val hideEvent: (String) -> Unit,
    val hideCurrent: (() -> Unit)? = null,
    val detailsVisible: Boolean = false,
    val hiddenKinds: Set<String> = emptySet(),
    val toggleKind: (ConversationStatusKind, Boolean) -> Unit = { _, _ -> },
)

@Composable
internal fun rememberConversationStatus(
    conversationId: String,
    events: List<ConversationStatusEvent>,
    hiddenKinds: Set<String>,
    settings: SettingsRepository,
): ConversationStatusPresentation {
    val latestEventsState = androidx.compose.runtime.rememberUpdatedState(events)
    var hiddenIds by rememberSaveable(conversationId) { mutableStateOf(arrayListOf<String>()) }
    var showDetails by rememberSaveable(conversationId) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val hideId: (String) -> Unit = { id ->
        val latestEvents = latestEventsState.value
        val target = latestEvents.firstOrNull { it.id == id }
        if (target?.kind != ConversationStatusKind.ACTION) {
            hiddenIds = ArrayList(hiddenIds.filter { hidden -> latestEvents.any { it.id == hidden } } + id)
        }
    }
    val toggleKind: (ConversationStatusKind, Boolean) -> Unit = { kind, enabled ->
        scope.launch {
            settings.updateChatPreferences { current ->
                current.copy(
                    hiddenConversationStatusKinds = if (enabled) {
                        current.hiddenConversationStatusKinds - kind.name
                    } else {
                        current.hiddenConversationStatusKinds + kind.name
                    },
                )
            }
        }
    }
    val visible = events.filter {
        it.kind == ConversationStatusKind.ACTION || (it.id !in hiddenIds && it.kind.name !in hiddenKinds)
    }.sortedBy { it.kind.ordinal }
    if (showDetails) {
        ConversationStatusPage(
            visible = visible,
            hiddenKinds = hiddenKinds,
            onBack = { showDetails = false },
            onHide = hideId,
            onToggle = toggleKind,
        )
    }
    val top = visible.firstOrNull()
    return ConversationStatusPresentation(
        visible = visible,
        open = { showDetails = true },
        hideEvent = hideId,
        hideCurrent = top?.takeIf { it.dismissible }?.let { item -> { hideId(item.id) } },
        detailsVisible = showDetails,
        hiddenKinds = hiddenKinds,
        toggleKind = toggleKind,
    )
}

@Composable
internal fun ConversationStatusLine(presentation: ConversationStatusPresentation, modifier: Modifier = Modifier) {
    val event = presentation.visible.firstOrNull()
    val trigger = remember { FocusRequester() }
    val inputMode = LocalInputModeManager.current
    var triggerFocused by remember { mutableStateOf(false) }
    var restoreKeyboardFocus by remember { mutableStateOf(false) }
    LaunchedEffect(presentation.detailsVisible, event?.id, restoreKeyboardFocus) {
        if (!presentation.detailsVisible && restoreKeyboardFocus) {
            if (event != null) {
                withFrameNanos { }
                trigger.requestFocus()
            }
            restoreKeyboardFocus = false
        }
    }
    var lastEvent by androidx.compose.runtime.remember { mutableStateOf(event) }
    androidx.compose.runtime.SideEffect { if (event != null) lastEvent = event }
    AnimatedVisibility(
        visible = event != null,
        enter = MuseMotion.expandFadeEnter(),
        exit = MuseMotion.expandFadeExit(),
        modifier = modifier,
    ) {
        val shown = event ?: lastEvent ?: return@AnimatedVisibility
        val ink = MaterialTheme.colorScheme.onSurfaceVariant
        val dismissCurrent = presentation.hideCurrent.takeIf { event != null }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (event == null) Modifier.clearAndSetSemantics {} else Modifier)
                .padding(top = MuseSpacing.xs, bottom = MuseSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs, Alignment.CenterHorizontally),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .clip(MuseShapes.small)
                    .focusRequester(trigger)
                    .onFocusChanged { triggerFocused = it.isFocused }
                    .clickable(
                        role = Role.Button,
                        enabled = event != null,
                        onClickLabel = stringResource(R.string.chat_status_title),
                        onClick = {
                            restoreKeyboardFocus = triggerFocused && inputMode.inputMode == InputMode.Keyboard
                            presentation.open()
                        },
                    )
                    .padding(horizontal = MuseSpacing.xs, vertical = MuseSpacing.xxs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            ) {
                if (shown.kind == ConversationStatusKind.THINKING) {
                    MuseInkGlyph(Modifier.size(MuseIconSizes.iconTiny), color = ink, animate = !MuseMotion.isReducedMotion())
                } else {
                    Icon(shown.kind.icon, null, Modifier.size(MuseIconSizes.iconTiny), tint = ink)
                }
                Text(
                    text = shown.detail,
                    modifier = Modifier.weight(1f, fill = false).semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.labelSmall,
                    color = ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val remaining = presentation.visible.size - 1
                if (remaining > 0) {
                    Text(
                        text = pluralStringResource(R.plurals.chat_status_remaining, remaining, remaining),
                        style = MaterialTheme.typography.labelSmall,
                        color = ink,
                        maxLines = 1,
                    )
                }
            }
            if (shown.dismissible && dismissCurrent != null) {
                Box(
                    modifier = Modifier
                        .clip(MuseShapes.small)
                        .clickable(
                            role = Role.Button,
                            onClickLabel = stringResource(R.string.chat_status_hide),
                            onClick = dismissCurrent,
                        )
                        .padding(MuseSpacing.xs),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = MuseIcons.x,
                        contentDescription = stringResource(R.string.chat_status_hide),
                        tint = ink,
                        modifier = Modifier.size(MuseIconSizes.iconTiny),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConversationStatusPage(
    visible: List<ConversationStatusEvent>,
    hiddenKinds: Set<String>,
    onBack: () -> Unit,
    onHide: (String) -> Unit,
    onToggle: (ConversationStatusKind, Boolean) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Dialog(
        onDismissRequest = onBack,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        MuseDialogWindowEffect(forceFullScreen = true)
        MusePageScaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = colors.background,
            topBarHandlesInsets = false,
            topBar = { MuseTopBar(title = stringResource(R.string.chat_status_title), onBack = onBack) },
        ) { insets ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(insets)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.md),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                Text(
                    text = stringResource(R.string.chat_status_current),
                    style = MaterialTheme.typography.labelMediumStrong,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(start = MuseSpacing.xs),
                )
                if (visible.isEmpty()) {
                    MuseSurface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MuseShapes.largeCard,
                        color = colors.surface,
                        border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                    ) {
                        Text(
                            text = stringResource(R.string.chat_status_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = MuseSpacing.lg, vertical = MuseSpacing.lg),
                        )
                    }
                } else {
                    visible.forEach { event ->
                        key(event.id) {
                            val currentOnHide by androidx.compose.runtime.rememberUpdatedState(onHide)
                            val canHide = event.kind != ConversationStatusKind.ACTION
                            if (canHide) {
                                val state = rememberSwipeToDismissBoxState(
                                    confirmValueChange = { value ->
                                        if (value != SwipeToDismissBoxValue.Settled) currentOnHide(event.id)
                                        false
                                    },
                                )
                                SwipeToDismissBox(
                                    state = state,
                                    enableDismissFromStartToEnd = false,
                                    backgroundContent = {},
                                ) {
                                    ConversationStatusEventCard(
                                        event = event,
                                        onHide = { currentOnHide(event.id) },
                                        onRunAction = {
                                            onBack()
                                            event.action?.invoke()
                                        },
                                    )
                                }
                            } else {
                                ConversationStatusEventCard(
                                    event = event,
                                    onHide = {},
                                    onRunAction = {
                                        onBack()
                                        event.action?.invoke()
                                    },
                                )
                            }
                        }
                    }
                }

                Text(
                    text = stringResource(R.string.chat_status_visibility),
                    modifier = Modifier.padding(top = MuseSpacing.lg, start = MuseSpacing.xs),
                    style = MaterialTheme.typography.labelMediumStrong,
                    color = colors.onSurfaceVariant,
                )
                MuseSurface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MuseShapes.largeCard,
                    color = colors.surface,
                    border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        ConversationStatusKind.entries.filter { it != ConversationStatusKind.ACTION }.forEachIndexed { index, kind ->
                            if (index > 0) MuseDivider()
                            val label = stringResource(kind.label)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = MuseIconSizes.touchTarget)
                                    .padding(horizontal = MuseSpacing.lg, vertical = MuseSpacing.sm),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                            ) {
                                Icon(
                                    imageVector = kind.icon,
                                    contentDescription = null,
                                    tint = colors.onSurfaceVariant,
                                    modifier = Modifier.size(MuseIconSizes.iconMedium),
                                )
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = colors.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                MuseSwitch(
                                    checked = kind.name !in hiddenKinds,
                                    onCheckedChange = { enabled -> onToggle(kind, enabled) },
                                    contentDescription = label,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConversationStatusEventCard(event: ConversationStatusEvent, onHide: () -> Unit, onRunAction: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val hasAction = event.action != null && event.actionLabel != null
    MuseSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = MuseShapes.largeCard,
        color = colors.surface,
        border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MuseSpacing.lg, vertical = MuseSpacing.md),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
            ) {
                Icon(
                    imageVector = event.kind.icon,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier
                        .padding(top = MuseSpacing.xxs)
                        .size(MuseIconSizes.iconSmall),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    Text(
                        text = event.detail,
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    event.statusNote?.takeIf { it.isNotBlank() }?.let { note ->
                        Text(
                            text = note,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            MuseDivider(startIndent = MuseElevation.none)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = MuseIconSizes.touchTarget)
                    .padding(horizontal = MuseSpacing.md),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                if (hasAction) {
                    Box(
                        modifier = Modifier
                            .clip(MuseShapes.small)
                            .clickable(role = Role.Button, onClick = onRunAction)
                            .padding(horizontal = MuseSpacing.sm, vertical = MuseSpacing.smTight),
                    ) {
                        Text(
                            text = event.actionLabel,
                            style = MaterialTheme.typography.labelLargeStrong,
                            color = MaterialTheme.accentColors.accent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                } else {
                    Box(Modifier.weight(1f))
                }
                Box(
                    modifier = Modifier
                        .clip(MuseShapes.small)
                        .clickable(role = Role.Button, onClick = onHide)
                        .padding(horizontal = MuseSpacing.sm, vertical = MuseSpacing.smTight),
                ) {
                    Text(
                        text = stringResource(R.string.chat_status_hide),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
