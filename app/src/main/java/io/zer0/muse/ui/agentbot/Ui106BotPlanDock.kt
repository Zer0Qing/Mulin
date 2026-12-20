package io.zer0.muse.ui.agentbot

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.taskcard.ProgressStateIcon
import io.zer0.muse.ui.taskcard.ProgressStepState
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors
import io.zer0.muse.ui.theme.labelLargeStrong
import io.zer0.muse.ui.theme.pill
import io.zer0.muse.ui.theme.semiLarge

internal class Ui106BotPlanHostActions(
    val plans: List<BotTaskPlanUi>,
    val onChange: (BotTaskPlanUi, Boolean) -> Unit,
    val onOpenInline: () -> Unit,
)

internal val LocalUi106BotPlanHost = compositionLocalOf<Ui106BotPlanHostActions?> { null }
internal val LocalUi106BotPlanNavigation = compositionLocalOf<BotPlanBarNavigation?> { null }

@Composable
internal fun Ui106BotPlanHost(
    plans: List<BotTaskPlanUi>,
    onChange: (BotTaskPlanUi, Boolean) -> Unit,
    onOpenInline: () -> Unit,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(
        LocalUi106BotPlanHost provides Ui106BotPlanHostActions(plans, onChange, onOpenInline),
    ) {
        Column { content() }
    }
}

internal class Ui106BotPlanItem(
    val key: String,
    val createdAt: Long,
    val title: String,
    val steps: List<ProgressStepState>,
    val isOpen: Boolean,
    val onSetOpen: (Boolean) -> Unit,
    val stepRows: LazyListScope.() -> Unit,
    val target: BotPlanBarTarget? = null,
    val onDetails: (() -> Unit)? = null,
    val onSelect: (() -> Unit)? = null,
    val canRestore: Boolean = true,
)

@Composable
internal fun Ui106BotPlanDock(
    navigation: BotPlanBarNavigation,
    current: Ui106BotPlanItem?,
    plans: List<Ui106BotPlanItem>,
    undo: Ui106BotPlanItem?,
    visible: Boolean,
    onToggle: () -> Unit,
    onClose: (Ui106BotPlanItem) -> Unit,
    onPick: (Ui106BotPlanItem) -> Unit,
    onUndo: (Ui106BotPlanItem) -> Unit,
    onOpenList: () -> Unit,
    onOpenManagement: (() -> Unit)?,
    useLegacyToggleTag: Boolean,
) {
    val picking = navigation.pickingInlinePlan
    val expanded = current != null && navigation.expandedInlineKey == current.key
    val showPanel = picking || expanded
    val showCurrent = current != null && visible && current.isOpen
    val shownUndo = undo.takeIf { visible && !showPanel }
    if (!showPanel && !showCurrent && shownUndo == null) return
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val maxDetail = MuseIconSizes.touchTarget * (if (imeVisible) 3 else 6)
    val compact = LocalAgentCompactConversation.current
    val sidePadding = if (compact) MusePaddings.tightGap else MusePaddings.inputIslandHorizontal
    BackHandler(enabled = showPanel && !imeVisible) { navigation.closeInlinePlan() }

    if (picking) {
        Ui106BotPlanPickerSheet(
            current = current,
            plans = plans,
            visible = visible,
            onPick = onPick,
            onDismiss = navigation::closeInlinePlan,
        )
    }

    if (!expanded && !showCurrent && shownUndo == null) return

    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.fillMaxWidth()
            .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
            .testTag("ui106_botplan_dock"),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.layout { measurable, constraints ->
                val maximum = (constraints.maxWidth - sidePadding.roundToPx() * 2).coerceAtLeast(0)
                val exact = (navigation.composerWidth.takeIf { it > 0 } ?: maximum).coerceAtMost(maximum)
                val child = measurable.measure(constraints.copy(minWidth = exact, maxWidth = exact))
                layout(child.width, child.height) { child.placeRelative(0, 0) }
            },
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            if (shownUndo != null) {
                key(shownUndo.key) {
                    Ui106BotPlanUndo(
                        planTitle = shownUndo.title,
                        undo = { onUndo(shownUndo) },
                        modifier = if (showCurrent) Modifier.weight(1f, fill = false) else Modifier,
                    )
                }
            }
            if (current != null && (showCurrent || expanded)) {
                val currentIndex = plans.indexOfFirst { it.key == current.key }.takeIf { it >= 0 }?.plus(1) ?: 1
                key(current.key) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MuseShapes.large,
                        color = colors.surface,
                        border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                    ) {
                        Column(Modifier.fillMaxWidth()) {
                            Ui106BotPlanExpansion(
                                expanded = expanded,
                                modifier = Modifier.weight(1f, fill = false).heightIn(max = maxDetail),
                            ) {
                                Column(Modifier.fillMaxWidth()) {
                                    Ui106BotPlanDetails(
                                        current = current,
                                        plans = plans,
                                        picking = false,
                                        visible = visible,
                                        onPick = onPick,
                                        onOpenList = onOpenList,
                                        onOpenManagement = onOpenManagement,
                                        interactive = expanded,
                                    )
                                    MuseDivider(startIndent = 0.dp)
                                }
                            }
                            Ui106BotPlanSummary(
                                item = current,
                                planIndex = currentIndex,
                                planCount = plans.size,
                                expanded = expanded,
                                visible = visible,
                                onToggle = onToggle,
                                onOpenList = onOpenList,
                                onClose = onClose,
                                onCollapse = navigation::closeInlinePlan,
                                useLegacyToggleTag = useLegacyToggleTag,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Ui106BotPlanExpansion(expanded: Boolean, modifier: Modifier, content: @Composable () -> Unit) {
    if (MuseMotion.isReducedMotion()) {
        if (expanded) Box(modifier) { content() }
        return
    }
    val visibility = remember { MutableTransitionState(false) }
    visibility.targetState = expanded
    // Keep the summary anchored at the bottom while the unified card grows upwards.
    AnimatedVisibility(
        visibleState = visibility,
        modifier = modifier,
        enter = expandVertically(MuseMotion.tween(MuseAnimation.NORMAL_MS), expandFrom = Alignment.Bottom) +
            fadeIn(MuseMotion.tween(MuseAnimation.FAST_NORMAL_MS)),
        exit = shrinkVertically(MuseMotion.tween(MuseAnimation.FAST_NORMAL_MS), shrinkTowards = Alignment.Bottom) +
            fadeOut(MuseMotion.tween(MuseAnimation.FAST_MS)),
    ) {
        val semantics = if (expanded) Modifier else Modifier.clearAndSetSemantics { hideFromAccessibility() }
        Box(semantics) { content() }
    }
}

@Composable
private fun Ui106BotPlanDetails(
    current: Ui106BotPlanItem?,
    plans: List<Ui106BotPlanItem>,
    picking: Boolean,
    visible: Boolean,
    onPick: (Ui106BotPlanItem) -> Unit,
    onOpenList: () -> Unit,
    onOpenManagement: (() -> Unit)?,
    interactive: Boolean = true,
) {
    val showSwitch = !picking && plans.size > 1
    val onDetails = current?.onDetails?.takeUnless { picking }
    val hasActions = !picking && (showSwitch || onOpenManagement != null || onDetails != null)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = MuseSpacing.md)) {
        val scrollActions = maxHeight < MuseIconSizes.touchTarget * 3
        val actions: @Composable () -> Unit = {
            Column {
                MuseDivider(startIndent = 0.dp)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    when {
                        showSwitch -> Ui106BotPlanAction(
                            R.string.ui106_botplan_switch, onOpenList,
                            modifier = Modifier.weight(1f, fill = false),
                            enabled = interactive,
                        )
                        onOpenManagement != null -> Ui106BotPlanAction(
                            R.string.bot_live_panel_tasks, onOpenManagement,
                            modifier = Modifier.weight(1f, fill = false),
                            enabled = interactive,
                        )
                    }
                    if (onDetails != null) {
                        Ui106BotPlanAction(
                            R.string.agent_screen_open_task, onDetails, "bot98_planbar_open_detail",
                            Modifier.weight(1f, fill = false),
                            enabled = interactive,
                        )
                    }
                }
            }
        }
        Column {
            if (picking) MuseDivider(startIndent = 0.dp)
            key(if (picking) null else current?.key) {
                LazyColumn(
                    Modifier.fillMaxWidth().weight(1f, fill = false)
                        .testTag(if (picking) "ui106_botplan_picker" else "bot98_planbar_inline"),
                    contentPadding = PaddingValues(vertical = MuseSpacing.xxs),
                    userScrollEnabled = interactive,
                ) {
                    if (picking) {
                        if (plans.isEmpty()) {
                            item {
                                Text(
                                    stringResource(R.string.ui106_botplan_empty),
                                    modifier = Modifier.padding(vertical = MuseSpacing.sm),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }
                        items(plans, key = { it.key }) { item ->
                            Ui106BotPlanPickerRow(item, current?.key == item.key, visible, onPick)
                        }
                    } else {
                        current?.stepRows?.invoke(this)
                    }
                    if (hasActions && scrollActions) item { actions() }
                }
            }
            if (hasActions && !scrollActions) actions()
        }
    }
}

@Composable
internal fun Ui106BotPlanStep(
    title: String,
    state: ProgressStepState,
    status: String,
    detail: String?,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val titleStyle = MaterialTheme.typography.labelLargeStrong
    val statusStyle = MaterialTheme.typography.labelSmall
    Row(
        modifier.fillMaxWidth().padding(vertical = MuseSpacing.xs),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
    ) {
        ProgressStateIcon(state, Modifier.padding(top = MuseSpacing.xxs))
        BoxWithConstraints(Modifier.weight(1f)) {
            val statusWidth = rememberTextMeasurer().measure(status, statusStyle, maxLines = 1).size.width
            val statusFitsBesideTitle = statusWidth <= constraints.maxWidth / 3
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
                if (statusFitsBesideTitle) {
                    Row(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                        Text(
                            title,
                            Modifier.weight(1f).alignByBaseline(),
                            color = colors.onSurface,
                            style = titleStyle,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            status,
                            Modifier.alignByBaseline(),
                            color = colors.onSurfaceVariant,
                            style = statusStyle,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                } else {
                    Text(
                        title,
                        color = colors.onSurface,
                        style = titleStyle,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        status,
                        color = colors.onSurfaceVariant,
                        style = statusStyle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                detail?.let { Text(it, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}

@Composable
private fun Ui106BotPlanUndo(
    planTitle: String,
    undo: () -> Unit,
    modifier: Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val reducedMotion = MuseMotion.isReducedMotion()
    val fade = remember { Animatable(MuseAlpha.disabledContent) }
    val spec = MuseMotion.tween<Float>(MuseAnimation.FAST_NORMAL_MS)
    LaunchedEffect(reducedMotion) {
        if (reducedMotion) fade.snapTo(1f) else fade.animateTo(1f, spec)
    }
    Surface(
        modifier = modifier.fillMaxWidth().padding(vertical = MuseSpacing.xxs)
            .graphicsLayer { alpha = if (reducedMotion) 1f else fade.value },
        shape = MuseShapes.medium,
        color = colors.inverseSurface,
        contentColor = colors.inverseOnSurface,
    ) {
        Row(
            Modifier.padding(horizontal = MuseSpacing.sm, vertical = MuseSpacing.xs),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.ui106_botplan_hidden),
                modifier = Modifier.weight(1f).padding(start = MuseSpacing.xs)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.labelMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val title = planTitle.ifBlank { stringResource(R.string.bot_live_panel_untitled) }
            val undoLabel = stringResource(R.string.ui106_botplan_undo_hide_description, title)
            Ui106BotPlanAction(
                R.string.action_undo, undo, "ui106_botplan_undo",
                Modifier.weight(1f, fill = false).semantics { contentDescription = undoLabel },
            )
        }
    }
}

@Composable
private fun Ui106BotPlanSummary(
    item: Ui106BotPlanItem,
    planIndex: Int,
    planCount: Int,
    expanded: Boolean,
    visible: Boolean,
    onToggle: () -> Unit,
    onOpenList: () -> Unit,
    onClose: (Ui106BotPlanItem) -> Unit,
    onCollapse: () -> Unit,
    useLegacyToggleTag: Boolean,
) {
    val canClosePlan = visible && item.isOpen && item.canRestore
    val expandedLabel = stringResource(if (expanded) R.string.action_collapse else R.string.common_expand)
    val count = item.steps.count { it == ProgressStepState.DONE }
    val countLabel = stringResource(R.string.ui106_botplan_completed, count, item.steps.size)
    val colors = MaterialTheme.colorScheme
    val reducedMotion = MuseMotion.isReducedMotion()
    val arrowTarget = if (expanded) 180f else 0f
    val arrow = animateFloatAsState(
        targetValue = arrowTarget,
        animationSpec = MuseMotion.tween(MuseAnimation.FAST_NORMAL_MS, MuseAnimation.EaseOutCubic),
        label = "Plan disclosure",
    )
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(
            modifier = Modifier.weight(1f)
                .testTag(if (useLegacyToggleTag) "bot_live_panel_open" else "ui106_botplan_toggle")
                .clip(MuseShapes.large)
                .clickable(
                    role = Role.Button,
                    onClickLabel = expandedLabel,
                    onClick = if (canClosePlan) onToggle else onCollapse,
                )
                .semantics { stateDescription = countLabel }
                .heightIn(min = MuseIconSizes.touchTarget)
                .padding(start = MuseSpacing.md, end = MuseSpacing.xxs, top = MuseSpacing.sm, bottom = MuseSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        item.title.ifBlank { stringResource(R.string.bot_live_panel_untitled) },
                        modifier = Modifier.weight(1f),
                        color = colors.onSurface,
                        style = if (expanded) {
                            MaterialTheme.typography.titleSmall
                        } else {
                            MaterialTheme.typography.labelLargeStrong
                        },
                        maxLines = if (expanded) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        stringResource(R.string.mu317_newplan_progress, count, item.steps.size),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                    )
                }
                Ui106BotPlanSegments(item.steps)
                if (item.steps.size > MAX_SEGMENTED_PLAN_STEPS) {
                    item.steps.firstOrNull { it in activePlanStepStates }?.let { step ->
                        Text(
                            text = stringResource(step.labelRes),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Icon(
                MuseIcons.chevronUp,
                contentDescription = null,
                modifier = Modifier.size(MuseIconSizes.iconSmall)
                    .graphicsLayer { rotationZ = if (reducedMotion) arrowTarget else arrow.value },
                tint = colors.onSurfaceVariant,
            )
        }
        if (planCount > 1) {
            val switchLabel = stringResource(R.string.ui106_botplan_switch)
            Box(
                modifier = Modifier
                    .heightIn(min = MuseIconSizes.touchTarget)
                    .clip(MuseShapes.pill)
                    .clickable(role = Role.Button, onClickLabel = switchLabel, onClick = onOpenList)
                    .padding(horizontal = MuseSpacing.xs)
                    .testTag("ui106_botplan_count_pill"),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .clip(MuseShapes.pill)
                        .background(colors.surfaceContainerLow)
                        .border(MuseBorderWidth.hairline, colors.outlineVariant, MuseShapes.pill)
                        .padding(horizontal = MuseSpacing.sm, vertical = MuseSpacing.xxs),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "$planIndex/$planCount",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurface,
                        maxLines = 1,
                    )
                }
            }
        }
        Ui106BotPlanCloseButton(
            if (canClosePlan) R.string.mu317_newplan_close else R.string.ui106_botplan_collapse_details,
            if (canClosePlan) ({ onClose(item) }) else onCollapse,
        )
    }
}

private const val MAX_SEGMENTED_PLAN_STEPS = 8

private val activePlanStepStates = setOf(
    ProgressStepState.RUNNING, ProgressStepState.WAITING, ProgressStepState.NEEDS_REVIEW,
)

@Composable
private fun Ui106BotPlanSegments(states: List<ProgressStepState>) {
    if (states.isEmpty()) return
    val done = MaterialTheme.accentColors.accent
    val active = MaterialTheme.colorScheme.onSurfaceVariant
    val pending = MaterialTheme.colorScheme.outlineVariant
    val reducedMotion = MuseMotion.isReducedMotion()
    val spec = MuseMotion.tween<Float>(MuseAnimation.FAST_MS, MuseAnimation.EaseOutCubic)
    if (states.size > MAX_SEGMENTED_PLAN_STEPS) {
        val rawFraction = states.count { it == ProgressStepState.DONE }.toFloat() / states.size
        val animated = animateFloatAsState(rawFraction.coerceIn(0f, 1f), spec, label = "Plan smooth progress")
        Canvas(Modifier.fillMaxWidth().height(MuseSpacing.xs)) {
            val radius = CornerRadius(size.height / 2f)
            drawRoundRect(pending, Offset.Zero, size, radius)
            val fraction = if (reducedMotion) rawFraction.coerceIn(0f, 1f) else animated.value
            val width = size.width * fraction
            if (width > 0f) {
                val startX = if (layoutDirection == LayoutDirection.Rtl) size.width - width else 0f
                drawRoundRect(done, Offset(startX, 0f), Size(width, size.height), radius)
            }
        }
        return
    }
    val fills = key(states.size) {
        states.mapIndexed { index, state ->
            key(index) {
                animateFloatAsState(planSegmentFill(state), spec, label = "Plan step progress")
            }
        }
    }
    Canvas(Modifier.fillMaxWidth().height(MuseSpacing.xs)) {
        val segment = size.width / states.size
        val gap = MuseSpacing.xxs.toPx().coerceAtMost(segment / 2)
        val segmentWidth = segment - gap
        val radius = CornerRadius(minOf(size.height, segmentWidth) / 2)
        val rtl = layoutDirection == LayoutDirection.Rtl
        states.forEachIndexed { index, state ->
            val start = if (rtl) states.lastIndex - index else index
            val x = start * segment
            drawRoundRect(pending, Offset(x, 0f), Size(segmentWidth, size.height), radius)
            val fraction = if (reducedMotion) planSegmentFill(state) else fills[index].value
            val width = segmentWidth * fraction
            if (width > 0f) {
                val fillStart = if (rtl) x + segmentWidth - width else x
                val color = if (state == ProgressStepState.DONE) done else active
                drawRoundRect(color, Offset(fillStart, 0f), Size(width, size.height), radius)
            }
        }
    }
}

private fun planSegmentFill(state: ProgressStepState): Float = when (state) {
    ProgressStepState.DONE -> 1f
    in activePlanStepStates -> 0.5f
    else -> 0f
}

@Composable
private fun Ui106BotPlanPickerSheet(
    current: Ui106BotPlanItem?,
    plans: List<Ui106BotPlanItem>,
    visible: Boolean,
    onPick: (Ui106BotPlanItem) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val activePlans = remember(plans) { plans.filter { it.isOpen } }
    val hiddenPlans = remember(plans) { plans.filterNot { it.isOpen } }
    MuseSelectionSheet(
        title = stringResource(R.string.mu317_newplan_view),
        onDismissRequest = onDismiss,
        maxHeightFraction = 0.76f,
        scrollContent = false,
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false).testTag("ui106_botplan_picker"),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
            contentPadding = PaddingValues(bottom = MuseSpacing.md),
        ) {
            if (plans.isEmpty()) {
                item(key = "empty") {
                    Text(
                        stringResource(R.string.ui106_botplan_empty),
                        modifier = Modifier.padding(vertical = MuseSpacing.sm),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
            if (activePlans.isNotEmpty()) {
                item(key = "active_group") {
                    MuseSurface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MuseShapes.semiLarge,
                        color = colors.surfaceContainerLow,
                        border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                    ) {
                        Column(Modifier.fillMaxWidth()) {
                            activePlans.forEachIndexed { index, item ->
                                key(item.key) {
                                    if (index > 0) MuseDivider(startIndent = MuseSpacing.md)
                                    Ui106BotPlanPickerRow(item, current?.key == item.key, visible, onPick)
                                }
                            }
                        }
                    }
                }
            }
            if (hiddenPlans.isNotEmpty()) {
                item(key = "hidden_label") {
                    Text(
                        text = stringResource(R.string.ui106_botplan_hidden),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = MuseSpacing.xs),
                    )
                }
                item(key = "hidden_group") {
                    MuseSurface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MuseShapes.semiLarge,
                        color = colors.surfaceContainerLow,
                        border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                    ) {
                        Column(Modifier.fillMaxWidth()) {
                            hiddenPlans.forEachIndexed { index, item ->
                                key(item.key) {
                                    if (index > 0) MuseDivider(startIndent = MuseSpacing.md)
                                    Ui106BotPlanPickerRow(item, current?.key == item.key, visible, onPick)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Ui106BotPlanCloseButton(label: Int, onClose: () -> Unit) {
    IconButton(
        onClick = onClose,
        modifier = Modifier.size(MuseIconSizes.touchTarget).testTag("ui106_botplan_close"),
    ) {
        Icon(
            MuseIcons.x,
            contentDescription = stringResource(label),
            modifier = Modifier.size(MuseIconSizes.iconSmall),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun Ui106BotPlanPickerRow(
    item: Ui106BotPlanItem,
    selected: Boolean,
    visible: Boolean,
    onPick: (Ui106BotPlanItem) -> Unit,
) {
    val canRestore = visible && item.canRestore
    val action = stringResource(
        if (canRestore && !item.isOpen) R.string.mu317_newplan_reopen else R.string.mu317_newplan_view,
    )
    val state = when {
        selected -> stringResource(R.string.ui106_botplan_current)
        canRestore && !item.isOpen -> stringResource(R.string.ui106_botplan_hidden)
        else -> null
    }
    val colors = MaterialTheme.colorScheme
    val accent = MaterialTheme.accentColors.accent
    Row(
        Modifier.fillMaxWidth()
            .then(if (selected) Modifier.background(colors.surfaceContainerHigh) else Modifier)
            .clickable(role = Role.Button, onClickLabel = action) { onPick(item) }
            .semantics {
                this.selected = selected
                state?.let { stateDescription = it }
            }
            .heightIn(min = MuseIconSizes.touchTarget)
            .padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                Text(
                    item.title.ifBlank { stringResource(R.string.bot_live_panel_untitled) },
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    stringResource(R.string.mu317_newplan_progress, item.steps.count { it == ProgressStepState.DONE }, item.steps.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Ui106BotPlanSegments(item.steps)
        }
        Icon(
            imageVector = if (selected) MuseIcons.check else MuseIcons.chevronRight,
            contentDescription = null,
            modifier = Modifier.size(MuseIconSizes.iconSmall),
            tint = if (selected) accent else colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun Ui106BotPlanAction(
    label: Int,
    onClick: () -> Unit,
    tag: String? = null,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Box(
        modifier = modifier
            .heightIn(min = MuseIconSizes.touchTarget)
            .clip(MuseShapes.small)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = MuseSpacing.sm)
            .then(if (tag != null) Modifier.testTag(tag) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(label),
            style = MaterialTheme.typography.labelMedium,
            color = LocalContentColor.current.copy(alpha = if (enabled) 1f else MuseAlpha.disabledContent),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
