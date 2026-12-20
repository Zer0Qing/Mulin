package io.zer0.muse.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.common.Logger
import io.zer0.common.Result
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseProgressBar
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import java.text.NumberFormat
import io.zer0.muse.data.primaryLocale

internal data class TokenCountSnapshot(
    val inputTokens: Int,
    val contextTokens: Int,
    val contextWindow: Int?,
    val modelName: String?,
) {
    val usedTokens: Long get() = contextTokens.toLong() + inputTokens
    val remainingTokens: Long? get() = contextWindow?.let { (it - usedTokens).coerceAtLeast(0L) }
}

@Composable
internal fun ContextUsageControl(calculate: suspend () -> TokenCountSnapshot?, modifier: Modifier = Modifier) {
    var showDetails by remember { mutableStateOf(false) }
    MuseCapsuleButton(
        text = stringResource(R.string.chat_token_usage),
        onClick = { showDetails = true },
        modifier = modifier,
        leadingIcon = MuseIcons.gauge,
        fillWidth = false,
        variant = IosCapsuleButtonVariant.Text,
    )
    if (showDetails) TokenCountMenu(calculate = calculate, onDismissRequest = { showDetails = false })
}

@Composable
private fun TokenCountMenu(calculate: suspend () -> TokenCountSnapshot?, onDismissRequest: () -> Unit) {
    var attempt by remember { mutableIntStateOf(0) }
    val result by produceState<Result<TokenCountSnapshot?>?>(initialValue = null, attempt) {
        value = null
        value = resultOf { calculate() }.onError { _, cause ->
            Logger.w("ChatContext", "Could not estimate the chat context: " + cause?.javaClass?.simpleName)
        }
    }
    val snapshot = result?.getOrNull()
    MuseBottomSheet(onDismissRequest = onDismissRequest) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
        ) {
            Text(stringResource(R.string.chat_token_menu_title), style = MaterialTheme.typography.titleMedium)
            when {
                snapshot != null -> ContextUsageDetails(snapshot)
                result == null -> Text(stringResource(R.string.chat_token_calculating), style = MaterialTheme.typography.bodyMedium)
                else -> {
                    Text(stringResource(R.string.common_load_failed), style = MaterialTheme.typography.bodyMedium)
                    MuseCapsuleButton(
                        text = stringResource(R.string.common_retry),
                        onClick = { attempt++ },
                        variant = IosCapsuleButtonVariant.Secondary,
                    )
                }
            }
        }
    }
}

@Composable
private fun ContextUsageDetails(snapshot: TokenCountSnapshot) {
    val locale = LocalConfiguration.current.primaryLocale()
    val number = remember(locale) { NumberFormat.getIntegerInstance(locale) }
    val percent = remember(locale) { NumberFormat.getPercentInstance(locale) }

    snapshot.modelName?.let { name -> TokenRow(stringResource(R.string.msg_info_model), name) }
    TokenRow(stringResource(R.string.chat_token_history), number.format(snapshot.contextTokens))
    TokenRow(stringResource(R.string.chat_token_input), number.format(snapshot.inputTokens))
    val window = snapshot.contextWindow
    if (window != null) {
        TokenRow(stringResource(R.string.chat_token_context_window), number.format(window))
        val ratio = snapshot.usedTokens.toDouble() / window
        TokenRow(stringResource(R.string.chat_token_usage), percent.format(ratio))
        MuseProgressBar(
            progress = ratio.toFloat().coerceIn(0f, 1f),
            modifier = Modifier.fillMaxWidth().height(MuseSpacing.sm).clip(MuseShapes.medium),
            color = when {
                ratio >= 0.9 -> MaterialTheme.colorScheme.error
                ratio >= 0.7 -> MaterialTheme.colorScheme.tertiary
                else -> MaterialTheme.colorScheme.primary
            },
            trackColor = MaterialTheme.colorScheme.surfaceVariant,
        )
        snapshot.remainingTokens?.let { remaining ->
            TokenRow(stringResource(R.string.chat_token_remaining), number.format(remaining))
        }
    } else {
        TokenRow(stringResource(R.string.chat_token_context_window), stringResource(R.string.msg_info_unknown))
    }
    Text(
        text = stringResource(R.string.chat_token_disclaimer),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun TokenRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md)) {
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = value,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.End,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
