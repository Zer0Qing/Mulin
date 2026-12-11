package io.zer0.muse.ui.common.chat

import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.zer0.muse.R
import io.zer0.muse.transformer.MoodSkinParser
import io.zer0.muse.ui.chat.copyChatText
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.animation.MuseInkGlyph
import io.zer0.muse.ui.markdown.MarkdownText
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.accentColors
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * 全应用统一的思考过程展示组件（单聊 / Agent / 群聊共用）。
 *
 * 三态演进：
 * 1. **思考进行中 · 默认收起**：标题栏展示呼吸动效 + 实时焦点 + 秒表，下方展示 3–4 行自动滚底的
 *    实时思考区间（左侧细竖线 + 顶部柔边淡出），直观呈现模型此刻在思考什么；
 * 2. **思考完毕 · 默认收起**：自动平滑收拢为简洁单行「已深度思考 · 用时 X 秒 ⌄」，不占用正文阅读空间；
 * 3. **点击展开**：平滑展开完整思考过程（支持选字复制与轻量 Markdown 排版）。
 */
@Composable
fun MuseThinkingPanel(
    reasoning: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    isThinkingActive: Boolean = false,
    reasoningStartedAtMs: Long? = null,
    reasoningDurationMs: Long? = null,
    processOpsCount: Int = 0,
    cacheKey: String? = null,
    hasBackgroundImage: Boolean = false,
) {
    var liveMs by remember(cacheKey, reasoningStartedAtMs) {
        mutableLongStateOf(reasoningStartedAtMs?.let { (SystemClock.elapsedRealtime() - it).coerceAtLeast(0L) } ?: 0L)
    }
    LaunchedEffect(isThinkingActive, cacheKey, reasoningStartedAtMs) {
        val origin = reasoningStartedAtMs ?: return@LaunchedEffect
        while (isThinkingActive) {
            liveMs = (SystemClock.elapsedRealtime() - origin).coerceAtLeast(0L)
            delay(1_000L - liveMs % 1_000L)
        }
    }

    // 思考中节流刷新焦点副标（>= 1.2s，含尾缘补刷），避免标题随每 token 频繁跳动且不漏末条焦点
    val latestReasoning by rememberUpdatedState(reasoning)
    var throttledFocus by remember(cacheKey) { mutableStateOf("") }
    LaunchedEffect(cacheKey, isThinkingActive) {
        if (!isThinkingActive) {
            throttledFocus = ""
            return@LaunchedEffect
        }
        var lastFocusUpdateMs = 0L
        snapshotFlow { latestReasoning }
            .distinctUntilChanged()
            .collect { raw ->
                val elapsed = SystemClock.elapsedRealtime() - lastFocusUpdateMs
                if (throttledFocus.isNotEmpty() && elapsed < FOCUS_THROTTLE_MS) {
                    delay(FOCUS_THROTTLE_MS - elapsed)
                }
                val next = ReasoningPreviewExtractor.extractCurrentFocus(latestReasoning)
                if (next.isNotBlank()) {
                    throttledFocus = next
                    lastFocusUpdateMs = SystemClock.elapsedRealtime()
                }
            }
    }

    val elapsedMs = if (isThinkingActive && reasoningStartedAtMs != null) liveMs else reasoningDurationMs
    val durationLabel = elapsedMs?.let {
        if (it < 1_000L) stringResource(R.string.chat_reasoning_under_second)
        else stringResource(R.string.chat_reasoning_elapsed, it / 1_000L)
    }
    val titleText = listOfNotNull(
        stringResource(if (isThinkingActive) R.string.chat_thinking_active else R.string.chat_thinking_done),
        durationLabel,
        throttledFocus.takeIf { isThinkingActive && it.isNotBlank() },
        if (processOpsCount > 0) pluralStringResource(R.plurals.chat_process_ops, processOpsCount, processOpsCount) else null,
    ).joinToString(" · ")

    val colors = MaterialTheme.colorScheme
    val accentBarColor = if (isThinkingActive) MaterialTheme.accentColors.accent else colors.outline

    Surface(
        color = androidx.compose.ui.graphics.Color.Transparent,
        shape = MuseShapes.large,
        tonalElevation = MuseElevation.none,
        modifier = modifier,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            ReplyDisclosureHeader(
                title = titleText,
                leadingIcon = { iconModifier, tint ->
                    MuseInkGlyph(modifier = iconModifier, color = tint, animate = isThinkingActive)
                },
                expanded = expanded,
                actionLabel = stringResource(if (expanded) R.string.chat_reasoning_collapse_cd else R.string.chat_reasoning_expand_cd),
                onToggle = onToggle,
            )

            // ── 思考中默认折叠态：3–4 行实时滚动思考区间（展示模型此刻在想什么）──
            AnimatedVisibility(
                visible = isThinkingActive && !expanded && reasoning.isNotBlank(),
                enter = MuseMotion.expandFadeEnter(),
                exit = MuseMotion.expandFadeExit(),
            ) {
                val previewText = remember(reasoning) {
                    ReasoningPreviewExtractor.extractLivePreviewWindow(reasoning)
                }
                val previewScroll = rememberScrollState()
                LaunchedEffect(previewText) {
                    previewScroll.scrollTo(previewScroll.maxValue)
                }
                val barGap = MuseSpacing.sm
                val barWidth = MuseSpacing.xxs
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onToggle)
                        .padding(
                            start = MusePaddings.inputPadding,
                            end = MusePaddings.inputPadding,
                            bottom = MusePaddings.contentGap,
                        ),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = LIVE_PREVIEW_MAX_HEIGHT)
                            .drawBehind {
                                val w = barWidth.toPx()
                                val r = w / 2f
                                drawRoundRect(
                                    color = accentBarColor,
                                    topLeft = Offset.Zero,
                                    size = Size(w, size.height),
                                    cornerRadius = CornerRadius(r, r),
                                )
                            }
                            .padding(start = barWidth + barGap),
                    ) {
                        val topFadePx = with(androidx.compose.ui.platform.LocalDensity.current) { MuseSpacing.lg.toPx() }
                        Text(
                            text = previewText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = MuseAlpha.titleMuted),
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(
                                    if (previewScroll.value > 0) {
                                        Modifier
                                            .graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
                                            .drawWithContent {
                                                drawContent()
                                                drawRect(
                                                    brush = Brush.verticalGradient(
                                                        colors = listOf(Color.Transparent, Color.Black),
                                                        endY = topFadePx,
                                                    ),
                                                    size = Size(size.width, topFadePx),
                                                    blendMode = androidx.compose.ui.graphics.BlendMode.DstIn,
                                                )
                                            }
                                    } else {
                                        Modifier
                                    },
                                )
                                .verticalScroll(previewScroll),
                        )
                    }
                }
            }

            // ── 点击展开态：完整思考过程（可自由选字复制 + 轻量 Markdown 渲染）──
            AnimatedVisibility(
                visible = expanded && reasoning.isNotBlank(),
                enter = MuseMotion.expandFadeEnter(),
                exit = MuseMotion.expandFadeExit(),
            ) {
                val barGap = MuseSpacing.sm
                val barWidth = MuseSpacing.xxs
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = MusePaddings.inputPadding,
                            end = MusePaddings.inputPadding,
                            bottom = MusePaddings.inputPadding,
                        )
                        .drawBehind {
                            val w = barWidth.toPx()
                            val r = w / 2f
                            drawRoundRect(
                                color = accentBarColor,
                                topLeft = Offset.Zero,
                                size = Size(w, size.height),
                                cornerRadius = CornerRadius(r, r),
                            )
                        }
                        .padding(start = barWidth + barGap),
                ) {
                    SelectableMessageBody(modifier = Modifier.fillMaxWidth()) {
                        MarkdownText(
                            text = reasoning,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            isStreaming = isThinkingActive,
                            disableLinks = true,
                            cardId = cacheKey?.let { "$it:reasoning" },
                        )
                    }
                    if (!isThinkingActive) {
                        val copyable = remember(reasoning) { MoodSkinParser.cleanForExport(reasoning) }
                        if (copyable.isNotBlank()) {
                            val context = LocalContext.current
                            val scope = rememberCoroutineScope()
                            MuseTextAction(
                                text = stringResource(R.string.message_quick_copy_reasoning),
                                onClick = { scope.launch { copyChatText(context, copyable) } },
                            )
                        }
                    }
                }
            }
        }
    }
}

private const val FOCUS_THROTTLE_MS = 1_200L
private val LIVE_PREVIEW_MAX_HEIGHT = 76.dp
