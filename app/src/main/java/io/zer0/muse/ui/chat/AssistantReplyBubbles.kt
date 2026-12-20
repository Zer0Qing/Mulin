package io.zer0.muse.ui.chat

import android.os.SystemClock
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.runtime.mutableStateOf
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
    hasStreamingBody: Boolean = false,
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
        hasStreamingBody = hasStreamingBody,
    )
    SideEffect { history.state = next }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        history.state = AssistantReplyRevealState(running, latestReplyId, turnKey = turnKey)
    }
    return next.reveal
}

@Composable
internal fun rememberAssistantReplyParts(
    enabled: Boolean,
    text: String,
    streaming: Boolean = false,
    messageKey: String? = null,
): List<String> {
    if (!enabled) return emptyList()
    val prefix = remember(messageKey) { StreamingReplyParts() }
    val parts = remember(prefix, text, streaming) {
        if (streaming) prefix.project(text) else splitChatBubbleText(text)
    }
    if (streaming) SideEffect { prefix.commit(text, parts) }
    return if (streaming || parts.size > 1) parts else emptyList()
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
    streaming: Boolean = false,
    cardId: String? = null,
    onHtmlPreview: (String) -> Unit = {},
    onCardAction: ((io.zer0.muse.ui.markdown.CardAction) -> Unit)? = null,
    onOpenMenu: (() -> Unit)? = null,
    onReveal: () -> Unit = {},
    leading: @Composable () -> Unit = {},
    trailing: @Composable () -> Unit = {},
    onSaveMarkdownTable: ((io.zer0.muse.ui.markdown.MarkdownTableCsv) -> Unit)? = null,
) {
    // H05 实验：默认关闭时保持原有分条节奏；开启后连续短句合并成组，总预算更短。
    val groups = remember(parts) { if (ReplyReadingPacing.ENABLED) replyRevealGroups(parts) else emptyList() }
    val cadence = if (groups.isNotEmpty()) {
        MuseMotion.duration((ReplyReadingPacing.TOTAL_BUDGET_MS / groups.size).coerceAtMost(ReplyReadingPacing.MAX_PAUSE_MS))
    } else {
        MuseMotion.duration((REVEAL_BUDGET_MS / (parts.size - 1).coerceAtLeast(1)).coerceAtMost(MAX_PAUSE_MS))
    }
    val reducedMotion = MuseMotion.isReducedMotion()
    // 插话（新一轮开始）或离开页面时旧动画立即收束，不再逐条追着显示。
    val start = reveal?.startedAtMs?.takeUnless { reducedMotion }
    var revealAll by remember(parts) { mutableStateOf(false) }
    var visible by remember(parts, start, cadence) {
        val elapsed = SystemClock.elapsedRealtime() - (start ?: 0L)
        mutableIntStateOf(
            when {
                start == null -> parts.size
                groups.isNotEmpty() -> visibleReplyPartsInGroups(groups, cadence, elapsed)
                else -> visibleReplyParts(parts.size, cadence, elapsed)
            },
        )
    }
    val latestOnReveal by rememberUpdatedState(onReveal)
    LaunchedEffect(parts, start, cadence, revealAll) {
        if (start == null) return@LaunchedEffect
        if (revealAll) {
            if (visible < parts.size) visible = parts.size
            return@LaunchedEffect
        }
        while (visible < parts.size) {
            val elapsed = SystemClock.elapsedRealtime() - start
            val next = if (groups.isNotEmpty()) {
                delay(cadence.coerceAtLeast(1).toLong())
                visibleReplyPartsInGroups(groups, cadence, SystemClock.elapsedRealtime() - start)
            } else {
                delay((visible.toLong() * cadence - elapsed).coerceAtLeast(1L))
                visibleReplyParts(parts.size, cadence, SystemClock.elapsedRealtime() - start)
            }
            if (next > visible) {
                visible = next
                latestOnReveal()
            }
        }
    }
    SelectableMessageBody(enabled = selectionEnabled, onOpenMenu = onOpenMenu) {
        Column(
            modifier = if (ReplyReadingPacing.ENABLED && visible < parts.size) {
                // 立刻展开：点一下气泡就显示已经到达的全部文字，不等剩下几句。
                Modifier.clickable(onClick = { revealAll = true })
            } else {
                Modifier
            },
            verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
        ) {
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
                        if (streaming || hasInlineMarkdownSyntax(part, citationUrls.isNotEmpty()) ||
                            part.contains('\n') || part.startsWith('#')
                        ) {
                            CompositionLocalProvider(
                                LocalBubbleSurfaceColor provides customSurface,
                                io.zer0.muse.ui.markdown.LocalMarkdownTableExport provides onSaveMarkdownTable,
                            ) {
                                if (cardId != null) {
                                    StickerAwareMarkdownBody(
                                        text = part,
                                        stickerSeed = cardId.hashCode().toLong(),
                                        style = style,
                                        color = color,
                                        citationUrls = citationUrls,
                                        isStreaming = streaming && index == parts.lastIndex,
                                        disableLinks = !selectionEnabled,
                                        onHtmlPreview = onHtmlPreview,
                                        onCardAction = onCardAction,
                                        cardId = cardId,
                                        messageColors = messageColors,
                                    )
                                } else {
                                    MarkdownText(
                                        text = part,
                                        isStreaming = streaming && index == parts.lastIndex,
                                        style = style,
                                        color = color,
                                        citationUrls = citationUrls,
                                        disableLinks = !selectionEnabled,
                                        messageColors = messageColors,
                                    )
                                }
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

/** H05 实验：气泡节奏服从阅读。默认关闭，不改变现有分条显示。 */
internal object ReplyReadingPacing {
    const val ENABLED: Boolean = false

    /** 不超过这个字数的短句才跟随前一句一起出现。 */
    const val SHORT_PART_CHARS: Int = 12

    /** 整条回复的展开总预算，避免已经到达的文字被拖成十几秒。 */
    const val TOTAL_BUDGET_MS: Int = 2_400
    const val MAX_PAUSE_MS: Int = 320
}

/** 连续短句并入同一组；含数字、金额、网址或代码符号的长句始终单独成组，不被拆开。 */
internal fun replyRevealGroups(parts: List<String>): List<Int> {
    val groups = mutableListOf<Int>()
    var previousShort = false
    for (part in parts) {
        val text = part.trim()
        val short = text.length <= ReplyReadingPacing.SHORT_PART_CHARS && text.none { it.isDigit() || it in "`$:/\\" }
        if (short && previousShort && groups.isNotEmpty()) {
            groups[groups.lastIndex] = groups.last() + 1
        } else {
            groups += 1
        }
        previousShort = short
    }
    return groups
}

/** 按组换算已经显示的句数；读屏一次拿到的是整组，不会读到半句。 */
internal fun visibleReplyPartsInGroups(groups: List<Int>, cadenceMs: Int, elapsedMs: Long): Int {
    if (groups.isEmpty()) return 0
    val shown = visibleReplyParts(groups.size, cadenceMs, elapsedMs)
    return groups.take(shown).sum()
}
