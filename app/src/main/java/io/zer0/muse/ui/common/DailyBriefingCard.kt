package io.zer0.muse.ui.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.zer0.muse.R
import io.zer0.muse.data.BriefingConversations
import io.zer0.muse.data.BriefingEditorialLayout
import io.zer0.muse.data.BriefingKind
import io.zer0.muse.data.DailyBriefingRecord
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MusePageWidths
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.MuseTypography
import io.zer0.muse.ui.theme.accentColors
import io.zer0.muse.ui.theme.bodySmallMedium
import io.zer0.muse.ui.theme.briefingGreeting
import io.zer0.muse.ui.theme.briefingSummary
import io.zer0.muse.ui.theme.labelLargeStrong
import io.zer0.muse.ui.theme.labelMediumStrong
import io.zer0.muse.ui.theme.labelSmallStrong
import io.zer0.muse.ui.theme.largeCard
import io.zer0.muse.ui.theme.pill
import io.zer0.muse.ui.theme.semiLarge
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import io.zer0.muse.data.primaryLocale

@Immutable
internal data class DailyBriefing(
    val greeting: String,
    val date: String,
    val dailySummaryHint: String?,
    val reminder: String?,
) {
    val hasDetails: Boolean get() = dailySummaryHint != null || reminder != null
}

@Composable
internal fun DailyBriefingCard(briefing: DailyBriefing, modifier: Modifier = Modifier, compact: Boolean = false) {
    if (compact && !briefing.hasDetails) return

    val colors = MaterialTheme.colorScheme
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        if (!compact) BriefingHeading(briefing, compact = false)
        if (briefing.hasDetails) {
            MuseSurface(
                modifier = Modifier.fillMaxWidth(),
                shape = if (compact) MuseShapes.large else MuseShapes.largeCard,
                color = colors.surface,
                border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
            ) {
                Column(
                    modifier = Modifier.padding(
                        horizontal = if (compact) MuseSpacing.md else MuseSpacing.lg,
                        vertical = if (compact) MuseSpacing.mdTight else MuseSpacing.md,
                    ),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    if (compact) {
                        BriefingHeading(briefing, compact = true)
                    } else if (briefing.dailySummaryHint != null) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.smTight),
                        ) {
                            BriefingUnreadDot()
                            Text(
                                stringResource(R.string.home_daily_briefing_summary),
                                style = MaterialTheme.typography.labelSmallStrong,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                    briefing.dailySummaryHint?.let { summary ->
                        Text(
                            text = summary,
                            style = MaterialTheme.typography.briefingSummary,
                            color = if (compact) colors.onSurfaceVariant else colors.onSurface,
                        )
                    }
                    briefing.reminder?.let { reminder ->
                        if (briefing.dailySummaryHint != null) MuseDivider(startIndent = 0.dp)
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Icon(
                                MuseIcons.bell,
                                contentDescription = null,
                                tint = MaterialTheme.accentColors.accent,
                                modifier = Modifier.padding(top = MuseSpacing.xxs).size(MuseIconSizes.iconSmall),
                            )
                            Text(
                                reminder,
                                style = MaterialTheme.typography.bodySmallMedium,
                                color = colors.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BriefingHeading(briefing: DailyBriefing, compact: Boolean) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (compact) BriefingUnreadDot()
        Text(
            briefing.greeting,
            style = if (compact) MaterialTheme.typography.labelSmallStrong else MaterialTheme.typography.briefingGreeting,
            color = colors.onSurface,
            maxLines = if (compact) 1 else 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            briefing.date,
            style = if (compact) MaterialTheme.typography.labelSmall else MaterialTheme.typography.labelMedium,
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.End,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = MusePaddings.maxInlineWidth),
        )
    }
}

private const val PAPER_SPREAD_FONT_SCALE = 1.3f

@Composable
internal fun briefingPaperAllowsColumns(): Boolean {
    val body = MaterialTheme.typography.bodyMedium.fontSize
    val actualSize = with(LocalDensity.current) { body.toDp().value }
    return actualSize <= MuseTypography.bodyMedium.fontSize.value * PAPER_SPREAD_FONT_SCALE
}

internal const val BRIEFING_ASK_PILL_TAG = "briefing-ask-pill"
internal const val BRIEFING_AUTHOR_STAMP_TAG = "briefing-author-stamp"

@Composable
internal fun DailyBriefingStoryCard(
    entry: DailyBriefingRecord,
    live: BriefingConversations.Content?,
    colors: BriefingPaperColors,
    actions: BriefingRecordActions?,
    onPreview: (() -> Unit)?,
) {
    val available = live as? BriefingConversations.Content.Available
    val unread = stringResource(R.string.ux91_daily_unread)
    val options = stringResource(R.string.ux91_daily_options)
    val menu by rememberUpdatedState(actions?.onMenu)
    val interaction = if (actions == null) {
        Modifier
    } else {
        Modifier
            .pointerInput(entry.id) { detectTapGestures(onLongPress = { menu?.invoke() }) }
            .semantics {
                onLongClick(options) {
                    menu?.invoke()
                    true
                }
            }
    }

    BoxWithConstraints(Modifier.fillMaxSize().then(interaction)) {
        val spread = maxWidth >= MusePageWidths.list && briefingPaperAllowsColumns()
        val inset = if (maxWidth >= MusePageWidths.quickCapture) MuseSpacing.xl else MuseSpacing.lg
        Column(
            modifier = Modifier.fillMaxSize()
                .semantics { if (!entry.read) stateDescription = unread }
                .verticalScroll(rememberScrollState(), enabled = actions != null)
                .padding(horizontal = inset, vertical = MuseSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.lg),
        ) {
            BriefingPaperHeading(entry, available, colors, onOpenMenu = actions?.onMenu)
            if (entry.source != null && live == null) {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(vertical = MuseSpacing.xl),
                    contentAlignment = Alignment.Center,
                ) {
                    MuseSpinner()
                }
            } else {
                BriefingPaperBody(entry, available, colors, spread, onPreview)
                Ui107DailyArticleExtras(available?.article, colors.ink, interactive = actions != null, selectable = false)
                val reason = available?.article?.reason?.takeIf { it.isNotBlank() }
                if (reason != null) {
                    BriefingEditorialReasonStrip(reason = reason, colors = colors)
                }
                BriefingPaperBottomDock(
                    entry = entry,
                    available = available,
                    colors = colors,
                    actions = actions,
                )
            }
        }
    }
}

@Composable
private fun BriefingPaperHeading(
    entry: DailyBriefingRecord,
    available: BriefingConversations.Content.Available?,
    colors: BriefingPaperColors,
    onOpenMenu: (() -> Unit)? = null,
) {
    val locale = LocalConfiguration.current.primaryLocale()
    val canShowMetadata = available != null || entry.source == null
    val assistant = entry.assistantName?.takeIf { canShowMetadata && it.isNotBlank() }
    val time = entry.observedAt?.takeIf { available != null }?.let {
        Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalTime()
    } ?: entry.time().takeIf { canShowMetadata }
    val timeText = time?.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale))
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    if (!entry.read) {
                        Box(
                            modifier = Modifier
                                .size(MuseSpacing.smTight)
                                .clip(CircleShape)
                                .background(MaterialTheme.accentColors.accent),
                        )
                    }
                    Text(
                        text = briefingDateLabel(entry.date, FormatStyle.LONG),
                        style = MaterialTheme.typography.labelMediumStrong,
                        color = colors.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false).semantics { heading() },
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    val cardTypeRes = briefingCardTypeLabelRes(entry, available)
                    Box(
                        modifier = Modifier
                            .clip(MuseShapes.pill)
                            .background(MaterialTheme.colorScheme.surfaceContainerLow)
                            .border(MuseBorderWidth.hairline, colors.rule, MuseShapes.pill)
                            .padding(horizontal = MuseSpacing.smTight, vertical = MuseSpacing.xxs),
                    ) {
                        Text(
                            text = stringResource(cardTypeRes),
                            style = MaterialTheme.typography.labelSmallStrong,
                            color = colors.ink,
                            maxLines = 1,
                        )
                    }
                    Text(
                        text = stringResource(io.zer0.muse.data.dailyBriefingOriginLabelRes(entry.origin())),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.mutedInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
            }
            if (assistant != null) {
                val stampText = listOfNotNull(assistant, timeText).joinToString(" · ")
                MuseSurface(
                    modifier = Modifier
                        .testTag(BRIEFING_AUTHOR_STAMP_TAG)
                        .graphicsLayer { rotationZ = -2.5f },
                    shape = MuseShapes.pill,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(MuseBorderWidth.hairline, colors.rule),
                ) {
                    Text(
                        text = stampText,
                        style = MaterialTheme.typography.labelSmallStrong,
                        color = colors.mutedInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = MuseSpacing.sm, vertical = MuseSpacing.xs),
                    )
                }
            }
            IconButton(
                onClick = { onOpenMenu?.invoke() },
                enabled = onOpenMenu != null,
                modifier = Modifier.size(MuseIconSizes.touchTarget),
            ) {
                Icon(
                    imageVector = MuseIcons.moreHorizontal,
                    contentDescription = stringResource(R.string.ux91_daily_options),
                    tint = colors.mutedInk,
                    modifier = Modifier.size(MuseIconSizes.iconSmall),
                )
            }
        }
        BriefingDoubleRule(strong = colors.ink, soft = colors.rule)
    }
}

@Composable
private fun BriefingEditorialReasonStrip(
    reason: String,
    colors: BriefingPaperColors,
) {
    MuseSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = MuseShapes.semiLarge,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(MuseBorderWidth.hairline, colors.rule),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.sm),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = MuseIcons.info,
                contentDescription = null,
                tint = colors.mutedInk,
                modifier = Modifier.padding(top = MuseSpacing.xxs).size(MuseIconSizes.iconSmallTiny),
            )
            Text(
                text = reason,
                style = MaterialTheme.typography.bodySmall,
                color = colors.mutedInk,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun BriefingPaperBottomDock(
    entry: DailyBriefingRecord,
    available: BriefingConversations.Content.Available?,
    colors: BriefingPaperColors,
    actions: BriefingRecordActions?,
) {
    val continueAction = actions?.onContinue
    if (continueAction == null && available == null) return
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
        BriefingRule(colors.rule)
        if (continueAction != null) {
            val askText = available?.article?.suggestion?.takeIf { it.isNotBlank() }
                ?: stringResource(if (entry.source == null) R.string.daily_briefing_continue else R.string.mu316_dailyui_continue)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            ) {
                MuseSurface(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = MuseIconSizes.touchTarget)
                        .testTag(BRIEFING_ASK_PILL_TAG)
                        .clip(MuseShapes.pill)
                        .clickable(enabled = actions != null, role = Role.Button, onClick = continueAction),
                    shape = MuseShapes.pill,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(MuseBorderWidth.hairline, colors.rule),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    ) {
                        Icon(
                            imageVector = MuseIcons.sparkle,
                            contentDescription = null,
                            tint = MaterialTheme.accentColors.accent,
                            modifier = Modifier.size(MuseIconSizes.iconSmallTiny),
                        )
                        Text(
                            text = askText,
                            style = MaterialTheme.typography.bodySmallMedium,
                            color = colors.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(
                            imageVector = MuseIcons.arrowRight,
                            contentDescription = null,
                            tint = colors.mutedInk,
                            modifier = Modifier.size(MuseIconSizes.iconSmallTiny),
                        )
                    }
                }
                actions.onOpenReason?.let { openReason ->
                    IconButton(
                        onClick = openReason,
                        enabled = actions != null,
                        modifier = Modifier.size(MuseIconSizes.touchTarget),
                    ) {
                        Icon(
                            imageVector = MuseIcons.info,
                            contentDescription = stringResource(R.string.ux91_daily_why),
                            tint = colors.mutedInk,
                            modifier = Modifier.size(MuseIconSizes.iconSmall),
                        )
                    }
                }
            }
        }
        if (available != null) {
            BriefingAction(
                text = available.sourceTitle?.takeIf(String::isNotBlank)?.let {
                    stringResource(R.string.mu316_dailyui_source, it)
                } ?: stringResource(R.string.user_inbox_open_original),
                enabled = actions != null,
                trailing = MuseIcons.externalLink,
                tint = colors.mutedInk,
                onClick = { actions?.onOpenSource?.invoke() },
            )
        }
    }
}

@Composable
private fun BriefingPaperBody(
    entry: DailyBriefingRecord,
    available: BriefingConversations.Content.Available?,
    colors: BriefingPaperColors,
    spread: Boolean,
    onPreview: (() -> Unit)?,
) {
    val article = available?.article
    val hasDetails = available?.image != null || !article?.points.isNullOrEmpty()
    if (spread && hasDetails) {
        Row(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xxl)) {
            Column(Modifier.weight(1f)) { BriefingPaperText(entry, available, colors) }
            Column(Modifier.weight(1f)) { BriefingPaperDetails(available, colors, onPreview, selectable = false) }
        }
    } else {
        BriefingPaperText(entry, available, colors)
        BriefingPaperDetails(available, colors, onPreview, selectable = false)
    }
}

@Composable
private fun BriefingPaperText(
    entry: DailyBriefingRecord,
    available: BriefingConversations.Content.Available?,
    colors: BriefingPaperColors,
) {
    val title = when {
        available != null && entry.isFollowUp -> stringResource(R.string.ui106_daily_follow_ups)
        else -> available?.article?.title
    }
    val articleLead = available?.article?.lead
    val lead = articleLead ?: entry.briefingText(LocalResources.current, available)
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.md)) {
        val eventAt = available?.eventAt
        if (entry.isFollowUp && eventAt != null) {
            val date = Instant.ofEpochMilli(eventAt).atZone(ZoneId.systemDefault()).toLocalDate()
            MuseSurface(
                shape = MuseShapes.pill,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(MuseBorderWidth.hairline, colors.rule),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = MuseSpacing.sm, vertical = MuseSpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    Icon(
                        imageVector = MuseIcons.calendar,
                        contentDescription = null,
                        tint = MaterialTheme.accentColors.accent,
                        modifier = Modifier.size(MuseIconSizes.iconSmallTiny),
                    )
                    Text(
                        text = stringResource(
                            if (entry.kind == BriefingKind.AFTER_EVENT) {
                                R.string.mu316_dailyui_event_ended
                            } else {
                                R.string.mu316_dailyui_event_date
                            },
                            briefingDateLabel(date.toString(), FormatStyle.LONG),
                        ),
                        style = MaterialTheme.typography.labelSmallStrong,
                        color = colors.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (title != null) {
            Text(
                title,
                style = MaterialTheme.typography.headlineMedium,
                color = colors.ink,
                modifier = Modifier.semantics { heading() },
            )
        }
        if (lead != null) {
            if (articleLead != null) {
                BriefingOverline(
                    text = stringResource(R.string.briefing_print_deck),
                    color = colors.mutedInk,
                    modifier = Modifier.padding(top = MuseSpacing.xs),
                )
            }
            Text(
                lead,
                style = if (articleLead != null) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.briefingSummary,
                color = colors.ink,
            )
        } else if (available?.image == null) {
            Text(
                stringResource(
                    if (available == null) R.string.ux91_daily_source_unavailable else R.string.ux91_daily_image_unavailable,
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.mutedInk,
            )
        }
    }
}

@Composable
internal fun BriefingPaperDetails(
    available: BriefingConversations.Content.Available?,
    colors: BriefingPaperColors,
    onPreview: () -> Unit,
) = BriefingPaperDetails(available, colors, onPreview, selectable = true)

@Composable
private fun BriefingPaperDetails(
    available: BriefingConversations.Content.Available?,
    colors: BriefingPaperColors,
    onPreview: (() -> Unit)?,
    selectable: Boolean,
) {
    val image = available?.image
    val article = available?.article
    if (image == null && article?.points.isNullOrEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.md)) {
        if (image != null) {
            val preview = stringResource(R.string.ux91_daily_view_image)
            val action = if (onPreview == null) {
                Modifier
            } else {
                Modifier.clickable(role = Role.Button, onClickLabel = preview, onClick = onPreview)
            }
            Ui106DailyPhoto(
                bitmap = image,
                description = preview,
                modifier = Modifier.fillMaxWidth()
                    .aspectRatio(ui106DailyImageRatio(image))
                    .clip(MuseShapes.semiLarge)
                    .border(MuseBorderWidth.hairline, colors.rule, MuseShapes.semiLarge)
                    .then(action),
                scale = ContentScale.Fit,
            )
            if (article != null) {
                val caption = available?.excerpt?.takeIf { it.isNotBlank() && it != article.lead }
                caption?.let {
                    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                        BriefingRule(colors.rule)
                        Text(it, style = MaterialTheme.typography.bodySmall, color = colors.mutedInk)
                    }
                }
            }
        }
        if (article != null && article.points.isNotEmpty()) {
            if (selectable) {
                SelectionContainer { BriefingPaperPoints(article.points, colors, showLeadingRule = image != null) }
            } else {
                BriefingPaperPoints(article.points, colors, showLeadingRule = image != null)
            }
        }
    }
}

@Composable
private fun BriefingPaperPoints(
    points: List<String>,
    colors: BriefingPaperColors,
    showLeadingRule: Boolean = true,
) {
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
        points.forEachIndexed { index, point ->
            if (index > 0 || showLeadingRule) BriefingRule(colors.rule)
            Row(
                Modifier.fillMaxWidth().padding(top = MuseSpacing.sm, bottom = MuseSpacing.smTight),
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                verticalAlignment = Alignment.Top,
            ) {
                Box(
                    modifier = Modifier
                        .padding(top = MuseSpacing.xxs)
                        .clip(MuseShapes.small)
                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                        .border(MuseBorderWidth.hairline, colors.rule, MuseShapes.small)
                        .padding(horizontal = MuseSpacing.xs, vertical = MuseSpacing.xxs),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        stringResource(R.string.mu316_dailyui_number, index + 1),
                        style = MaterialTheme.typography.labelSmallStrong,
                        color = colors.number,
                        maxLines = 1,
                    )
                }
                Column(Modifier.weight(1f)) {
                    Text(point, style = MaterialTheme.typography.bodyLarge, color = colors.ink)
                }
            }
        }
    }
}

@androidx.annotation.StringRes
internal fun briefingCardTypeLabelRes(
    entry: DailyBriefingRecord,
    available: BriefingConversations.Content.Available?,
): Int = when {
    entry.isFollowUp -> R.string.briefing_card_type_agenda
    available?.image != null -> R.string.briefing_card_type_story
    available?.article?.editorialLayout == BriefingEditorialLayout.COMPARISON -> R.string.briefing_card_type_comparison
    available?.article?.editorialLayout == BriefingEditorialLayout.PRACTICE -> R.string.briefing_card_type_practice
    available?.article?.editorialLayout == BriefingEditorialLayout.STEPS || !available?.article?.points.isNullOrEmpty() -> R.string.briefing_card_type_brief
    else -> R.string.briefing_card_type_note
}

@Composable
internal fun BriefingAction(
    text: String,
    enabled: Boolean = true,
    trailing: ImageVector? = null,
    tint: Color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget).clip(MuseShapes.small)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = MuseSpacing.lg, vertical = MuseSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        Box(Modifier.weight(1f)) {
            Text(text, style = MaterialTheme.typography.labelLargeStrong, color = tint)
        }
        if (trailing != null) {
            Icon(trailing, contentDescription = null, tint = tint, modifier = Modifier.size(MuseIconSizes.iconSmallTiny))
        }
    }
}
