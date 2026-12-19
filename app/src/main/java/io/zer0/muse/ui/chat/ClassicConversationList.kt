package io.zer0.muse.ui.chat

import android.text.format.DateFormat
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.titleSmallStrong
import io.zer0.muse.ui.theme.labelMediumStrong
import io.zer0.muse.ui.theme.pill
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import io.zer0.muse.data.primaryLocale

@Composable
internal fun ClassicConversationSectionTitle(@StringRes label: Int, icon: ImageVector? = null) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = Modifier
            .padding(start = MuseSpacing.md, top = MuseSpacing.md, bottom = MuseSpacing.sm)
            .semantics { heading() },
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, null, tint = color, modifier = Modifier.size(MuseIconSizes.iconSmallTiny))
        Text(stringResource(label), color = color, style = MaterialTheme.typography.labelMediumStrong)
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun ClassicConversationRow(
    title: String,
    preview: String,
    updatedAt: Long,
    moreActions: String,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector? = null,
    selected: Boolean? = null,
    titleModifier: Modifier = Modifier,
    reorderControl: (@Composable () -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = MuseIconSizes.fab)
                .clip(MuseShapes.small)
                .background(if (selected == true) colors.surfaceContainer else Color.Transparent)
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = onLongClick,
                    onLongClickLabel = moreActions,
                    role = Role.Button,
                )
                .semantics { if (selected != null) this.selected = selected }
                .padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.smTight),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leadingIcon != null) {
                Surface(shape = MuseShapes.pill, color = colors.surfaceContainer, modifier = Modifier.size(MuseIconSizes.iconVideo)) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(leadingIcon, contentDescription = null, modifier = Modifier.size(MuseIconSizes.iconSmall))
                    }
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    Text(
                        text = title,
                        color = colors.onSurface,
                        style = MaterialTheme.typography.titleSmallStrong,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = titleModifier.weight(1f).alignByBaseline(),
                    )
                    if (updatedAt > 0) {
                        Text(
                            text = classicConversationTime(updatedAt),
                            color = colors.onSurfaceVariant,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = MuseIconSizes.touchTarget * 2).alignByBaseline(),
                        )
                    }
                }
                if (preview.isNotBlank()) {
                    Text(
                        text = preview,
                        color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        reorderControl?.invoke()
    }
}

@Composable
private fun classicConversationTime(timestamp: Long): String {
    val locale = LocalConfiguration.current.primaryLocale()
    val zone = ZoneId.systemDefault()
    val updated = Instant.ofEpochMilli(timestamp).atZone(zone)
    val date = updated.toLocalDate()
    val today = LocalDate.now(zone)
    return when {
        date == today -> {
            val is24Hour = DateFormat.is24HourFormat(LocalContext.current)
            val pattern = DateFormat.getBestDateTimePattern(locale, if (is24Hour) "Hm" else "hm")
            updated.format(DateTimeFormatter.ofPattern(pattern, locale))
        }
        date == today.minusDays(1) -> stringResource(R.string.chat_list_time_yesterday)
        date.isBefore(today) && date.isAfter(today.minusWeeks(1)) ->
            updated.dayOfWeek.getDisplayName(TextStyle.SHORT, locale)
        else -> updated.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT).withLocale(locale))
    }
}

