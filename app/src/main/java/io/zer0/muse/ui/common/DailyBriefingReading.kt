package io.zer0.muse.ui.common

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.zer0.muse.R
import io.zer0.muse.data.BriefingConversations
import io.zer0.muse.data.DailyBriefingRecord
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.theme.AccentSlateDark
import io.zer0.muse.ui.theme.AccentSlateLight
import io.zer0.muse.ui.theme.LocalIsDarkTheme
import io.zer0.muse.ui.theme.LocalMuseHighContrast
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePageWidths
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.MuseSpringTier
import io.zer0.muse.ui.theme.accentColors
import io.zer0.muse.ui.theme.pill

internal data class BriefingPaperColors(
    val desk: Color,
    val chrome: Color,
    val chromeMuted: Color,
    val sheet: Color,
    val ink: Color,
    val mutedInk: Color,
    val number: Color,
    val rule: Color,
)

@Composable
internal fun briefingPaperColors(dark: Boolean): BriefingPaperColors {
    val theme = MaterialTheme.colorScheme
    if (LocalMuseHighContrast.current) {
        return BriefingPaperColors(
            desk = theme.background,
            chrome = theme.onBackground,
            chromeMuted = theme.onBackground,
            sheet = theme.surface,
            ink = theme.onSurface,
            mutedInk = theme.onSurface,
            number = theme.onSurface,
            rule = theme.outline,
        )
    }
    return BriefingPaperColors(
        desk = theme.background,
        chrome = theme.onBackground,
        chromeMuted = theme.onSurfaceVariant,
        sheet = theme.surface,
        ink = theme.onSurface,
        mutedInk = theme.onSurfaceVariant,
        number = if (dark) AccentSlateDark else AccentSlateLight,
        rule = theme.outlineVariant,
    )
}

private const val FINALE_PAGE_ID = "__briefing_paper_finale__"
internal const val BRIEFING_FINALE_CARD_TAG = "briefing-finale-card"

@Composable
internal fun DailyBriefingPaperReader(
    entries: List<DailyBriefingRecord>,
    conversations: BriefingConversations,
    settings: SettingsRepository,
    space: String,
    modalOpen: Boolean,
    actions: (DailyBriefingRecord) -> BriefingRecordActions,
    modifier: Modifier = Modifier,
    selection: MutableState<String?> = rememberSaveable(space) { mutableStateOf<String?>(null) },
    onRefreshBriefing: (() -> Unit)? = null,
    refreshLoading: Boolean = false,
    refreshEnabled: Boolean = true,
    refreshNotice: Int? = null,
    onSwitchToFeed: (() -> Unit)? = null,
) {
    val basePages = remember(entries, space) { entries.filter { it.isInSpace(space) }.distinctBy { it.id } }
    if (basePages.isEmpty()) return
    val hasFinale = onRefreshBriefing != null
    val pages = remember(basePages, hasFinale) {
        if (hasFinale) {
            basePages + DailyBriefingRecord(date = basePages.last().date, text = "", feedKey = FINALE_PAGE_ID, read = true)
        } else {
            basePages
        }
    }

    key(space) {
        var selectedId by selection
        var selectedIndex by rememberSaveable { mutableIntStateOf(0) }
        val index = pages.indexOfFirst { it.id == selectedId }.takeIf { it >= 0 }
            ?: selectedIndex.coerceIn(pages.indices)
        val current = pages[index]
        SideEffect {
            selectedId = current.id
            selectedIndex = index
        }
        val scrollStates = rememberSaveableStateHolder()
        val reducedMotion = MuseMotion.isReducedMotion()
        val previous = pages.getOrNull(index - 1)
        val next = pages.getOrNull(index + 1)
        val motion = remember(previous?.id, current.id, next?.id, modalOpen, reducedMotion) {
            BriefingPaperMotion(hasPrevious = index > 0, hasNext = index < pages.lastIndex)
        }
        LifecycleResumeEffect(motion) {
            onPauseOrDispose { motion.reset() }
        }
        SettleBriefingPaper(motion, reducedMotion) { turn ->
            pages.getOrNull(index + turn.indexOffset)?.let {
                selectedId = it.id
                selectedIndex = index + turn.indexOffset
            }
        }
        val colors = briefingPaperColors(LocalIsDarkTheme.current)
        Column(
            modifier.fillMaxSize().clipToBounds().padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.sm),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val gesture = if (!modalOpen && (motion.hasPrevious || motion.hasNext)) {
                Modifier.briefingPaperDrag(motion)
            } else {
                Modifier
            }
            Box(
                Modifier.widthIn(max = MusePageWidths.memory).fillMaxWidth().weight(1f)
                    .onSizeChanged { motion.reset() }
                    .then(gesture),
            ) {
                if (motion.hasNext && !reducedMotion) {
                    BriefingPaperStackRim(colors)
                }
                PaperSheets(current, previous, next, scrollStates, motion, reducedMotion, modalOpen, colors) { entry, settled ->
                    if (entry.id == FINALE_PAGE_ID && onRefreshBriefing != null) {
                        BriefingPaperFinaleCard(
                            colors = colors,
                            refreshLoading = refreshLoading,
                            settled = settled,
                            refreshEnabled = refreshEnabled,
                            refreshNotice = refreshNotice,
                            onRefresh = onRefreshBriefing,
                            onSwitchToFeed = onSwitchToFeed,
                        )
                    } else {
                        BriefingPaperPage(entry, conversations, settings, space, settled, colors, actions)
                    }
                }
            }
            if (pages.size > 1) {
                BriefingPageStatus(pages, index, colors, motion, modalOpen)
            }
        }
    }
}

@Composable
private fun PaperSheets(
    current: DailyBriefingRecord,
    previous: DailyBriefingRecord?,
    next: DailyBriefingRecord?,
    scrollStates: SaveableStateHolder,
    motion: BriefingPaperMotion,
    reducedMotion: Boolean,
    modalOpen: Boolean,
    colors: BriefingPaperColors,
    content: @Composable (DailyBriefingRecord, Boolean) -> Unit,
) {
    val revealPrevious by remember(motion) {
        derivedStateOf(structuralEqualityPolicy()) {
            val position = motion.position
            position > 0f || position == 0f && motion.settlement?.turn == PaperTurn.Previous
        }
    }
    val adjacent = when {
        reducedMotion -> null
        revealPrevious -> previous
        else -> next
    }
    val adjacentSheet = if (revealPrevious) BriefingSheet.Newer else BriefingSheet.Older
    val sheets = if (adjacent == null) listOf(current) else listOf(current, adjacent)
    for (entry in sheets) {
        key(entry.id) {
            val sheet = if (entry.id == current.id) BriefingSheet.Current else adjacentSheet
            scrollStates.SaveableStateProvider(entry.id) {
                val settled = sheet == BriefingSheet.Current && motion.isIdle && !modalOpen
                DailyBriefingPaperSheet(sheet, motion, reducedMotion, colors) { content(entry, settled) }
            }
        }
    }
}

@Composable
private fun SettleBriefingPaper(motion: BriefingPaperMotion, reducedMotion: Boolean, onTurn: (PaperTurn) -> Unit) {
    val request = motion.settlement
    val commit by rememberUpdatedState(onTurn)
    val turnSpec = MuseMotion.tween<Float>(request?.durationMillis() ?: MuseAnimation.FAST_MS, MuseAnimation.EaseOutCubic)
    val returnSpec = MuseMotion.spring<Float>(MuseSpringTier.STEADY)
    LaunchedEffect(motion, request) {
        if (request == null) return@LaunchedEffect
        if (!reducedMotion && request.start != request.position) {
            val position = Animatable(request.start)
            position.animateTo(request.position, if (request.turn == null) returnSpec else turnSpec) {
                motion.animate(request, value)
            }
        }
        if (motion.finish(request)) request.turn?.let(commit)
    }
}

@Composable
private fun BriefingPaperPage(
    entry: DailyBriefingRecord,
    conversations: BriefingConversations,
    settings: SettingsRepository,
    space: String,
    settled: Boolean,
    colors: BriefingPaperColors,
    actions: (DailyBriefingRecord) -> BriefingRecordActions,
) {
    val live = rememberBriefingContent(entry, conversations, includeImage = true)
    val available = live as? BriefingConversations.Content.Available
    val image = available?.image
    var previewed by remember(image) { mutableStateOf<Bitmap?>(null) }
    val currentImage by rememberUpdatedState(image.takeIf { settled })
    val preview = previewed?.takeIf { it === currentImage }
    val recordActions = if (settled) actions(entry) else null
    val previewAction: (() -> Unit)? = if (recordActions != null && image != null) {
        {
            recordActions.onPreview {
                if (image === currentImage) previewed = image
            }
        }
    } else {
        null
    }
    LaunchedEffect(settled) {
        if (!settled) previewed = null
    }
    if (settled) {
        Ui106DailyMarkRead(entry, available, preview == null, settings, space)
    }
    val visibility = if (settled) Modifier else Modifier.clearAndSetSemantics { hideFromAccessibility() }
    Box(Modifier.fillMaxSize().then(visibility)) {
        DailyBriefingStoryCard(entry, live, colors, recordActions, previewAction)
    }
    if (preview != null) {
        Ui106DailyImagePreview(preview) { previewed = null }
    }
}

internal const val BRIEFING_PAGE_RAIL_TAG = "briefing-page-rail"

@Composable
private fun BriefingPageStatus(
    pages: List<DailyBriefingRecord>,
    index: Int,
    colors: BriefingPaperColors,
    motion: BriefingPaperMotion,
    modalOpen: Boolean,
) {
    val count = pages.size
    val previous = stringResource(R.string.mu316_dailyui_previous)
    val next = stringResource(R.string.mu316_dailyui_next)
    val actions = if (modalOpen) {
        emptyList()
    } else {
        buildList {
            if (motion.hasPrevious) add(CustomAccessibilityAction(previous) { motion.request(PaperTurn.Previous) })
            if (motion.hasNext) add(CustomAccessibilityAction(next) { motion.request(PaperTurn.Next) })
        }
    }
    val accent = MaterialTheme.accentColors.accent
    val windowSize = minOf(count, 7)
    val startIndex = (index - windowSize / 2).coerceIn(0, (count - windowSize).coerceAtLeast(0))
    var focused by remember { mutableStateOf(false) }
    val outline = if (focused) Modifier.border(MuseBorderWidth.hairline, colors.chrome, MuseShapes.small) else Modifier
    Row(
        modifier = Modifier
            .padding(top = MuseSpacing.sm)
            .testTag(BRIEFING_PAGE_RAIL_TAG),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (offset in 0 until windowSize) {
                val pageIdx = startIndex + offset
                val isActive = pageIdx == index
                val isUnread = !pages[pageIdx].read
                val pillWidth by animateDpAsState(
                    targetValue = if (isActive) 20.dp else 6.dp,
                    animationSpec = MuseMotion.spring(MuseSpringTier.STEADY),
                    label = "briefing_rail_pill_width",
                )
                val pillColor = when {
                    isActive -> colors.ink
                    isUnread -> accent
                    else -> colors.rule
                }
                Box(
                    modifier = Modifier
                        .width(pillWidth)
                        .height(6.dp)
                        .clip(MuseShapes.pill)
                        .background(pillColor),
                )
            }
        }
        Text(
            text = stringResource(R.string.mu316_dailyui_page, index + 1, count),
            style = MaterialTheme.typography.labelLarge,
            color = colors.chromeMuted,
            modifier = Modifier
                .then(outline)
                .padding(horizontal = MuseSpacing.xs, vertical = MuseSpacing.xs)
                .onFocusChanged { focused = it.isFocused }
                .onKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown || modalOpen) return@onKeyEvent false
                    when (event.key) {
                        Key.DirectionLeft -> motion.request(PaperTurn.Previous)
                        Key.DirectionRight -> motion.request(PaperTurn.Next)
                        else -> false
                    }
                }
                .focusable(enabled = !modalOpen)
                .semantics {
                    liveRegion = LiveRegionMode.Polite
                    customActions = actions
                },
        )
    }
}

@Composable
private fun BriefingPaperFinaleCard(
    settled: Boolean,
    colors: BriefingPaperColors,
    refreshLoading: Boolean,
    refreshEnabled: Boolean,
    refreshNotice: Int?,
    onRefresh: () -> Unit,
    onSwitchToFeed: (() -> Unit)?,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .then(if (settled) Modifier else Modifier.clearAndSetSemantics { hideFromAccessibility() })
            .testTag(BRIEFING_FINALE_CARD_TAG)
            .verticalScroll(rememberScrollState(), enabled = settled)
            .padding(horizontal = MuseSpacing.xl, vertical = MuseSpacing.xxl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.lg, Alignment.CenterVertically),
    ) {
        Box(
            modifier = Modifier.size(MuseIconSizes.touchTarget),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(MuseIconSizes.iconLarge)
                    .graphicsLayer {
                        rotationZ = -8f
                        translationX = -4f
                    }
                    .clip(MuseShapes.small)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .border(MuseBorderWidth.hairline, colors.rule, MuseShapes.small),
            )
            Box(
                modifier = Modifier
                    .size(MuseIconSizes.iconLarge)
                    .clip(MuseShapes.small)
                    .background(colors.sheet)
                    .border(MuseBorderWidth.hairline, colors.rule, MuseShapes.small),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = MuseIcons.sparkle,
                    contentDescription = null,
                    tint = MaterialTheme.accentColors.accent,
                    modifier = Modifier.size(MuseIconSizes.iconSmall),
                )
            }
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            Text(
                text = stringResource(R.string.briefing_paper_finale_title),
                style = MaterialTheme.typography.headlineSmall,
                color = colors.ink,
                textAlign = TextAlign.Center,
            )
            Text(
                text = stringResource(refreshNotice ?: R.string.briefing_paper_finale_subtitle),
                modifier = if (settled) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.mutedInk,
                textAlign = TextAlign.Center,
            )
        }
        MuseCapsuleButton(
            text = stringResource(R.string.briefing_paper_refresh_cta),
            onClick = { if (settled && refreshEnabled && !refreshLoading) onRefresh() },
            loading = refreshLoading,
            enabled = settled && refreshEnabled && !refreshLoading,
            variant = IosCapsuleButtonVariant.Primary,
            size = MuseButtonSize.Medium,
            fillWidth = false,
            modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
        )
        if (onSwitchToFeed != null) {
            MuseTextAction(
                text = stringResource(R.string.briefing_paper_switch_to_feed),
                enabled = settled,
                onClick = { if (settled) onSwitchToFeed() },
            )
        }
    }
}

@Composable
internal fun BriefingRule(color: Color) {
    MuseDivider(startIndent = MuseElevation.none, color = color)
}
