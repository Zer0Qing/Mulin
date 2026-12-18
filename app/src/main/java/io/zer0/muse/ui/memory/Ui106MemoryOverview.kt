package io.zer0.muse.ui.memory

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

internal data class Ui106MemoryChange(
    val item: MemoryItem?,
    val happenedAt: Instant,
    @param:StringRes @get:StringRes val label: Int,
)

internal fun ui106MemoryChanges(
    facts: List<MemoryItem>,
    summaries: List<MemoryItem>,
    actions: List<Ui106MemoryChange> = emptyList(),
): List<Ui106MemoryChange> =
    buildList {
        addAll(actions)
        facts.forEach { item ->
            val addedLabel = if (item.impressionConfirmedAt == null) R.string.ui106_memory_fact_added else R.string.ui107_memory_confirmed
            ui106MemoryInstant(item.impressionConfirmedAt ?: item.createdAt ?: item.time)?.let {
                add(Ui106MemoryChange(item, it, addedLabel))
            }
            ui106MemoryInstant(item.pinnedAt)?.let { add(Ui106MemoryChange(item, it, R.string.memory_card_pinned_badge)) }
        }
        summaries.forEach { item ->
            ui106MemoryInstant(item.time ?: item.createdAt)?.let { add(Ui106MemoryChange(item, it, R.string.ui106_memory_summary_updated)) }
        }
    }.distinct().sortedByDescending(Ui106MemoryChange::happenedAt).take(RECENT_LIMIT)

internal fun ui106MemoryInstant(raw: String?): Instant? = raw?.let { runCatching { Instant.parse(it) }.getOrNull() }

@Composable
internal fun Ui106MemoryScopeRow(
    scope: String,
    space: String,
    activeFilterCount: Int,
    onClick: () -> Unit,
) {
    Ui106MemoryPanel(onClick = onClick) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = MuseIconSizes.touchTarget)
                .padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.sm),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(MuseIcons.filter, null, Modifier.size(MuseIconSizes.iconMedium), tint = MaterialTheme.accentColors.accent)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
                Text(
                    text = stringResource(R.string.memory_center_scope_line, scope, space),
                    style = MaterialTheme.typography.titleSmall,
                )
                if (activeFilterCount > 0) {
                    Text(
                        text = stringResource(R.string.memory_hub_filter_active_count, activeFilterCount),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Icon(MuseIcons.chevronDown, stringResource(R.string.memory_center_filter_title), Modifier.size(MuseIconSizes.iconSmall))
        }
    }
}

@Composable
internal fun Ui106MemoryOverview(
    state: MemoryUiState,
    changes: List<Ui106MemoryChange>,
    onAbout: () -> Unit,
    onTimeline: () -> Unit,
    onExperience: () -> Unit,
    onConstellation: () -> Unit,
    onRecent: () -> Unit,
    onChange: (MemoryItem) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = MusePaddings.screen),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.sectionGap),
    ) {
        val tiles = listOf(
            Ui106MemoryTile(R.string.ui106_memory_about, MuseIcons.user, onAbout),
            Ui106MemoryTile(R.string.ui106_memory_stream, MuseIcons.history, onTimeline),
            Ui106MemoryTile(R.string.ui106_memory_experience_knowledge, MuseIcons.bookOpen, onExperience),
            Ui106MemoryTile(R.string.ui106_memory_constellation, MuseIcons.stars, onConstellation),
        )
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val columns = if (maxWidth >= MusePaddings.supportCodeMaxWidth && LocalDensity.current.fontScale <= GRID_FONT_SCALE) 2 else 1
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                tiles.chunked(columns).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                        row.forEach { tile ->
                            Ui106MemoryPanel(modifier = Modifier.weight(1f), onClick = tile.onClick) {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(MuseSpacing.md),
                                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                                ) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Icon(tile.icon, null, Modifier.size(MuseIconSizes.iconMedium), tint = MaterialTheme.accentColors.accent)
                                        Icon(
                                            MuseIcons.chevronRight,
                                            null,
                                            Modifier.size(MuseIconSizes.iconSmall),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Text(stringResource(tile.label), style = MaterialTheme.typography.titleSmall)
                                }
                            }
                        }
                    }
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
            Ui106MemoryHeading(R.string.ui106_memory_recent)
            Ui106MemoryPanel {
                if (state.isLoading) {
                    MuseLoadingState(modifier = Modifier.fillMaxWidth().padding(MuseSpacing.lg))
                } else {
                    val latest = changes.firstOrNull()
                    if (latest == null) {
                        Text(
                            text = stringResource(R.string.ui106_memory_recent_empty),
                            modifier = Modifier.padding(MuseSpacing.md),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        Column {
                            Ui106MemoryChangeRow(latest, onClick = latest.item?.let { { onChange(it) } })
                            MuseDivider(startIndent = MuseSpacing.md)
                            Ui106MemoryRow(
                                title = stringResource(R.string.ui106_memory_all_changes),
                                icon = MuseIcons.history,
                                onClick = onRecent,
                            )
                        }
                    }
                }
            }
        }
        // H42: 置顶/今天/本周/长期/经验分层，逐层标清来源（置顶=手动，自动归纳=助手生成，经验库=手记或记录）。
        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
            Ui106MemoryHeading(R.string.audit07_layer_title)
            Ui106MemoryPanel {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(MuseSpacing.md),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    val layerRows = listOf(
                        R.string.audit07_layer_pinned to state.factItems.count { it.pinnedAt != null },
                        R.string.audit07_layer_today to state.compileItems.count { it.id == "today" },
                        R.string.audit07_layer_week to state.compileItems.count { it.id == "week" },
                        R.string.audit07_layer_longterm to state.compileItems.count { it.id == "longterm" },
                        R.string.audit07_layer_experience to state.experienceItems.size,
                    )
                    layerRows.forEach { (labelRes, count) ->
                        Text(
                            text = stringResource(labelRes, count),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun Ui106MemoryReview(
    conflicts: Int,
    pinned: Int,
    onConflicts: () -> Unit,
    onPinned: () -> Unit,
) {
    Ui106MemoryPanel(modifier = Modifier.padding(horizontal = MusePaddings.screen)) {
        Column {
            if (conflicts > 0) {
                Ui106MemoryRow(
                    title = stringResource(R.string.memory_hub_summary_conflicts, conflicts),
                    icon = MuseIcons.alertCircle,
                    onClick = onConflicts,
                )
            }
            if (pinned > 0) {
                if (conflicts > 0) MuseDivider(startIndent = MuseSpacing.md)
                Ui106MemoryRow(
                    title = stringResource(R.string.memory_pinned_title, pinned),
                    icon = MuseIcons.pin,
                    onClick = onPinned,
                )
            }
        }
    }
}

@Composable
internal fun Ui106MemoryRecentSheet(
    changes: List<Ui106MemoryChange>,
    onOpen: (MemoryItem) -> Unit,
    onDismiss: () -> Unit,
) {
    MuseBottomSheet(
        onDismissRequest = onDismiss,
        headerContent = { Ui106MemoryHeading(R.string.ui106_memory_recent) },
    ) {
        if (changes.isEmpty()) {
            Text(stringResource(R.string.ui106_memory_recent_empty), style = MaterialTheme.typography.bodyMedium)
        } else {
            Ui106MemoryPanel {
                Column {
                    changes.forEachIndexed { index, change ->
                        if (index > 0) MuseDivider(startIndent = MuseSpacing.md)
                        Ui106MemoryChangeRow(change, onClick = change.item?.let { { onOpen(it) } })
                    }
                }
            }
        }
    }
}

@Composable
internal fun Ui106MemoryRecordSheet(
    item: MemoryItem,
    onOpenSession: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    MuseBottomSheet(
        onDismissRequest = onDismiss,
        headerContent = { Ui106MemoryHeading(R.string.memory_audit_title) },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.md)) {
            val title = item.title.takeIf { it.isNotBlank() && it != item.content }
            if (title != null) {
                Text(title, style = MaterialTheme.typography.titleSmall)
            }
            SelectionContainer {
                Text(item.content, style = MaterialTheme.typography.bodyLarge)
            }
            item.sessionId?.takeIf(String::isNotBlank)?.let { sessionId ->
                Ui106MemoryPanel {
                    Ui106MemoryRow(
                        title = stringResource(R.string.memory_open_conversation),
                        icon = MuseIcons.messages,
                        onClick = { onOpenSession(sessionId) },
                    )
                }
            }
        }
    }
}

@Composable
private fun Ui106MemoryChangeRow(change: Ui106MemoryChange, onClick: (() -> Unit)?) {
    val zone = ZoneId.systemDefault()
    val day = remember(change.happenedAt) {
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .withZone(zone)
            .format(change.happenedAt)
    }
    // 跨零点时显示归属的逻辑日（沿用项目逻辑日口径，不另设切点）。
    val attributedDate = remember(change.happenedAt) {
        val logicalDate = io.zer0.memory.time.TimeContext.logicalDayFor(change.happenedAt, zone).logicalDate
        logicalDate.takeIf { it != change.happenedAt.atZone(zone).toLocalDate() }?.toString()
    }
    val metaDay = if (attributedDate != null) {
        "$day · ${stringResource(R.string.audit07_attributed_date, attributedDate)}"
    } else {
        day
    }
    val item = change.item
    if (item == null || onClick == null) {
        Text(
            text = stringResource(R.string.ui106_memory_change_meta, stringResource(change.label), metaDay),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(MuseSpacing.md),
        )
        return
    }
    Ui106MemoryRow(
        title = item.title.ifBlank { item.content },
        supporting = stringResource(R.string.ui106_memory_change_meta, stringResource(change.label), metaDay),
        icon = if (change.label == R.string.memory_card_pinned_badge) MuseIcons.pin else MuseIcons.fileText,
        onClick = onClick,
    )
}

@Composable
internal fun Ui106MemoryHeading(@StringRes title: Int) {
    Text(
        text = stringResource(title),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.semantics { heading() },
    )
}

@Composable
internal fun Ui106MemoryPanel(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    MuseSurface(
        modifier = modifier.fillMaxWidth(),
        onClick = onClick,
        shape = MuseShapes.extraLarge,
        color = colors.surface,
        border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
        enableScale = true,
        content = content,
    )
}

@Composable
internal fun Ui106MemoryRow(
    title: String,
    icon: ImageVector,
    onClick: () -> Unit,
    supporting: String? = null,
    destructive: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val ink = if (destructive) colors.error else colors.onSurface
    MuseSurface(
        onClick = onClick,
        shape = MuseShapes.small,
        enableScale = true,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = MuseIconSizes.touchTarget)
                .padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.sm),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, null, Modifier.size(MuseIconSizes.iconMedium), tint = ink)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = ink, maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (supporting != null) {
                    Text(supporting, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
            }
            if (!destructive) {
                Icon(MuseIcons.chevronRight, null, Modifier.size(MuseIconSizes.iconSmall), tint = colors.onSurfaceVariant)
            }
        }
    }
}

private data class Ui106MemoryTile(
    @param:StringRes @get:StringRes val label: Int,
    val icon: ImageVector,
    val onClick: () -> Unit,
)

private const val GRID_FONT_SCALE = 1.3f
private const val RECENT_LIMIT = 12
