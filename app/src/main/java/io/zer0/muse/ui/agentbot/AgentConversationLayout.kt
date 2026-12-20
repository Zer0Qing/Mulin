package io.zer0.muse.ui.agentbot

import android.content.res.Configuration
import android.os.Build
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationSource
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.onConsumedWindowInsetsChanged
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainHeight
import io.zer0.muse.ui.common.findActivity
import io.zer0.muse.ui.common.surface.museBottomBarInsets
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import kotlin.math.roundToInt

internal val LocalAgentCompactConversation = compositionLocalOf { false }
internal val LocalAgentCompactHeader = compositionLocalOf { false }
internal val LocalAgentHeaderProgress = compositionLocalOf { 0f }
internal val LocalAgentNarrowLandscape = compositionLocalOf { false }
internal val LocalAgentNarrowKeyboardDock = compositionLocalOf<MutableIntState?> { null }

private const val TRANSCRIPT_WIDTH_FRACTION = 0.4f
private val LocalAgentTranscriptWidthFraction = compositionLocalOf { TRANSCRIPT_WIDTH_FRACTION }
private val LocalAgentTranscriptTopInset = compositionLocalOf { Dp.Hairline }
private val compactDockWidth = MuseIconSizes.touchTarget * 8

@Composable
internal fun AgentConversationKeyboardWindow(composerFocused: Boolean) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val window = LocalView.current.context.findActivity()?.window
    DisposableEffect(window, landscape, composerFocused) {
        if (window == null || !landscape || !composerFocused || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            onDispose { }
        } else {
            @Suppress("DEPRECATION")
            val previous = window.attributes.softInputMode
            val mode = (previous and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST.inv()) or
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            // The conversation already lays out against IME insets. Prevent a second window adjustment around the focused editor.
            window.setSoftInputMode(mode)
            onDispose {
                if (window.attributes.softInputMode == mode) window.setSoftInputMode(previous)
            }
        }
    }
}

/**
 * Keep the full travel when a drag reverses halfway and the new source is only a partial inset.
 * A change between two fully open IME heights (e.g. suggestion strip) keeps the compact endpoint.
 */
internal class AgentHeaderImeTravel {
    private var openHeight = 0

    fun fraction(current: Int, source: Int, target: Int, reducedMotion: Boolean): Float {
        if (current == 0 && target == 0) openHeight = 0
        if (reducedMotion) return if (target > 0) 1f else 0f
        if (current == 0) return 0f
        if (current == target) openHeight = current
        if (current == target || source == openHeight && source > 0 && target > 0 && current >= minOf(source, target)) return 1f
        openHeight = maxOf(openHeight, current, source, target)
        return current.toFloat() / openHeight
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AgentConversationViewport(modifier: Modifier, content: @Composable BoxScope.() -> Unit) {
    val consumed = remember { mutableStateOf(WindowInsets(0, 0, 0, 0)) }
    val safeDrawing = WindowInsets.safeDrawing
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val ime = WindowInsets.ime
    val source = WindowInsets.imeAnimationSource
    val target = WindowInsets.imeAnimationTarget
    val travel = remember(density, landscape, ime) { AgentHeaderImeTravel() }
    val reducedMotion = MuseMotion.isReducedMotion()
    BoxWithConstraints(
        modifier = modifier.fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .onConsumedWindowInsetsChanged { consumed.value = it },
    ) {
        val remaining = safeDrawing.exclude(consumed.value)
        val imeBottom = ime.getBottom(density)
        val keyboardVisible = imeBottom > 0
        val headerProgress = travel.fraction(imeBottom, source.getBottom(density), target.getBottom(density), reducedMotion)
        val availableHeight = with(density) {
            constraints.maxHeight - remaining.getTop(this) - remaining.getBottom(this)
        }
        val compact = landscape && keyboardVisible &&
            availableHeight < with(density) { (MuseIconSizes.touchTarget * 4).roundToPx() }
        val safeWidth = with(density) {
            (
                constraints.maxWidth - remaining.getLeft(this, direction) -
                    remaining.getRight(this, direction)
                ).coerceAtLeast(1)
        }
        val narrow = landscape && safeWidth < with(density) { (compactDockWidth + MuseIconSizes.touchTarget * 2).roundToPx() }
        val narrowComposerHeight = remember { mutableIntStateOf(0) }
        val transcriptWidth = if (compact) {
            with(density) {
                val dockWidth = compactDockWidth.roundToPx()
                if (narrow) {
                    val actionsWidth = (MuseIconSizes.touchTarget * 3 + MusePaddings.tightGap * 2).roundToPx()
                    ((safeWidth - actionsWidth).toFloat() / safeWidth).coerceIn(0f, 0.5f)
                } else {
                    ((safeWidth - dockWidth).toFloat() / safeWidth).coerceIn(0.2f, TRANSCRIPT_WIDTH_FRACTION)
                }
            }
        } else {
            TRANSCRIPT_WIDTH_FRACTION
        }
        val insets = if (compact) safeDrawing else WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)
        val transcriptTopInset = with(density) {
            if (compact) Dp.Hairline else remaining.getTop(this).toDp()
        }
        val compactHeader = !landscape && keyboardVisible && with(density) {
            safeWidth < compactDockWidth.roundToPx() || availableHeight < (MuseIconSizes.touchTarget * 6).roundToPx()
        }
        CompositionLocalProvider(
            LocalAgentCompactConversation provides compact,
            LocalAgentCompactHeader provides compactHeader,
            LocalAgentHeaderProgress provides headerProgress,
            LocalAgentTranscriptWidthFraction provides transcriptWidth,
            LocalAgentTranscriptTopInset provides transcriptTopInset,
            LocalAgentNarrowLandscape provides narrow,
            LocalAgentNarrowKeyboardDock provides narrowComposerHeight.takeIf { compact && narrow },
        ) {
            Box(Modifier.fillMaxSize().windowInsetsPadding(insets), content = content)
        }
    }
}

@Composable
internal fun BoxScope.agentConversationWelcomeBounds(top: Dp, follow: AgentTranscriptFollow): Modifier {
    if (LocalAgentCompactConversation.current) {
        return Modifier.align(Alignment.CenterStart).fillMaxWidth(LocalAgentTranscriptWidthFraction.current).padding(top = top)
    }
    val density = LocalDensity.current
    return Modifier.align(Alignment.Center).museBottomBarInsets()
        .padding(AgentConversationPadding(top = top, bottom = { with(density) { follow.footerHeight.toDp() } }))
}

@Composable
internal fun agentConversationTranscriptBounds(follow: AgentTranscriptFollow): Modifier {
    val compact = LocalAgentCompactConversation.current
    val stackPlan = LocalUi106BotPlanNavigation.current?.hasInlinePlanDock == true
    val width = if (compact && !stackPlan) LocalAgentTranscriptWidthFraction.current else 1f
    val density = LocalDensity.current
    val narrowDock = LocalAgentNarrowKeyboardDock.current
    // Read the animated footer size in measurement so the conversation does not recompose on each frame.
    val clearance = if (stackPlan) {
        { with(density) { follow.footerHeight.toDp() } }
    } else {
        { with(density) { (narrowDock?.intValue ?: 0).toDp() } }
    }
    return Modifier.fillMaxWidth(width).fillMaxHeight()
        .museBottomBarInsets()
        .padding(AgentConversationPadding(top = LocalAgentTranscriptTopInset.current, bottom = clearance))
        .clipToBounds()
}

@Composable
private fun agentConversationReadingTop(top: Dp): Dp = maxOf(top, LocalAgentTranscriptTopInset.current)

@Composable
internal fun agentConversationTranscriptPadding(top: Dp, margin: Dp, follow: AgentTranscriptFollow): PaddingValues {
    val density = LocalDensity.current
    // Only the system inset clips the list. The first row clears the islands, then scrolls behind them.
    val header = agentConversationReadingTop(top) - LocalAgentTranscriptTopInset.current
    val compact = LocalAgentCompactConversation.current
    val horizontal = if (LocalAgentNarrowKeyboardDock.current == null) margin else MusePaddings.tightGap
    val gap = if (compact) MusePaddings.tightGap else MusePaddings.contentGap
    val stackPlan = LocalUi106BotPlanNavigation.current?.hasInlinePlanDock == true
    return AgentConversationPadding(
        start = horizontal,
        top = header + gap,
        end = { with(density) { maxOf(horizontal, follow.jumpEndInset.toDp()) } },
        bottom = {
            with(density) {
                val footer = if (compact || stackPlan) 0 else follow.footerHeight
                (footer + follow.jumpHeight).toDp() + gap
            }
        },
    )
}

private class AgentConversationPadding(
    private val start: Dp = Dp.Hairline,
    private val top: Dp,
    private val end: () -> Dp = { Dp.Hairline },
    private val bottom: () -> Dp,
) : PaddingValues {
    override fun calculateTopPadding(): Dp = top
    override fun calculateBottomPadding(): Dp = bottom()
    override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp = if (layoutDirection == LayoutDirection.Ltr) {
        start
    } else {
        end()
    }

    override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp = if (layoutDirection == LayoutDirection.Ltr) {
        end()
    } else {
        start
    }
}

@Composable
internal fun BoxScope.AgentConversationBottomOverlay(
    top: Dp,
    follow: AgentTranscriptFollow,
    jump: @Composable () -> Unit,
    suggestions: @Composable () -> Unit,
    task: @Composable () -> Unit,
    pendingAction: @Composable () -> Unit,
    hasDraftPhotos: Boolean = false,
    composer: @Composable () -> Unit,
) {
    val compact = LocalAgentCompactConversation.current
    val compactHeader = LocalAgentCompactHeader.current
    val transcriptWidth = LocalAgentTranscriptWidthFraction.current
    val narrowComposer = LocalAgentNarrowKeyboardDock.current
    val readingTop = agentConversationReadingTop(top)
    val planNavigation = LocalUi106BotPlanNavigation.current
    // The editor stays in the same composition as the dock moves during an IME or width change.
    Layout(
        modifier = Modifier.matchParentSize().museBottomBarInsets(),
        content = {
            AgentConversationFooterLayout(
                modifier = Modifier.fillMaxWidth()
                    .testTag("bot_conversation_footer")
                    .onSizeChanged { follow.onFooterSizeChanged(it.height) },
                suggestions = suggestions,
                task = task,
                pendingAction = pendingAction,
                hasDraftPhotos = hasDraftPhotos,
                composer = composer,
            )
            Box { jump() }
        },
    ) { children, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val topPx = readingTop.roundToPx().coerceIn(0, height)
        val stackedPlan = planNavigation?.hasInlinePlanDock == true
        val transcriptWidthPx = if (compact && !stackedPlan) (width * transcriptWidth).roundToInt() else width
        val sideBySide = compact && narrowComposer == null && !stackedPlan
        val footerWidth = if (sideBySide) width - transcriptWidthPx else width
        val footer = children[0].measure(Constraints(maxWidth = footerWidth, maxHeight = height - topPx))
        // In the narrow dock, the controls above the editor are beside the transcript.
        val clearance = when {
            !compact -> footer.height
            sideBySide -> 0
            stackedPlan -> footer.height
            else -> narrowComposer?.intValue?.coerceAtMost(footer.height) ?: 0
        }
        val gap = MusePaddings.contentGap.roundToPx()
        val end = MusePaddings.screen.roundToPx()
        val touch = MuseIconSizes.touchTarget.roundToPx()
        val footerTop = height - footer.height
        // The empty space over the side dock can hold the jump without shortening the reading column.
        val jumpOverDock = sideBySide && footerTop - topPx >= touch + gap && footerWidth >= touch + end
        val jumpBottom = if (jumpOverDock) footerTop else height - clearance
        val columnEnd = if (jumpOverDock) width else transcriptWidthPx
        val columnWidth = if (jumpOverDock) footerWidth else transcriptWidthPx
        val availableAboveDock = jumpBottom - topPx - gap
        // In a short portrait viewport the message and jump can share one row.
        val jumpBesideMessages = compactHeader && availableAboveDock in touch until 2 * touch &&
            columnWidth >= 3 * touch + end
        val minReadingHeight = if (jumpOverDock || jumpBesideMessages) 0 else touch
        val maxJumpWidth = if (jumpBesideMessages) touch + end else columnWidth - end
        val jumpWidth = maxJumpWidth.coerceAtLeast(0)
        val jumpHeight = (jumpBottom - topPx - gap - minReadingHeight).coerceAtLeast(0)
        val button = children[1].measure(Constraints(maxWidth = jumpWidth, maxHeight = jumpHeight))
        val placeJump = button.width >= touch && button.height >= touch
        val jumpSpace = if (placeJump) button.height + gap else 0
        val jumpEnd = if (jumpBesideMessages && placeJump) button.width + end + gap else 0
        follow.onJumpSizeChanged(
            height = if (jumpOverDock || jumpBesideMessages) 0 else jumpSpace,
            endInset = jumpEnd,
        )
        layout(width, height) {
            footer.placeRelative(width - footer.width, footerTop)
            if (placeJump) button.placeRelative(columnEnd - end - button.width, jumpBottom - jumpSpace)
        }
    }
}

@Composable
internal fun AgentConversationTopOverlay(
    onHeightChanged: (Int) -> Unit,
    content: @Composable () -> Unit,
) {
    val topInsets = if (LocalAgentCompactConversation.current) {
        Modifier
    } else {
        Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)).padding(top = MuseSpacing.xs)
    }
    Column(Modifier.fillMaxWidth().onSizeChanged { onHeightChanged(it.height) }.then(topInsets)) {
        content()
    }
}

@Composable
internal fun AgentConversationHeader(
    host: AgentHeaderHost?,
    museClassic: Boolean,
    header: @Composable () -> Unit,
    profileOpen: Boolean = false,
    status: @Composable () -> Unit,
) {
    val compact = LocalAgentCompactConversation.current
    if (host == null) {
        if (!compact) header()
        status()
        return
    }
    // The pager renders this slot outside the viewport. Forward only the fraction to its identity.
    val progress = LocalAgentHeaderProgress.current
    val latestHeader = rememberUpdatedState<@Composable () -> Unit> {
        Column(if (profileOpen) Modifier.semantics { hideFromAccessibility() } else Modifier) {
            CompositionLocalProvider(LocalAgentHeaderProgress provides progress, content = header)
            status()
        }
    }
    DisposableEffect(host, compact, museClassic) {
        // Compact Muse classic keeps the pager navigation anchored above the conversation.
        host.content = when {
            !compact -> ({ latestHeader.value() })
            museClassic -> null
            else -> ({})
        }
        onDispose { host.content = null }
    }
    if (!compact || museClassic) {
        // Reserve the measured hosted height, including the status whenever it is hosted.
        Spacer(Modifier.height(host.height))
    }
    if (compact) status()
}

@Composable
internal fun AgentConversationExpandedChrome(content: @Composable () -> Unit) {
    val state = rememberSaveableStateHolder()
    if (!LocalAgentCompactConversation.current) state.SaveableStateProvider("chrome", content)
}

@Composable
internal fun AgentConversationFooterLayout(
    modifier: Modifier,
    suggestions: @Composable () -> Unit,
    task: @Composable () -> Unit,
    pendingAction: @Composable () -> Unit,
    hasDraftPhotos: Boolean = false,
    composer: @Composable () -> Unit,
) {
    val compact = LocalAgentCompactConversation.current
    val narrowComposerHeight = LocalAgentNarrowKeyboardDock.current
    val transcriptWidth = LocalAgentTranscriptWidthFraction.current
    val planNavigation = LocalUi106BotPlanNavigation.current
    Layout(
        modifier = modifier,
        content = {
            Box { if (!compact) suggestions() }
            Box(content = { task() })
            Box(content = { pendingAction() })
            Box(
                modifier = if (narrowComposerHeight == null) {
                    Modifier
                } else {
                    Modifier.onSizeChanged {
                        narrowComposerHeight.intValue = it.height
                    }
                },
                content = { composer() },
            )
        },
    ) { children, constraints ->
        val width = constraints.maxWidth
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val stackPlan = planNavigation?.hasInlinePlanDock == true
        if (compact && !stackPlan) {
            if (narrowComposerHeight != null) {
                // Share the first row with the transcript and reserve the full second row for the editor.
                val touchHeight = MuseIconSizes.touchTarget.roundToPx()
                val inputConstraints = if (loose.hasBoundedHeight) {
                    val composerBudget = touchHeight * 2 + (MusePaddings.tightGap * 3).roundToPx()
                    val controlBudget = if (hasDraftPhotos) {
                        (loose.maxHeight - composerBudget).coerceIn(0, touchHeight)
                    } else {
                        touchHeight
                    }
                    loose.copy(maxHeight = (loose.maxHeight - controlBudget).coerceAtLeast(0))
                } else {
                    loose
                }
                val input = children[3].measure(inputConstraints.copy(minWidth = width))
                val start = (width * transcriptWidth).roundToInt()
                val dock = width - start
                val controls = loose.copy(
                    maxWidth = dock,
                    maxHeight = if (loose.hasBoundedHeight) {
                        loose.maxHeight - input.height
                    } else {
                        Constraints.Infinity
                    },
                )
                val pending = children[2].measure(controls)
                val taskRow = children[1].measure(controls.copy(maxWidth = dock - pending.width))
                val controlsHeight = maxOf(taskRow.height, pending.height)
                val height = constraints.constrainHeight(controlsHeight + input.height)
                val controlsTop = height - input.height - controlsHeight
                layout(width, height) {
                    taskRow.placeRelative(start, controlsTop + (controlsHeight - taskRow.height) / 2)
                    pending.placeRelative(start + taskRow.width, controlsTop + (controlsHeight - pending.height) / 2)
                    input.placeRelative(0, height - input.height)
                }
            } else {
                val pending = children[2].measure(loose)
                val taskTouchWidth = (MuseIconSizes.touchTarget * 2 + MusePaddings.tightGap).roundToPx()
                val taskLimit = minOf(maxOf(width / 3, taskTouchWidth), width - pending.width)
                val taskRow = children[1].measure(loose.copy(maxWidth = taskLimit))
                val inputWidth = width - taskRow.width - pending.width
                val input = children[3].measure(loose.copy(minWidth = inputWidth, maxWidth = inputWidth))
                val height = constraints.constrainHeight(maxOf(taskRow.height, pending.height, input.height))
                layout(width, height) {
                    taskRow.placeRelative(0, (height - taskRow.height) / 2)
                    pending.placeRelative(taskRow.width, (height - pending.height) / 2)
                    input.placeRelative(taskRow.width + pending.width, (height - input.height) / 2)
                }
            }
        } else {
            var remainingHeight = loose.maxHeight
            fun measureSlot(index: Int) = children[index].measure(loose.copy(maxHeight = remainingHeight)).also {
                if (remainingHeight != Constraints.Infinity) remainingHeight -= it.height
            }
            val approval = measureSlot(2)
            val editor = measureSlot(3)
            val taskRow = children[1].measure(
                loose.copy(maxHeight = if (stackPlan && remainingHeight != Constraints.Infinity) {
                    // Give the transcript and its jump control room before measuring the expandable plan.
                    val readingReserve = MuseIconSizes.touchTarget.roundToPx()
                    (remainingHeight - readingReserve).coerceAtLeast(minOf(remainingHeight, readingReserve))
                } else {
                    remainingHeight
                }),
            )
            if (remainingHeight != Constraints.Infinity) remainingHeight -= taskRow.height
            val suggestionRow = measureSlot(0)
            val stacked = if (stackPlan) {
                listOf(suggestionRow, approval, taskRow, editor)
            } else {
                listOf(suggestionRow, taskRow, approval, editor)
            }
            layout(width, constraints.constrainHeight(stacked.sumOf { it.height })) {
                var top = 0
                for (child in stacked) {
                    child.placeRelative(0, top)
                    top += child.height
                }
            }
        }
    }
}
