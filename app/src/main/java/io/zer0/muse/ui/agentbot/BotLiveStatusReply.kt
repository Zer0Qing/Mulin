package io.zer0.muse.ui.agentbot

import android.content.Context
import androidx.annotation.StringRes
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.BotLiveStatusTitleFilter
import io.zer0.muse.ui.theme.MuseDateFormats
import java.util.Date
import java.util.Locale
import io.zer0.muse.data.primaryLocale

internal data class BotLiveStatusItem(
    val title: String,
    @StringRes val status: Int,
    val confirmedAt: Long?,
    val verifiedSteps: Int? = null,
    val totalSteps: Int = 0,
)

internal fun formatBotLiveStatus(context: Context, items: List<BotLiveStatusItem>): String =
    formatBotLiveStatus(context, items, emptyList(), -1)

internal fun formatBotLiveStatus(
    context: Context,
    items: List<BotLiveStatusItem>,
    candidateTitles: List<String>,
    selectedIndex: Int,
): String {
    if (items.isEmpty()) return context.getString(R.string.agent_task_details_unavailable)
    val locale = context.resources.primaryLocale()
    val dateFormat = MuseDateFormats.dateTimeShort(locale)
    val selected = items.size == 1 && candidateTitles.size > 1 && selectedIndex in candidateTitles.indices
    val titles = when {
        selected -> candidateTitles.map(::shortStatusTitle)
        items.size > 1 -> items.map { shortStatusTitle(it.title) }
        else -> emptyList()
    }
    val titleCounts = titles.filterNotNull().groupingBy { it.lowercase() }.eachCount()
    return items.mapIndexed { index, item ->
        val label = context.getString(item.status)
        val status = if (items.size == 1 && !selected) {
            when (item.status) {
                R.string.agent_bot_status_queued -> context.getString(R.string.bot98_ack_status_queued)
                R.string.agent_bot_status_running -> context.getString(R.string.bot98_ack_status_running)
                else -> context.getString(R.string.bot98_ack_status_sentence, label)
            }
        } else {
            val position = if (selected) selectedIndex else index
            val title = titles[position]?.takeIf { it == shortStatusTitle(item.title) && titleCounts[it.lowercase()] == 1 }
                ?: context.getString(R.string.bot98_ack_status_number, position + 1)
            "$title · $label"
        }
        val progress = item.verifiedSteps?.takeIf { item.totalSteps > 0 }?.let { verified ->
            context.getString(R.string.bot98_ack_status_steps, verified, item.totalSteps)
        }
        val confirmedTime = item.confirmedAt?.takeIf { it > 0L }?.let {
            context.getString(R.string.bot98_ack_status_time, dateFormat.format(Date(it)))
        }
        listOfNotNull(status, progress, confirmedTime).joinToString(" ")
    }.joinToString("\n\n")
}

private fun shortStatusTitle(raw: String): String? = BotLiveStatusTitleFilter.shortStatusTitle(raw)
