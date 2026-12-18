package io.zer0.muse.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.data.BriefingFilter
import io.zer0.muse.data.BriefingKind
import io.zer0.muse.data.BriefingPlacement
import io.zer0.muse.data.DailyBriefingRecord
import io.zer0.muse.data.briefingOrder
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing

internal data class Ui106DailyFilter(
    val placement: BriefingFilter = BriefingFilter.FEED,
    val assistantId: String? = null,
    val followUps: Boolean = false,
    val unreadOnOpen: Set<String> = emptySet(),
    val savedOnly: Boolean = false,
) {
    val isActive: Boolean get() = placement != BriefingFilter.FEED || assistantId != null || followUps || savedOnly

    fun includes(entry: DailyBriefingRecord, isSaved: (DailyBriefingRecord) -> Boolean = { false }): Boolean =
        (if (savedOnly && placement == BriefingFilter.FEED) entry.placement != BriefingPlacement.HIDDEN
        else placement.includes(entry, unreadOnOpen)) &&
            (!savedOnly || isSaved(entry)) &&
            (assistantId == null || entry.assistantId == assistantId) &&
            (!followUps || entry.isFollowUp)
}

private val ui106DailyFilterSaver = listSaver<Ui106DailyFilter, String>(
    save = { listOf(it.placement.name, it.assistantId.orEmpty(), it.followUps.toString()) + listOf(if (it.savedOnly) "saved" else "all") + it.unreadOnOpen },
    restore = {
        Ui106DailyFilter(
            placement = BriefingFilter.valueOf(it[0]),
            assistantId = it[1].takeIf(String::isNotEmpty),
            followUps = it[2].toBoolean(),
            unreadOnOpen = it.drop(if (it.getOrNull(3) in setOf("saved", "all")) 4 else 3).toSet(),
            savedOnly = it.getOrNull(3) == "saved",
        )
    },
)

@Composable
internal fun rememberUi106DailyFilter(space: String?): MutableState<Ui106DailyFilter> =
    rememberSaveable(space, stateSaver = ui106DailyFilterSaver) { mutableStateOf(Ui106DailyFilter()) }

private const val DAILY_EDITION_LIMIT = 3

internal fun ui106DailyVisibleEntries(
    entries: List<DailyBriefingRecord>,
    filter: Ui106DailyFilter,
    showFeed: Boolean,
    isSaved: (DailyBriefingRecord) -> Boolean = { false },
    isReduced: (DailyBriefingRecord) -> Boolean = { false },
): List<DailyBriefingRecord> {
    val editionOrder = compareByDescending<DailyBriefingRecord> { it.kind == BriefingKind.BEFORE_EVENT }
        .thenBy(isReduced)
        .thenByDescending { it.article != null }
        .thenByDescending { it.source != null && it.image != null }
        .then(briefingOrder)
    val feedOrder = compareByDescending<DailyBriefingRecord> { it.date }
        .thenByDescending { it.kind == BriefingKind.BEFORE_EVENT }
        .thenBy(isReduced)
        .thenByDescending { it.observedAt }
        .then(briefingOrder)
    val matching = entries.filter { filter.includes(it, isSaved) }
    return if (showFeed) {
        matching.sortedWith(feedOrder)
    } else {
        matching.groupBy { it.date }.toSortedMap(reverseOrder()).values.flatMap { day ->
            val ordered = day.sortedWith(editionOrder)
            if (filter.isActive) ordered else ordered.take(DAILY_EDITION_LIMIT)
        }
    }
}

@Composable
internal fun ui106DailyFilterLabel(filter: Ui106DailyFilter, names: Map<String, String>): String {
    val placement = if (filter.savedOnly && filter.placement == BriefingFilter.FEED) {
        stringResource(R.string.ui107_interests_saved)
    } else ui106DailyPlacementLabel(filter.placement)
    val assistant = filter.assistantId?.let { names[it] ?: stringResource(R.string.ui106_daily_assistant_unavailable) }
    val type = if (filter.followUps) stringResource(R.string.ui106_daily_follow_ups) else null
    val saved = if (filter.savedOnly && filter.placement != BriefingFilter.FEED) {
        stringResource(R.string.ui107_interests_saved)
    } else null
    return listOfNotNull(placement, saved, type, assistant).joinToString(" · ")
}

@Composable
private fun ui106DailyPlacementLabel(filter: BriefingFilter): String = stringResource(
    when (filter) {
        BriefingFilter.FEED -> R.string.ux91_daily_feed
        BriefingFilter.UNREAD -> R.string.ux91_daily_unread
        BriefingFilter.ARCHIVE -> R.string.ux91_daily_archive
        BriefingFilter.HIDDEN -> R.string.ux91_daily_hidden
    },
)

@Composable
internal fun Ui106DailyActiveFilter(filter: Ui106DailyFilter, names: Map<String, String>, onClick: () -> Unit) {
    Column(Modifier.padding(horizontal = MuseSpacing.md)) {
        BriefingAction(ui106DailyFilterLabel(filter, names), trailing = MuseIcons.filter, onClick = onClick)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Ui106DailyFilterSheet(
    active: Ui106DailyFilter,
    entries: List<DailyBriefingRecord>,
    assistantNames: Map<String, String>,
    onDismiss: () -> Unit,
    onApply: (Ui106DailyFilter) -> Unit,
    isSaved: (DailyBriefingRecord) -> Boolean = { false },
) {
    var placement by rememberSaveable { mutableStateOf(active.placement) }
    var assistant by rememberSaveable { mutableStateOf(active.assistantId) }
    var followUps by rememberSaveable { mutableStateOf(active.followUps) }
    var savedOnly by rememberSaveable { mutableStateOf(active.savedOnly) }
    MuseSelectionSheet(
        title = stringResource(R.string.ux91_daily_filter),
        onDismissRequest = onDismiss,
        footerContent = {
            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(horizontal = MuseSpacing.md),
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md, Alignment.End),
            ) {
                MuseTextAction(stringResource(R.string.ui106_daily_reset_filters), onClick = {
                    placement = BriefingFilter.FEED
                    assistant = null
                    followUps = false
                    savedOnly = false
                })
                MuseTextAction(stringResource(R.string.memory_hub_filter_apply), onClick = {
                    val unread = if (placement == BriefingFilter.UNREAD) {
                        entries.filter { BriefingFilter.UNREAD.includes(it, emptySet()) }.mapTo(mutableSetOf()) { it.id }
                    } else {
                        emptySet()
                    }
                    onApply(Ui106DailyFilter(placement, assistant, followUps, unread, savedOnly))
                })
            }
        },
    ) {
        Column(Modifier.selectableGroup()) {
            BriefingFilter.entries.forEach { option ->
                val count = entries.count {
                    option.includes(it, emptySet()) && (assistant == null || it.assistantId == assistant) &&
                        (!followUps || it.isFollowUp) && (!savedOnly || isSaved(it))
                }
                Ui106DailyFilterOption(ui106DailyPlacementLabel(option), placement == option, count) { placement = option }
            }
        }
        BriefingRule(MaterialTheme.colorScheme.outlineVariant)
        Column(Modifier.selectableGroup()) {
            Ui106DailyFilterOption(stringResource(R.string.ui106_daily_all_types), !followUps) { followUps = false }
            Ui106DailyFilterOption(stringResource(R.string.ui106_daily_follow_ups), followUps) { followUps = true }
        }
        BriefingRule(MaterialTheme.colorScheme.outlineVariant)
        Column(Modifier.selectableGroup()) {
            Ui106DailyFilterOption(stringResource(R.string.ui107_interests_any_saved), !savedOnly) { savedOnly = false }
            Ui106DailyFilterOption(stringResource(R.string.ui107_interests_saved), savedOnly) { savedOnly = true }
        }
        if (assistantNames.isNotEmpty() || assistant != null) {
            BriefingRule(MaterialTheme.colorScheme.outlineVariant)
            Column(Modifier.selectableGroup()) {
                Ui106DailyFilterOption(stringResource(R.string.home_summary_all_assistants), assistant == null) { assistant = null }
                assistantNames.forEach { (id, name) ->
                    Ui106DailyFilterOption(name, assistant == id) { assistant = id }
                }
            }
        }
    }
}

@Composable
private fun Ui106DailyFilterOption(label: String, selected: Boolean, count: Int? = null, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget)
            .clip(MuseShapes.small).selectable(selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = MuseSpacing.sm, vertical = MuseSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        Text(
            label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (selected) {
            Icon(MuseIcons.check, contentDescription = null, modifier = Modifier.size(MuseIconSizes.iconSmall))
        } else if (count != null) {
            Text(
                stringResource(R.string.mu316_dailyui_count, count),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
