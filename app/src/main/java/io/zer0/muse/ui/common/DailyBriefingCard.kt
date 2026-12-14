package io.zer0.muse.ui.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import io.zer0.muse.R
import io.zer0.muse.data.BriefingConversations
import io.zer0.muse.data.BriefingKind
import io.zer0.muse.data.DailyBriefingRecord
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseElevation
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
import io.zer0.muse.ui.theme.labelSmallStrong
import io.zer0.muse.ui.theme.largeCard
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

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
                            BriefingStatusDot()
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
                        if (briefing.dailySummaryHint != null) MuseDivider(startIndent = MuseElevation.none)
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Icon(
                                MuseIcons.bell,
                                contentDescription = null,
                                tint = MaterialTheme.accentColors.accent,
                                modifier = Modifier.size(MuseIconSizes.iconSmall),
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
        if (compact) BriefingStatusDot()
        Text(
            briefing.greeting,
            style = if (compact) MaterialTheme.typography.labelSmallStrong else MaterialTheme.typography.briefingGreeting,
            color = colors.onSurface,
            modifier = Modifier.weight(1f),
        )
        Text(
            briefing.date,
            style = MaterialTheme.typography.labelSmall,
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.End,
            modifier = Modifier.widthIn(max = MusePaddings.maxInlineWidth),
        )
    }
}

@Composable
private fun BriefingStatusDot() {
    Box(
        Modifier.size(MuseSpacing.smTight).background(MaterialTheme.accentColors.accent, CircleShape),
    )
}

private const val PAPER_SPREAD_FONT_SCALE = 1.3f

@Composable
internal fun briefingPaperAllowsColumns(): Boolean {
    val body = MaterialTheme.typography.bodyMedium.fontSize
    val actualSize = with(LocalDensity.current) { body.toDp().value }
    return actualSize <= MuseTypography.bodyMedium.fontSize.value * PAPER_SPREAD_FONT_SCALE
}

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
            BriefingPaperHeading(entry, available, colors)
            if (entry.source != null && live == null) {
                MuseSpinner()
            } else {
                BriefingPaperBody(entry, available, colors, spread, onPreview)
                Ui107DailyArticleExtras(available?.article, colors.ink, interactive = actions != null, selectable = false)
                if (available != null) {
                    BriefingRule(colors.rule)
                    BriefingAction(
                        text = available.sourceTitle?.takeIf(String::isNotBlank)?.let {
                            stringResource(R.string.mu316_dailyui_source, it)
                        } ?: stringResource(R.string.user_inbox_open_original),
                        enabled = actions != null,
                        trailing = MuseIcons.externalLink,
                        tint = colors.ink,
                        onClick = { actions?.onOpenSource?.invoke() },
                    )
                }
            }
        }
    }
}

@Composable
private fun BriefingPaperHeading(
    entry: DailyBriefingRecord,
    available: BriefingConversations.Content.Available?,
    colors: BriefingPaperColors,
) {
    val locale = LocalConfiguration.current.locales[0]
    val canShowMetadata = available != null || entry.source == null
    val assistant = entry.assistantName?.takeIf { canShowMetadata && it.isNotBlank() }
    val time = entry.observedAt?.takeIf { available != null }?.let {
        Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalTime()
    } ?: entry.time().takeIf { canShowMetadata }
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
        Text(
            briefingDateLabel(entry.date, FormatStyle.LONG),
            style = MaterialTheme.typography.headlineLarge,
            color = colors.ink,
            modifier = Modifier.semantics { heading() },
        )
        if (assistant != null || time != null) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (assistant != null) {
                    Text(
                        assistant,
                        modifier = Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.mutedInk,
                    )
                }
                if (time != null) {
                    Text(
                        time.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale)),
                        modifier = Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.mutedInk,
                    )
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
            BriefingRule(colors.number)
            BriefingRule(colors.rule)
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
    val lead = available?.article?.lead ?: entry.briefingText(LocalResources.current, available)
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.md)) {
        val eventAt = available?.eventAt
        if (entry.isFollowUp && eventAt != null) {
            val date = Instant.ofEpochMilli(eventAt).atZone(ZoneId.systemDefault()).toLocalDate()
            Text(
                stringResource(
                    if (entry.kind == BriefingKind.AFTER_EVENT) {
                        R.string.mu316_dailyui_event_ended
                    } else {
                        R.string.mu316_dailyui_event_date
                    },
                    briefingDateLabel(date.toString(), FormatStyle.LONG),
                ),
                style = MaterialTheme.typography.labelLarge,
                color = colors.number,
            )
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
            Text(lead, style = MaterialTheme.typography.briefingSummary, color = colors.ink)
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
                    .border(MuseBorderWidth.hairline, colors.rule)
                    .then(action),
                scale = ContentScale.Fit,
            )
            if (article != null) {
                val caption = available?.excerpt?.takeIf { it.isNotBlank() && it != article.lead }
                caption?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = colors.mutedInk)
                }
            }
        }
        if (article != null && article.points.isNotEmpty()) {
            if (selectable) {
                SelectionContainer { BriefingPaperPoints(article.points, colors) }
            } else {
                BriefingPaperPoints(article.points, colors)
            }
        }
    }
}

@Composable
private fun BriefingPaperPoints(points: List<String>, colors: BriefingPaperColors) {
    Column {
        points.forEachIndexed { index, point ->
            BriefingRule(colors.rule)
            Row(
                Modifier.fillMaxWidth().padding(vertical = MuseSpacing.sm),
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
            ) {
                Text(
                    stringResource(R.string.mu316_dailyui_number, index + 1),
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.number,
                )
                Text(
                    point,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.briefingSummary,
                    color = colors.ink,
                )
            }
        }
    }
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
