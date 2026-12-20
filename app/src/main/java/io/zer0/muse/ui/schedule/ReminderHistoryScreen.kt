package io.zer0.muse.ui.schedule

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.tools.reminder.ReminderStore
import io.zer0.muse.tools.reminder.reminderStatusLabel
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ReminderHistoryScreen(selectedId: String?, onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember(context) { ReminderStore(context.applicationContext) }
    val scope = rememberCoroutineScope()
    val revoking = remember(store) { mutableStateMapOf<String, Boolean>() }
    val reminders by remember(store) { store.observeAgreementHistory() }
        .collectAsStateWithLifecycle(initialValue = null)
    val ordered = remember(reminders, selectedId) {
        reminders?.getOrNull()?.sortedByDescending { it.id == selectedId }
    }
    MusePageScaffold(topBar = {
        MuseTopBar(title = stringResource(R.string.reminder_history_title), onBack = onBack)
    }) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(MusePaddings.screen),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            if (reminders?.isFailure == true) {
                item { Text(stringResource(R.string.notes_reminder_file_error)) }
            } else if (ordered == null) {
                item { MuseSpinner() }
            } else if (ordered.isEmpty()) {
                item { Text(stringResource(R.string.tool_reminder_list_empty)) }
            } else {
                items(ordered, key = { it.id }) { reminder ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                    ) {
                        Column(
                            modifier = Modifier.padding(MusePaddings.cardInner),
                            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                        ) {
                            Text(reminder.title, style = MaterialTheme.typography.titleSmall)
                            if (reminder.message != reminder.title && reminder.message.isNotBlank()) Text(reminder.message)
                            Text(MuseDateFormats.format(MuseDateFormats.DATE_TIME_FULL_SEC, reminder.triggerAtMillis))
                            Text(stringResource(reminder.reminderStatusLabel()), style = MaterialTheme.typography.labelMedium)
                            if (reminder.agreement && !reminder.cancelled) {
                                val pending = revoking[reminder.id] == true
                                MuseTextAction(
                                    text = stringResource(if (pending) R.string.account_loading else R.string.finish_i_h07_revoke),
                                    enabled = !pending,
                                    onClick = revoke@{
                                        if (revoking[reminder.id] == true) return@revoke
                                        revoking[reminder.id] = true
                                        scope.launch {
                                            val revoked = try {
                                                withContext(Dispatchers.IO) { store.revokeAgreement(reminder.id) }
                                            } catch (cancelled: CancellationException) {
                                                throw cancelled
                                            } catch (failure: Exception) {
                                                Logger.w("ReminderHistory", "Revoke failed: " + failure.javaClass.simpleName)
                                                false
                                            }
                                            if (revoked) {
                                                MuseToast.show(context.getString(R.string.finish_i_h07_revoked))
                                            } else {
                                                revoking[reminder.id] = false
                                            }
                                        }
                                    },
                                )
                                if (revoking[reminder.id] == false) {
                                    Text(stringResource(R.string.finish_i_h07_revoke_failed), color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
