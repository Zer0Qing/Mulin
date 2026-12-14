package io.zer0.muse.ui.agentbot

import android.content.Context
import androidx.annotation.StringRes
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentReplyCompletion
import io.zer0.muse.ui.theme.MuseDateFormats
import java.util.Date
import java.util.Locale

internal data class BotLiveStatusItem(
    val title: String,
    @StringRes val status: Int,
    val confirmedAt: Long?,
    val verifiedSteps: Int? = null,
    val totalSteps: Int = 0,
)

internal fun formatBotLiveStatus(context: Context, items: List<BotLiveStatusItem>): String {
    if (items.isEmpty()) return context.getString(R.string.agent_task_details_unavailable)
    val locale = context.resources.configuration.locales[0] ?: Locale.getDefault()
    val dateFormat = MuseDateFormats.dateTimeShort(locale)
    val titles = if (items.size > 1) items.map { shortStatusTitle(it.title) } else emptyList()
    val titleCounts = titles.filterNotNull().groupingBy { it.lowercase() }.eachCount()
    return items.mapIndexed { index, item ->
        val label = context.getString(item.status)
        val status = if (items.size == 1) {
            when (item.status) {
                R.string.agent_bot_status_queued -> context.getString(R.string.bot98_ack_status_queued)
                R.string.agent_bot_status_running -> context.getString(R.string.bot98_ack_status_running)
                else -> context.getString(R.string.bot98_ack_status_sentence, label)
            }
        } else {
            val title = titles[index]?.takeIf { titleCounts[it.lowercase()] == 1 }
                ?: context.getString(R.string.bot98_ack_status_number, index + 1)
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

// Only short, plain task labels are useful for disambiguation in a persisted reply.
private val plainStatusTitle = Regex("""[\p{L}\p{M}\p{N} -]{1,48}""")
private val sensitiveStatusTitle = Regex(
    """(?i)\b(?:password|passwd|secret|token|bearer|otp|pin|credentials?|passport|api[ -]?key|private[ -]?key|username|account|iban)\b|密码|密碼|口令|令牌|密钥|密鑰|验证码|驗證碼|身份证|身分證|护照|護照|账号|帳號""",
)

private fun shortStatusTitle(raw: String): String? = raw.trim().takeIf {
    plainStatusTitle.matches(it) && !sensitiveStatusTitle.containsMatchIn(it) && AgentReplyCompletion.isSafeText(it)
}
