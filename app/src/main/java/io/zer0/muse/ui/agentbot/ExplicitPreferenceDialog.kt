package io.zer0.muse.ui.agentbot

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.zer0.memory.runtime.MemoryScopeKey
import io.zer0.muse.R
import io.zer0.muse.data.assistant.PreferenceReminderDraft
import io.zer0.muse.data.assistant.PreferenceReminderPromotion
import io.zer0.muse.data.assistant.ReminderRecurrence
import io.zer0.muse.tools.reminder.ReminderStore
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.theme.MuseSpacing
import java.text.DateFormat
import java.time.format.TextStyle
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class ExplicitPreferenceDraft(
    val scope: MemoryScopeKey,
    val assistantName: String,
    val spaceName: String,
    val originSessionId: String,
    val restoreGeneration: Long,
    val saving: Boolean = false,
    val error: Int? = null,
    val sourceMessageId: String? = null,
    val initialText: String = "",
)

@Composable
internal fun ExplicitPreferenceDialog(draft: ExplicitPreferenceDraft, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by remember(draft.scope, draft.originSessionId, draft.sourceMessageId) { mutableStateOf(draft.initialText) }
    var committing by remember(draft.scope, draft.originSessionId) { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val zoneId = remember(draft.scope) { TimeZone.getDefault().id }
    val reminderDraft = remember(text, zoneId, draft.scope) {
        PreferenceReminderPromotion.createDraftFromPreference(
            sourcePreferenceId = "explicit-preference:${draft.scope.assistantId}:${draft.originSessionId}:${draft.sourceMessageId.orEmpty()}",
            assistantId = draft.scope.assistantId,
            preferenceText = text,
            zoneId = zoneId,
        )
    }
    val reminderAt = remember(reminderDraft, zoneId) {
        reminderDraft?.takeUnless { it.needsTimeConfirmation }?.let {
            PreferenceReminderPromotion.nextOccurrenceMillis(it, System.currentTimeMillis(), zoneId)
        }
    }
    val scopeChanged = draft.error == R.string.agent_about_you_preference_scope_changed
    val sourceChanged = draft.error == R.string.agent_about_you_preference_message_changed
    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.agent_about_you_preference_add),
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                Text(
                    text = stringResource(
                        R.string.agent_about_you_preference_target,
                        draft.assistantName,
                        draft.spaceName,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                MuseTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.agent_about_you_preference_text)) },
                    enabled = !draft.saving && !committing,
                    minLines = 2,
                    maxLines = 6,
                )
                reminderDraft?.let { preview ->
                    ExplicitReminderPreview(preview, reminderAt)
                }
                draft.error?.let {
                    Text(stringResource(it), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmText = stringResource(R.string.common_save),
        confirmEnabled = !draft.saving && !committing && !scopeChanged && !sourceChanged && text.isNotBlank(),
        onConfirm = {
            val currentDraft = reminderDraft
            val triggerAt = reminderAt
            if (currentDraft != null && !currentDraft.needsTimeConfirmation && triggerAt != null) {
                // 只有用户明确确认后才创建约定提醒；时间不明确时只保存偏好，不设闹钟。
                committing = true
                scope.launch {
                    val outcome = withContext(Dispatchers.IO) {
                        ReminderStore(context.applicationContext).armAgreement(
                            title = currentDraft.reminderAction.take(80),
                            message = currentDraft.preferenceText,
                            at = triggerAt,
                            origin = null,
                            replayKey = currentDraft.dedupeKey,
                        )
                    }
                    val reused = outcome is ReminderStore.AgreementSchedule.Recorded && outcome.reused
                    MuseToast.show(
                        context.getString(
                            if (reused) R.string.audit11_pref_reminder_reused else R.string.audit11_pref_reminder_committed,
                        ),
                    )
                    committing = false
                    onSave(text)
                }
            } else {
                onSave(text)
            }
        },
    )
}

@Composable
private fun ExplicitReminderPreview(draft: PreferenceReminderDraft, nextAt: Long?) {
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
        Text(stringResource(R.string.audit11_pref_reminder_title), style = MaterialTheme.typography.titleSmall)
        if (draft.needsTimeConfirmation) {
            Text(
                stringResource(R.string.audit11_pref_reminder_time_unclear),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        } else if (nextAt != null) {
            val formatted = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(nextAt))
            Text(stringResource(R.string.audit11_pref_reminder_next, formatted), style = MaterialTheme.typography.bodyMedium)
        }
        Text(
            stringResource(R.string.audit11_pref_reminder_repeat, explicitRecurrenceLabel(draft)),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!draft.needsTimeConfirmation) {
            Text(
                stringResource(R.string.finish_i_h07_preview_revoked),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun explicitRecurrenceLabel(draft: PreferenceReminderDraft): String = when (draft.recurrence) {
    ReminderRecurrence.ONCE -> stringResource(R.string.audit11_pref_reminder_repeat_once)
    ReminderRecurrence.DAILY -> stringResource(R.string.audit11_pref_reminder_repeat_daily)
    ReminderRecurrence.WEEKLY -> {
        val day = draft.dayOfWeek?.getDisplayName(TextStyle.FULL, Locale.getDefault()).orEmpty()
        stringResource(R.string.audit11_pref_reminder_repeat_weekly, day)
    }
}
