package io.zer0.muse.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.util.TokenEstimator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.NumberFormat
import io.zer0.muse.data.primaryLocale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TokenStatsBar(message: UIMessage, streaming: Boolean = false, modifier: Modifier = Modifier) {
    val locale = LocalConfiguration.current.primaryLocale()
    val numbers = remember(locale) { NumberFormat.getIntegerInstance(locale) }
    val input = message.promptTokens?.takeIf { it >= 0 }
    val output = message.completionTokens?.takeIf { it >= 0 }
    val estimatedOutput = if (!streaming && output == null) {
        val replyBody = remember(message.content) { chatShareBody(message.content, isUser = false) }
        rememberReplyTextTokenEstimate(replyBody)
    } else {
        null
    }
    if (input == null && output == null && estimatedOutput == null) return

    FlowRow(
        modifier = modifier.fillMaxWidth().padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.xxs),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
    ) {
        input?.let { TokenStat(stringResource(R.string.chat_token_prompt), numbers.format(it)) }
        output?.let { TokenStat(stringResource(R.string.chat_token_output), numbers.format(it)) }
        estimatedOutput?.let { TokenStat(stringResource(R.string.msg_info_reply_body), "≈${numbers.format(it)}") }
    }
}

@Composable
private fun TokenStat(label: String, value: String) {
    Text(
        text = "$label $value",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun rememberReplyTextTokenEstimate(text: String): Int? = key(text) {
    val estimate by produceState<Int?>(initialValue = null) {
        if (text.isNotBlank()) value = withContext(Dispatchers.Default) { TokenEstimator.estimate(text) }
    }
    estimate
}
