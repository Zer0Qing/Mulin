package io.zer0.muse.ui.common

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.BriefingConversations
import io.zer0.muse.data.BriefingKind
import io.zer0.muse.data.DailyBriefingRecord
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.LocalIsDarkTheme
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePageWidths
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.MuseSpringTier
import io.zer0.muse.ui.theme.labelMediumStrong
import io.zer0.muse.ui.theme.labelSmallStrong
import io.zer0.muse.ui.theme.largeCard
import io.zer0.muse.ui.theme.pill
import java.time.Instant
import java.time.ZoneId
import java.time.format.FormatStyle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

@Composable
internal fun Ui106DailyFeed(
    entries: List<DailyBriefingRecord>,
    conversations: BriefingConversations,
    onRead: (DailyBriefingRecord) -> Unit,
    onMenu: (DailyBriefingRecord) -> Unit,
    empty: @Composable () -> Unit,
    publicUpdates: @Composable () -> Unit,
    listState: LazyListState = rememberLazyListState(),
) {
    val days = remember(entries) { entries.groupBy { it.date } }
    val reducedMotion = MuseMotion.isReducedMotion()
    val itemFadeSpec = MuseMotion.tween<Float>(MuseAnimation.FAST_MS)
    val itemPlaceSpec = MuseMotion.spring<androidx.compose.ui.unit.IntOffset>(MuseSpringTier.STEADY)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            state = listState,
            modifier = Modifier.widthIn(max = MusePageWidths.list).fillMaxSize(),
            contentPadding = PaddingValues(top = MuseSpacing.sm, bottom = MuseSpacing.xxl),
        ) {
            if (entries.isEmpty()) item(key = "empty") { empty() }
            days.entries.forEachIndexed { dayIndex, (date, stories) ->
                item(key = briefingFeedDateKey(date), contentType = "date") {
                    BriefingFeedDate(date, first = dayIndex == 0)
                }
                itemsIndexed(
                    stories,
                    key = { _, entry -> entry.id },
                    contentType = { _, _ -> "briefing" },
                ) { index, entry ->
                    val lead = dayIndex == 0 && index == 0
                    val corners = MuseShapes.largeCard
                    val outlineColor = MaterialTheme.colorScheme.outlineVariant
                    Surface(
                        shape = corners,
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(MuseBorderWidth.hairline, outlineColor),
                        modifier = Modifier
                            .then(
                                if (reducedMotion) {
                                    Modifier
                                } else {
                                    Modifier.animateItem(
                                        fadeInSpec = itemFadeSpec,
                                        fadeOutSpec = null,
                                        placementSpec = itemPlaceSpec,
                                    )
                                },
                            )
                            .fillMaxWidth()
                            .padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.xs),
                    ) {
                        Ui106DailyFeedRow(
                            entry,
                            conversations,
                            lead = lead,
                            onRead = { onRead(entry) },
                            onMenu = { onMenu(entry) },
                        )
                    }
                }
            }
            item(key = "public-updates") {
                Box(Modifier.padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.md)) { publicUpdates() }
            }
        }
    }
}

@Composable
private fun BriefingFeedDate(date: String, first: Boolean) {
    val colors = MaterialTheme.colorScheme
    Text(
        briefingDateLabel(date, FormatStyle.MEDIUM),
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = MusePaddings.screen + MuseSpacing.xs,
                end = MusePaddings.screen,
                top = if (first) MuseSpacing.xs else MuseSpacing.lg,
                bottom = MuseSpacing.sm,
            )
            .semantics { heading() },
        style = MaterialTheme.typography.labelMediumStrong,
        color = colors.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Ui106DailyFeedRow(
    entry: DailyBriefingRecord,
    conversations: BriefingConversations,
    lead: Boolean,
    onRead: () -> Unit,
    onMenu: () -> Unit,
) {
    val live = rememberBriefingContent(entry, conversations, includeImage = false)
    val available = live as? BriefingConversations.Content.Available
    val readable = entry.source == null || available != null
    val colors = MaterialTheme.colorScheme
    val unread = stringResource(R.string.ux91_daily_unread)
    val options = stringResource(R.string.ux91_daily_options)
    val preview = entry.briefingText(LocalResources.current, available)
    Row(
        modifier = Modifier.fillMaxWidth()
            .heightIn(min = MuseIconSizes.touchTarget)
            .combinedClickable(onClick = onRead, onLongClick = onMenu, onLongClickLabel = options)
            .semantics { if (!entry.read && readable) stateDescription = unread }
            .padding(
                horizontal = MusePaddings.screen,
                vertical = if (lead) MuseSpacing.xl else MuseSpacing.md,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(if (lead) MuseSpacing.sm else MuseSpacing.xs),
        ) {
            when {
                entry.source != null && live == null -> Box(
                    modifier = Modifier.fillMaxWidth().padding(vertical = MuseSpacing.sm),
                    contentAlignment = Alignment.Center,
                ) {
                    MuseSpinner()
                }
                !readable -> Text(
                    stringResource(R.string.ux91_daily_source_unavailable),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
                else -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    ) {
                        val badgeRes = if (lead) R.string.briefing_print_lead else briefingCardTypeLabelRes(entry, available)
                        Box(
                            modifier = Modifier
                                .clip(MuseShapes.pill)
                                .background(colors.surfaceContainerLow)
                                .border(MuseBorderWidth.hairline, colors.outlineVariant, MuseShapes.pill)
                                .padding(horizontal = MuseSpacing.smTight, vertical = MuseSpacing.xxs),
                        ) {
                            Text(
                                text = stringResource(badgeRes),
                                style = MaterialTheme.typography.labelSmallStrong,
                                color = colors.onSurface,
                                maxLines = 1,
                            )
                        }
                        val source = available?.sourceTitle ?: entry.assistantName
                        if (!source.isNullOrBlank()) {
                            Text(
                                text = source,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                        }
                    }
                    Text(
                        dailyFeedTitle(entry, available),
                        style = if (lead) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleMedium,
                        color = colors.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (preview != null) {
                        Text(
                            preview,
                            style = if (lead) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
                            color = if (lead) colors.onSurface else colors.onSurfaceVariant,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    val originLabel = stringResource(io.zer0.muse.data.dailyBriefingOriginLabelRes(entry.origin()))
                    Text(
                        originLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (!entry.read && readable) BriefingUnreadDot()
        if (entry.source == null || live != null) {
            Icon(
                MuseIcons.chevronRight,
                contentDescription = null,
                tint = colors.onSurfaceVariant,
                modifier = Modifier.size(MuseIconSizes.iconSmall),
            )
        }
    }
}

@Composable
private fun dailyFeedTitle(entry: DailyBriefingRecord, available: BriefingConversations.Content.Available?): String =
    when {
        available != null && entry.isFollowUp -> stringResource(R.string.ui106_daily_follow_ups)
        else -> available?.article?.title ?: stringResource(R.string.ui110_daily_recap_topic)
    }

@Composable
internal fun Ui106DailyStoryReader(
    entry: DailyBriefingRecord,
    conversations: BriefingConversations,
    settings: SettingsRepository,
    space: String,
    modalOpen: Boolean,
    actions: BriefingRecordActions,
) {
    val live = rememberBriefingContent(entry, conversations, includeImage = true)
    val available = live as? BriefingConversations.Content.Available
    val colors = MaterialTheme.colorScheme
    val detailColors = briefingPaperColors(LocalIsDarkTheme.current).copy(
        ink = colors.onSurface,
        mutedInk = colors.onSurfaceVariant,
        rule = colors.outlineVariant,
        number = colors.onSurfaceVariant,
    )
    val image = available?.image
    var preview by remember(image) { mutableStateOf<Bitmap?>(null) }
    val currentPreview = preview?.takeIf { it === image }
    Ui106DailyMarkRead(entry, available, !modalOpen && currentPreview == null, settings, space)
    val onMenu by rememberUpdatedState(actions.onMenu)
    val options = stringResource(R.string.ux91_daily_options)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier.widthIn(max = MusePageWidths.list).fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
        ) {
            when {
                entry.source != null && live == null -> Box(
                    modifier = Modifier.fillMaxWidth().padding(vertical = MuseSpacing.xl),
                    contentAlignment = Alignment.Center,
                ) {
                    MuseSpinner()
                }
                entry.source != null && available == null -> MuseSurface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MuseShapes.largeCard,
                    color = colors.surface,
                    border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                ) {
                    Text(
                        stringResource(R.string.ux91_daily_source_unavailable),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(MuseSpacing.lg),
                    )
                }
                else -> MuseSurface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MuseShapes.largeCard,
                    color = colors.surface,
                    border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(MuseSpacing.lg),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                    ) {
                        Text(
                            briefingDateLabel(entry.date, FormatStyle.LONG),
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.onSurfaceVariant,
                        )
                        Text(
                            dailyFeedTitle(entry, available),
                            style = MaterialTheme.typography.headlineMedium,
                            color = colors.onSurface,
                            modifier = Modifier.fillMaxWidth().pointerInput(entry.id) {
                                detectTapGestures(onLongPress = { onMenu() })
                            }.semantics {
                                heading()
                                onLongClick(options) {
                                    onMenu()
                                    true
                                }
                            },
                        )
                        Ui106DailyEventDate(entry, available)
                        BriefingDoubleRule(strong = colors.onSurface, soft = colors.outlineVariant)
                        entry.briefingText(LocalResources.current, available)?.let { body ->
                            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                                BriefingOverline(stringResource(R.string.briefing_print_deck), colors.onSurfaceVariant)
                                SelectionContainer {
                                    Text(body, style = MaterialTheme.typography.bodyLarge, color = colors.onSurface)
                                }
                            }
                        }
                        BriefingPaperDetails(available, detailColors) { actions.onPreview { preview = image } }
                        Ui107DailyArticleExtras(available?.article, colors.onSurface)
                        if (entry.image != null && image == null) {
                            Text(
                                stringResource(R.string.ux91_daily_image_unavailable),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                        if (available != null) {
                            val source = available.sourceTitle
                            BriefingRule(colors.outlineVariant)
                            BriefingAction(
                                text = if (source == null) stringResource(R.string.user_inbox_open_original)
                                else stringResource(R.string.mu316_dailyui_source, source),
                                trailing = MuseIcons.externalLink,
                                onClick = actions.onOpenSource,
                            )
                        }
                    }
                }
            }
        }
    }
    if (currentPreview != null) Ui106DailyImagePreview(currentPreview) { preview = null }
}

@Composable
private fun Ui106DailyEventDate(entry: DailyBriefingRecord, available: BriefingConversations.Content.Available?) {
    val eventAt = available?.eventAt?.takeIf { entry.isFollowUp } ?: return
    val date = Instant.ofEpochMilli(eventAt).atZone(ZoneId.systemDefault()).toLocalDate()
    Text(
        stringResource(
            if (entry.kind == BriefingKind.AFTER_EVENT) R.string.mu316_dailyui_event_ended else R.string.mu316_dailyui_event_date,
            briefingDateLabel(date.toString(), FormatStyle.LONG),
        ),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private const val DAILY_READ_DWELL_MILLIS = 500L

@Composable
internal fun Ui106DailyMarkRead(
    entry: DailyBriefingRecord,
    available: BriefingConversations.Content.Available?,
    visible: Boolean,
    settings: SettingsRepository,
    space: String,
) {
    val resources = LocalResources.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val hasContent = if (entry.source == null) {
        entry.briefingText(resources, null) != null
    } else {
        available != null && (available.article != null || available.image != null || entry.briefingText(resources, available) != null)
    }
    LaunchedEffect(entry.id, entry.read, hasContent, visible, lifecycle, space, settings) {
        if (entry.read || !hasContent || !visible) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            delay(DAILY_READ_DWELL_MILLIS)
            resultOf {
                if (settings.currentSpaceIdFlow.first() == space) settings.markDailyBriefingsRead(setOf(entry.id))
            }.onError { _, error -> Logger.w("DailyBriefing", "Could not mark the viewed briefing as read", error) }
        }
    }
}
