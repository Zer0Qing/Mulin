package io.zer0.muse.ui.chat

import android.os.SystemClock
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.ui.common.chat.AssistantMessageSurface
import io.zer0.muse.ui.common.chat.LocalChatMessageCanvas
import io.zer0.muse.ui.common.chat.SelectableMessageBody
import io.zer0.muse.ui.common.chat.chatMessageBodyColors
import io.zer0.muse.ui.common.chat.withChatTextBackdrop
import io.zer0.muse.ui.markdown.CjkLatinSpacing
import io.zer0.muse.ui.markdown.MarkdownText
import io.zer0.muse.ui.markdown.hasInlineMarkdownSyntax
import io.zer0.muse.ui.theme.BubbleRole
import io.zer0.muse.ui.theme.LocalBubbleSurfaceColor
import io.zer0.muse.ui.theme.LocalIsDarkTheme
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import kotlinx.coroutines.delay

private class RevealObservation(var state: AssistantReplyRevealState)

@Composable
internal fun rememberAssistantReplyReveal(
    conversation: String?,
    enabled: Boolean,
    running: Boolean,
    latestReplyId: String?,
    streamedId: String? = null,
    canPublish: Boolean = true,
    cancelled: Boolean = false,
    turnKey: String? = null,
): AssistantReplyReveal? {
    val reducedMotion = MuseMotion.isReducedMotion()
    val observe = enabled && conversation != null
    val history = remember(conversation, observe) {
        RevealObservation(AssistantReplyRevealState(running, latestReplyId, turnKey = turnKey))
    }
    if (!observe) return null
    val next = history.state.update(
        nowMs = SystemClock.elapsedRealtime(),
        running = running,
        latestReplyId = latestReplyId,
        streamedId = streamedId,
        canPublish = canPublish,
        cancelled = cancelled,
        turnKey = turnKey,
        reducedMotion = reducedMotion,
    )
    SideEffect { history.state = next }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        history.state = AssistantReplyRevealState(running, latestReplyId, turnKey = turnKey)
    }
    return next.reveal
}

@Composable
internal fun rememberAssistantReplyParts(enabled: Boolean, text: String): List<String> = remember(enabled, text) {
    if (enabled) splitChatBubbleText(text).takeIf { it.size > 1 }.orEmpty() else emptyList()
}

@Composable
internal fun AssistantReplyBubbles(
    parts: List<String>,
    reveal: AssistantReplyReveal?,
    bubbleless: Boolean,
    fullWidth: Boolean,
    shape: Shape,
    surface: Color,
    color: Color,
    chatPreferences: ChatPreferences,
    role: BubbleRole,
    customSurface: Color?,
    border: BorderStroke?,
    padding: PaddingValues,
    style: TextStyle,
    canvas: Color? = LocalChatMessageCanvas.current,
    backgroundIsDark: Boolean = LocalIsDarkTheme.current,
    citationUrls: List<String> = emptyList(),
    selectionEnabled: Boolean = true,
    onOpenMenu: (() -> Unit)? = null,
    onReveal: () -> Unit = {},
    leading: @Composable () -> Unit = {},
    trailing: @Composable () -> Unit = {},
    onSaveMarkdownTable: ((io.zer0.muse.ui.markdown.MarkdownTableCsv) -> Unit)? = null,
) {
    val cadence = MuseMotion.duration((REVEAL_BUDGET_MS / (parts.size - 1).coerceAtLeast(1)).coerceAtMost(MAX_PAUSE_MS))
    val reducedMotion = MuseMotion.isReducedMotion()
    val start = reveal?.startedAtMs?.takeUnless { reducedMotion }
    var visible by remember(parts, start, cadence) {
        mutableIntStateOf(start?.let { visibleReplyParts(parts.size, cadence, SystemClock.elapsedRealtime() - it) } ?: parts.size)
    }
    val latestOnReveal by rememberUpdatedState(onReveal)
    LaunchedEffect(parts, start, cadence) {
        if (start == null) return@LaunchedEffect
        while (visible < parts.size) {
            val elapsed = SystemClock.elapsedRealtime() - start
            delay((visible.toLong() * cadence - elapsed).coerceAtLeast(1L))
            val next = visibleReplyParts(parts.size, cadence, SystemClock.elapsedRealtime() - start)
            if (next > visible) {
                visible = next
                latestOnReveal()
            }
        }
    }
    SelectableMessageBody(enabled = selectionEnabled, onOpenMenu = onOpenMenu) {
        Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
            repeat(visible) { index ->
                val part = parts[index].trimEnd()
                AssistantMessageSurface(
                    bubbleless = bubbleless,
                    shape = shape,
                    color = surface,
                    contentColor = color,
                    border = border,
                    modifier = if (fullWidth || bubbleless) Modifier.fillMaxWidth() else Modifier,
                ) {
                    Column(
                        modifier = if (bubbleless) Modifier else Modifier.padding(padding),
                        verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                    ) {
                        if (index == 0) leading()
                        val messageColors = chatMessageBodyColors(
                            chatPreferences,
                            role,
                            surface.takeUnless { bubbleless },
                            canvas = canvas,
                            backgroundIsDark = backgroundIsDark,
                        )
                        if (hasInlineMarkdownSyntax(part, citationUrls.isNotEmpty())) {
                            CompositionLocalProvider(
                                LocalBubbleSurfaceColor provides customSurface,
                                io.zer0.muse.ui.markdown.LocalMarkdownTableExport provides onSaveMarkdownTable,
                            ) {
                                MarkdownText(
                                    text = part,
                                    style = style,
                                    color = color,
                                    citationUrls = citationUrls,
                                    disableLinks = !selectionEnabled,
                                    messageColors = messageColors,
                                )
                            }
                        } else {
                            val paint = messageColors?.paint(color)
                            Text(
                                text = CjkLatinSpacing.format(part),
                                style = style.withChatTextBackdrop(paint),
                                color = paint?.foreground ?: color,
                            )
                        }
                        if (index == parts.lastIndex) trailing()
                    }
                }
            }
        }
    }
}

private const val MAX_PAUSE_MS = 420
private const val REVEAL_BUDGET_MS = 4_500
