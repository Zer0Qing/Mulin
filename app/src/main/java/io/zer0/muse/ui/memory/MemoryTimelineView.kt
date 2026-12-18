@file:Suppress("FunctionNaming")

package io.zer0.muse.ui.memory

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.MuseChip
import io.zer0.muse.ui.common.form.MuseChipRole
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
internal fun MemoryTimelineFilterRow(selected: String, onSelect: (String) -> Unit) {
    val filters = listOf(
        "all" to R.string.common_all,
        "fact" to R.string.memory_timeline_filter_fact,
        "summary" to R.string.memory_timeline_filter_summary,
        "milestone" to R.string.memory_timeline_filter_milestone,
    )
    Row(
        modifier = Modifier.selectableGroup().fillMaxWidth().horizontalScroll(rememberScrollState())
            .padding(horizontal = MusePaddings.screen),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        filters.forEach { (key, label) ->
            MuseChip(
                chipRole = MuseChipRole.RadioButton,
                selected = selected == key,
                onClick = { onSelect(key) },
                label = stringResource(label),
            )
        }
    }
}

@Composable
internal fun MonthHeader(month: String) {
    val formatted = remember(month) {
        runCatching { YearMonth.parse(month).format(DateTimeFormatter.ofPattern("LLLL yyyy")) }.getOrNull()
    }
    Text(
        text = formatted ?: stringResource(R.string.ui106_memory_date_unknown),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.xs)
            .semantics { heading() },
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TimelineEventCard(
    item: TimelineItem,
    selectionMode: Boolean = false,
    isSelected: Boolean = false,
    onLongPress: (() -> Unit)? = null,
    onToggleSelect: (() -> Unit)? = null,
) {
    var expanded by rememberSaveable(item.id) { mutableStateOf(false) }
    val canExpand = item.content.length > TIMELINE_EXPAND_THRESHOLD || item.content.contains('\n')
    val color = MaterialTheme.colorScheme
    val rail = color.outlineVariant
    val sourceLabel = when (item.source) {
        "Fact" -> stringResource(R.string.memory_timeline_filter_fact)
        "Summary" -> stringResource(R.string.memory_timeline_filter_summary)
        "Milestone" -> stringResource(R.string.memory_timeline_filter_milestone)
        else -> item.source
    }
    val actionLabel = stringResource(R.string.action_more)
    val clickLabel = when {
        selectionMode -> null
        !canExpand -> actionLabel
        expanded -> stringResource(R.string.memory_screen_collapse)
        else -> stringResource(R.string.common_expand)
    }
    val activation = {
        when {
            selectionMode -> onToggleSelect?.invoke()
            canExpand -> expanded = !expanded
            else -> onLongPress?.invoke()
        }
        Unit
    }
    val action = when {
        onLongPress != null -> Modifier.combinedClickable(
            role = Role.Button,
            onClickLabel = clickLabel,
            onLongClickLabel = actionLabel.takeUnless { selectionMode },
            onClick = activation,
            onLongClick = onLongPress,
        )
        canExpand -> Modifier.clickable(role = Role.Button, onClickLabel = clickLabel, onClick = activation)
        else -> Modifier
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = MusePaddings.screen)
            .drawBehind {
                val inset = (MuseIconSizes.iconMedium / 2).toPx()
                val x = if (layoutDirection == LayoutDirection.Ltr) inset else size.width - inset
                drawLine(rail, Offset(x, 0f), Offset(x, size.height), MuseBorderWidth.hairline.toPx())
            }
            .then(if (selectionMode) Modifier.semantics { selected = isSelected } else Modifier)
            .then(action),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        val marker = when {
            selectionMode && isSelected -> MuseIcons.circleCheck
            item.importance == 2 && !selectionMode -> MuseIcons.star
            else -> MuseIcons.circle
        }
        Ui106MemoryPanel(modifier = Modifier.size(MuseIconSizes.iconMedium)) {
            Box(Modifier.size(MuseIconSizes.iconMedium), contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = marker,
                    contentDescription = null,
                    tint = if (isSelected || item.importance > 0) MaterialTheme.accentColors.accent else color.onSurfaceVariant,
                    modifier = Modifier.size(MuseIconSizes.iconTiny),
                )
            }
        }
        Ui106MemoryPanel(modifier = Modifier.weight(1f)) {
            Row(Modifier.fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget)) {
                Column(
                    modifier = Modifier.weight(1f).padding(MuseSpacing.md),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    val eventLabel = if (item.importance > 0) {
                        stringResource(R.string.ui106_memory_change_meta, sourceLabel, importanceLabel(item.importance))
                    } else {
                        sourceLabel
                    }
                    TimelineEventTime(item.createdAt, eventLabel)
                    Text(
                        text = item.content,
                        style = MaterialTheme.typography.bodyMedium,
                        color = color.onSurface,
                        maxLines = if (expanded) Int.MAX_VALUE else 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (canExpand && !selectionMode && clickLabel != null) {
                        Text(
                            text = clickLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.accentColors.accent,
                        )
                    }
                }
                if (!selectionMode && onLongPress != null) {
                    MuseTactileButton(
                        icon = MuseIcons.moreHorizontal,
                        iconSize = MuseIconSizes.iconSmall,
                        contentDescription = actionLabel,
                        onClick = onLongPress,
                    )
                }
            }
        }
    }
}

@Composable
private fun TimelineEventTime(createdAt: String?, sourceLabel: String) {
    val time = remember(createdAt) {
        ui106MemoryInstant(createdAt)?.let {
            DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
                .withZone(ZoneId.systemDefault()).format(it)
        }
    }
    Text(
        text = if (time == null) sourceLabel else stringResource(R.string.ui106_memory_change_meta, sourceLabel, time),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun importanceLabel(importance: Int): String = stringResource(
    when (importance) {
        2 -> R.string.memory_importance_critical
        1 -> R.string.memory_importance_important
        else -> R.string.memory_importance_normal
    },
)

private const val TIMELINE_EXPAND_THRESHOLD = 80

data class TimelineItem(
    val id: String,
    val content: String,
    val source: String,
    val importance: Int,
    val createdAt: String?,
    val tags: List<String> = emptyList(),
    /**
     * 底层条目的真正 id:Facts 为 fact.id,摘要为其所属 sessionId。
     *
     * [id] 是带 source 前缀的展示/动画键(跨分库会撞号),删不掉东西,删除必须回到这个原始 id。
     */
    val itemId: String = id,
    /** 摘要所属会话 id(事实条目带的是来源会话),删除摘要按它落库。 */
    val sessionId: String? = null,
    /** 所属助手分库;各分库 fact.id 独立自增,删除必须带 scope 才能删对那一条。 */
    val scope: String? = null,
)
