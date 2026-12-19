package io.zer0.muse.ui.chat

import android.icu.text.MeasureFormat
import android.icu.text.NumberFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseSpacing
import java.util.Date
import java.util.Locale
import io.zer0.muse.data.primaryLocale

@Composable
fun MessageInfoSheet(msg: UIMessage, onDismiss: () -> Unit) {
    val locale = LocalConfiguration.current.primaryLocale()
    val numbers = remember(locale) { NumberFormat.getIntegerInstance(locale) }
    val timeText = MuseDateFormats.dateTimeShort().format(Date(msg.createdAt))
    val isAssistant = msg.role == MessageRole.ASSISTANT

    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.msg_info_title),
        confirmText = stringResource(R.string.common_close),
        onConfirm = onDismiss,
        dismissText = null,
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.md)) {
                InfoRow(stringResource(R.string.msg_info_time), timeText)
                if (isAssistant) {
                    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                        InfoLabel(stringResource(R.string.msg_info_model))
                        val recordedModel = msg.modelId?.takeIf(String::isNotBlank)
                            ?: stringResource(R.string.msg_info_unknown)
                        SelectionContainer {
                            Text(recordedModel, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    msg.durationMs?.takeIf { it >= 0L }?.let { duration ->
                        InfoRow(stringResource(R.string.msg_info_duration), formatMessageDuration(duration, locale))
                    }

                    val measured = remember(msg) { measuredMessageTokens(msg) }
                    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                        Text(
                            text = stringResource(R.string.msg_info_tokens_title),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        if (measured.isNotEmpty()) {
                            InfoLabel(stringResource(R.string.msg_info_measured))
                            measured.forEach { item -> InfoRow(stringResource(item.label), numbers.format(item.count)) }
                        } else {
                            val replyBody = remember(msg.content) { chatShareBody(msg.content, isUser = false) }
                            if (replyBody.isBlank()) {
                                InfoLabel(stringResource(R.string.msg_info_no_data))
                            } else {
                                InfoLabel(stringResource(R.string.msg_info_estimated))
                                rememberReplyTextTokenEstimate(replyBody)?.let {
                                    InfoRow(stringResource(R.string.msg_info_reply_body), numbers.format(it))
                                }
                            }
                        }
                    }
                }
            }
        },
    )
}

@Composable
private fun InfoLabel(label: String, modifier: Modifier = Modifier) {
    Text(
        text = label,
        modifier = modifier,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        InfoLabel(label, modifier = Modifier.weight(1f))
        Text(
            text = value,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.End,
        )
    }
}

internal data class MessageTokenCount(@StringRes val label: Int, val count: Long)

internal fun measuredMessageTokens(message: UIMessage): List<MessageTokenCount> = buildList {
    val input = message.promptTokens?.takeIf { it >= 0 }
    val output = message.completionTokens?.takeIf { it >= 0 }
    if (input != null) add(MessageTokenCount(R.string.msg_info_prompt, input.toLong()))
    if (output != null) add(MessageTokenCount(R.string.msg_info_completion, output.toLong()))
    // 供应商接口以零表示没有提供可显示的推理和缓存明细。
    message.reasoningTokens?.takeIf { it > 0 }?.let { add(MessageTokenCount(R.string.msg_info_reasoning, it.toLong())) }
    message.cachedTokens?.takeIf { it > 0 }?.let { add(MessageTokenCount(R.string.msg_info_cached, it.toLong())) }
    message.cacheWriteTokens?.takeIf { it > 0 }?.let { add(MessageTokenCount(R.string.msg_info_cache_write, it.toLong())) }
    // 缓存和推理的计数口径因供应商而异。这里只汇总已记录的输入、输出。
    if (input != null && output != null) {
        add(MessageTokenCount(R.string.msg_info_total, input.toLong() + output))
    }
}

private fun formatMessageDuration(ms: Long, locale: Locale): String {
    val numbers = NumberFormat.getInstance(locale).apply { maximumFractionDigits = 1 }
    val format = MeasureFormat.getInstance(locale, MeasureFormat.FormatWidth.SHORT, numbers)
    return when {
        ms < 1_000L -> format.formatMeasures(Measure(ms, MeasureUnit.MILLISECOND))
        ms < 60_000L -> format.formatMeasures(Measure(ms / 1000.0, MeasureUnit.SECOND))
        else -> format.formatMeasures(
            Measure(ms / 60_000L, MeasureUnit.MINUTE),
            Measure(ms / 1_000L % 60, MeasureUnit.SECOND),
        )
    }
}
