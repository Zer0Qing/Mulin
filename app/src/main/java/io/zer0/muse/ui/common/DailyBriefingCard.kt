package io.zer0.muse.ui.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import io.zer0.muse.R
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors
import io.zer0.muse.ui.theme.bodySmallMedium
import io.zer0.muse.ui.theme.briefingGreeting
import io.zer0.muse.ui.theme.briefingSummary
import io.zer0.muse.ui.theme.labelSmallStrong
import io.zer0.muse.ui.theme.largeCard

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
internal fun DailyBriefingCard(
    briefing: DailyBriefing,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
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
