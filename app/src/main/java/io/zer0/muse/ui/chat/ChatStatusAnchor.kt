package io.zer0.muse.ui.chat

import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.ui.common.animation.MuseInkGlyph
import io.zer0.muse.ui.common.chat.ConversationStatusEvent
import io.zer0.muse.ui.common.chat.ConversationStatusKind
import io.zer0.muse.ui.common.chat.ConversationStatusPresentation
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing

private data class StatusLabel(val kind: ConversationStatusKind, val text: String)

@Composable
internal fun ChatStatusAnchor(
    sessionId: String?,
    switching: Boolean,
    presentation: ConversationStatusPresentation,
    onJumpToBottom: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val style = MaterialTheme.typography.labelSmall
    val line = maxOf(MuseIconSizes.iconTiny, with(LocalDensity.current) { style.lineHeight.toDp() })
    // Match the original text origin. Only typography determines the available slots.
    val first = MuseSpacing.xs + MuseSpacing.xxs
    val height = maxOf(MuseIconSizes.touchTarget + first, first + line + MuseSpacing.xxs)
    val capacity = ((height - first) / line).toInt().coerceAtLeast(1)
    Box(modifier.fillMaxWidth().height(height).clipToBounds()) {
        if (switching) return@Box
        key(sessionId) {
            StatusLines(
                presentation,
                first,
                line,
                capacity,
                Modifier.align(Alignment.TopCenter).fillMaxWidth(),
            )
            if (onJumpToBottom != null) {
                Box(
                    modifier = Modifier.align(Alignment.CenterEnd)
                        .padding(end = MusePaddings.screen)
                        .size(MuseIconSizes.touchTarget)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surface)
                        .clickable(role = Role.Button, onClick = onJumpToBottom),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        MuseIcons.arrowDown,
                        contentDescription = stringResource(R.string.chat_scroll_to_bottom_cd),
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(MuseIconSizes.iconSmall),
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusLines(
    presentation: ConversationStatusPresentation,
    first: Dp,
    line: Dp,
    capacity: Int,
    modifier: Modifier,
) {
    val events = presentation.visible.distinctBy { it.id }
    val labels = events.sortedBy { it.kind.ordinal }.distinctBy { it.kind }
        .map { StatusLabel(it.kind, it.detail) }
    val visible = labels.take(capacity)
    val more = events.size - visible.size
    val extra = if (more > 0) pluralStringResource(R.plurals.chat_status_remaining, more, more) else null
    val trigger = remember { FocusRequester() }
    val inputMode = LocalInputModeManager.current
    var focused by remember { mutableStateOf(false) }
    var restore by remember { mutableStateOf(false) }
    LaunchedEffect(presentation.detailsVisible, visible.isNotEmpty(), restore) {
        if (restore && !presentation.detailsVisible) {
            if (visible.isNotEmpty()) {
                withFrameNanos { }
                trigger.requestFocus()
            }
            restore = false
        }
    }
    val action = if (visible.isEmpty()) Modifier.clearAndSetSemantics {} else {
        val browser = events.singleOrNull()?.takeIf { it.kind == ConversationStatusKind.BROWSER }
        Modifier.focusRequester(trigger).onFocusChanged { focused = it.isFocused }
            .clickable(
                role = Role.Button,
                onClickLabel = browser?.actionLabel ?: stringResource(R.string.chat_status_title),
            ) {
                restore = focused && inputMode.inputMode == InputMode.Keyboard && browser == null
                (browser?.action ?: presentation.open).invoke()
            }
            .semantics { liveRegion = LiveRegionMode.Polite }
    }
    val reducedMotion = MuseMotion.isReducedMotion()
    Box(modifier.height(first + line * visible.size.coerceAtLeast(1)).then(action), contentAlignment = Alignment.TopCenter) {
        repeat(capacity) { index ->
            val label = visible.getOrNull(index)
            val remaining = extra.takeIf { index == visible.lastIndex }
            val row = Modifier.offset(y = first + line * index).height(line)
            if (reducedMotion) {
                if (label != null) {
                    Box(row.statusBackdrop(), contentAlignment = Alignment.Center) {
                        StatusText(label, remaining, Modifier)
                    }
                }
            } else {
                // Retain only paint during exit. Drop a vacated slot if its text moved up.
                var lastKind by remember { mutableStateOf(label?.kind) }
                SideEffect { if (label != null) lastKind = label.kind }
                val transition = remember(label?.kind ?: lastKind) { MutableTransitionState(false) }
                transition.targetState = label != null
                // Keep the surface opaque while the label fades over scrolling content.
                val backing = if (transition.currentState || transition.targetState) row.statusBackdrop() else row
                Box(backing, contentAlignment = Alignment.Center) {
                    androidx.compose.animation.AnimatedVisibility(
                        visibleState = transition,
                        enter = MuseMotion.fadeEnter(),
                        exit = MuseMotion.fadeExit(),
                        modifier = if (label == null) Modifier.clearAndSetSemantics {} else Modifier,
                    ) {
                        var last by remember { mutableStateOf(label) }
                        SideEffect { if (label != null) last = label }
                        val shown = label ?: last?.takeUnless { it in visible }
                        if (shown != null) StatusText(shown, remaining, Modifier)
                    }
                }
            }
        }
    }
}

@Composable
private fun Modifier.statusBackdrop(): Modifier = fillMaxWidth().background(MaterialTheme.colorScheme.surface)

@Composable
private fun StatusText(label: StatusLabel, extra: String?, modifier: Modifier) {
    val ink = MaterialTheme.colorScheme.onSurfaceVariant
    val style = MaterialTheme.typography.labelSmall
    Row(
        modifier = modifier.padding(horizontal = MusePaddings.screen + MuseIconSizes.touchTarget),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
    ) {
        if (label.kind == ConversationStatusKind.THINKING) {
            MuseInkGlyph(Modifier.size(MuseIconSizes.iconTiny), color = ink)
        }
        Text(
            text = label.text,
            modifier = Modifier.weight(1f, fill = false),
            color = ink,
            style = style,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (extra != null) {
            Text(
                text = extra,
                modifier = Modifier.weight(1f, fill = false),
                color = ink,
                style = style,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun chatBrowserStatus(manager: io.zer0.muse.tools.BrowserManager): ConversationStatusEvent? {
    val active by manager.isActive.collectAsStateWithLifecycle()
    val loading by manager.isLoading.collectAsStateWithLifecycle()
    val url by manager.currentUrl.collectAsStateWithLifecycle()
    val title by manager.currentTitle.collectAsStateWithLifecycle()
    var viewing by remember(manager) { mutableStateOf(false) }
    if (viewing) BrowserViewerDialog(manager) { viewing = false }
    val label = when (browserDisplayState(active, loading, url)) {
        BrowserDisplayState.NOT_STARTED -> return null
        BrowserDisplayState.BLANK_PAGE -> stringResource(R.string.browser_status_blank)
        BrowserDisplayState.LOADING -> stringResource(R.string.browser_status_loading)
        BrowserDisplayState.READY -> browserPageLabel(title, url).ifBlank { stringResource(R.string.browser_status_ready) }
    }
    return ConversationStatusEvent(
        id = "browser:" + System.identityHashCode(manager),
        kind = ConversationStatusKind.BROWSER,
        detail = stringResource(R.string.chat_status_browser),
        actionLabel = stringResource(R.string.markdown_open_link_confirm_open),
        action = { viewing = true },
        statusNote = label,
    )
}
