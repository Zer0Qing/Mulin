package io.zer0.muse.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.schedule.Ui107WebApproval
import io.zer0.muse.schedule.Ui107WebFeed
import io.zer0.muse.schedule.Ui107WebOutcome
import io.zer0.muse.schedule.Ui107WebScope
import io.zer0.muse.schedule.Ui107WebTopicState
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseSwitch
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private data class WebConfirmation(val approval: Ui107WebApproval, val automatic: Boolean)

@Composable
internal fun Ui107WebTopicAction(spaceId: String, assistantId: String, topicId: String) {
    key(spaceId, assistantId, topicId) { WebTopicAction(Ui107WebScope(spaceId, assistantId, topicId)) }
}

@Composable
private fun WebTopicAction(topic: Ui107WebScope) {
    val context = LocalContext.current
    val feed = remember(context.applicationContext) { Ui107WebFeed.get(context) }
    val topicFlow = remember(feed, topic) { feed.observeTopic(topic) }
    val state by topicFlow.collectAsStateWithLifecycle(initialValue = Ui107WebTopicState())
    val scope = rememberCoroutineScope()
    var confirmation by remember(topic) { mutableStateOf<WebConfirmation?>(null) }
    var busy by remember(topic) { mutableStateOf(false) }
    var outcome by remember(topic) { mutableStateOf<Ui107WebOutcome?>(null) }
    if (!state.authorized) return

    fun runAction(hideSuccess: Boolean, action: suspend () -> Ui107WebOutcome) {
        if (busy) return
        busy = true
        outcome = null
        scope.launch {
            try {
                val result = action()
                outcome = result.takeUnless { hideSuccess && it == Ui107WebOutcome.UPDATED }
            } finally {
                busy = false
            }
        }
    }

    val approval = state.approval
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
        if (approval != null) {
            MuseTextAction(
                text = stringResource(R.string.ui107_webfeed_check_now),
                enabled = !busy,
                onClick = { confirmation = WebConfirmation(approval, automatic = false) },
            )
        } else {
            WebStatus(
                stringResource(if (state.validQuery) R.string.ui107_webfeed_unavailable else R.string.ui107_webfeed_edit_words),
            )
        }
        val automaticLabel = stringResource(R.string.ui107_webfeed_automatic)
        val toggleAutomatic: ((Boolean) -> Unit)? = when {
            busy -> null
            state.automaticEnabled -> { _ -> runAction(hideSuccess = true) { feed.setAutomatic(topic, null) } }
            approval != null && state.automaticAvailable -> { _ -> confirmation = WebConfirmation(approval, automatic = true) }
            else -> null
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            Text(automaticLabel, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            MuseSwitch(
                checked = state.automaticEnabled,
                onCheckedChange = toggleAutomatic,
                contentDescription = automaticLabel,
            )
        }
        if (state.hasAutomaticGrant && !state.automaticEnabled) {
            MuseTextAction(
                text = stringResource(R.string.ui107_webfeed_remove_automatic),
                enabled = !busy,
                onClick = { runAction(hideSuccess = true) { feed.setAutomatic(topic, null) } },
            )
        }
        if (busy) WebStatus(stringResource(R.string.ui107_webfeed_working))
        outcome?.let { WebStatus(stringResource(it.label())) }
    }
    val pending = confirmation ?: return
    val matches = approval != null && approval.binding == pending.approval.binding && approval.grant == pending.approval.grant &&
        approval.config == pending.approval.config && approval.restoreGeneration == pending.approval.restoreGeneration
    if (!matches) return
    MuseDialog(
        title = stringResource(if (pending.automatic) R.string.ui107_webfeed_automatic else R.string.ui107_webfeed_check_now),
        onDismissRequest = { confirmation = null },
        confirmText = stringResource(if (pending.automatic) R.string.ui107_webfeed_enable else R.string.ui107_webfeed_check_now),
        confirmEnabled = !busy && (!pending.automatic || state.automaticAvailable),
        onConfirm = {
            confirmation = null
            runAction(hideSuccess = pending.automatic) {
                if (pending.automatic) feed.setAutomatic(topic, pending.approval) else feed.refresh(pending.approval)
            }
        },
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                Text(
                    stringResource(
                        R.string.ui107_webfeed_send,
                        pending.approval.provider.name,
                        pending.approval.provider.host,
                        pending.approval.query,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    stringResource(if (pending.automatic) R.string.ui107_webfeed_schedule_terms else R.string.ui107_webfeed_once_terms),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    )
}

@Composable
internal fun Ui107WebUpdates(spaceId: String, assistantId: String) =
    Ui107WebUpdates(spaceId, listOf(assistantId))

@Composable
internal fun Ui107WebUpdates(spaceId: String, assistantIds: List<String>) {
    key(spaceId, assistantIds) { WebUpdateList(spaceId, assistantIds) }
}

@Composable
private fun WebUpdateList(spaceId: String, assistantIds: List<String>) {
    val context = LocalContext.current
    val feed = remember(context.applicationContext) { Ui107WebFeed.get(context) }
    val flow = remember(feed, spaceId, assistantIds) { feed.observeCached(spaceId, assistantIds) }
    val updates by flow.collectAsStateWithLifecycle(initialValue = emptyList())
    if (updates.isEmpty()) return

    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current
    val resources = LocalResources.current
    val locale = LocalConfiguration.current.locales[0]
    val date = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }
    val dateTime = remember(locale) { DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withLocale(locale) }
    Column(
        modifier = Modifier.fillMaxWidth().padding(bottom = MuseSpacing.md),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        Text(
            stringResource(R.string.ui107_webfeed_title),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.semantics { heading() },
        )
        updates.forEach { update ->
            val host = update.url.toHttpUrlOrNull()?.host ?: return@forEach
            BriefingRule(MaterialTheme.colorScheme.outlineVariant)
            Text(update.title, style = MaterialTheme.typography.titleMedium)
            Text(update.excerpt, style = MaterialTheme.typography.bodyMedium)
            Text(
                stringResource(
                    R.string.ui107_webfeed_source_dates,
                    host,
                    date.format(LocalDate.parse(update.publishedOn)),
                    dateTime.format(Instant.ofEpochMilli(update.checkedAt).atZone(ZoneId.systemDefault())),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            MuseTextAction(stringResource(R.string.ui107_webfeed_open_source), onClick = {
                scope.launch {
                    if (!feed.canOpen(update)) {
                        MuseToast.show(resources.getString(R.string.ui107_webfeed_source_unavailable))
                        return@launch
                    }
                    try {
                        uriHandler.openUri(update.url)
                    } catch (_: IllegalArgumentException) {
                        Logger.w("Ui107WebFeed", "No browser accepted the public source")
                        MuseToast.show(resources.getString(R.string.ui107_webfeed_source_unavailable))
                    }
                }
            })
        }
    }
}

@Composable
private fun WebStatus(message: String) {
    Text(
        message,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private fun Ui107WebOutcome.label(): Int = when (this) {
    Ui107WebOutcome.UPDATED -> R.string.ui107_webfeed_updated
    Ui107WebOutcome.NO_EVIDENCE -> R.string.ui107_webfeed_empty
    Ui107WebOutcome.ALREADY_CHECKED -> R.string.ui107_webfeed_already
    Ui107WebOutcome.DAILY_LIMIT -> R.string.ui107_webfeed_limit
    Ui107WebOutcome.UNAVAILABLE -> R.string.ui107_webfeed_unavailable
    Ui107WebOutcome.RATE_LIMITED -> R.string.ui107_webfeed_rate_limit
    Ui107WebOutcome.FAILED -> R.string.ui107_webfeed_failed
}
