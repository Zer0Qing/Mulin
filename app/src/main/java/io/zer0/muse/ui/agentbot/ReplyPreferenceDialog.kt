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
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.MAX_REPLY_PREFERENCE_CHARS
import io.zer0.muse.data.assistant.PreferenceReminderDraft
import io.zer0.muse.data.assistant.PreferenceReminderPromotion
import io.zer0.muse.data.assistant.ReminderRecurrence
import io.zer0.muse.tools.reminder.ReminderStore
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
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

@Composable
internal fun ReplyPreferenceDialog(editor: ReplyPreferenceEditor, onDismiss: () -> Unit, onAttach: (String) -> Unit) {
    var text by remember(editor) { mutableStateOf(editor.initialText) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val zoneId = remember(editor) { TimeZone.getDefault().id }
    val now = remember(text, zoneId) { System.currentTimeMillis() }
    val draft = remember(text, zoneId, editor.scope.assistantId) {
        PreferenceReminderPromotion.createDraftFromPreference(
            sourcePreferenceId = "reply-preference:${editor.scope.assistantId}:${editor.scope.sessionId}",
            assistantId = editor.scope.assistantId,
            preferenceText = text,
            zoneId = zoneId,
        )
    }
    var keepOriginal by remember(editor) { mutableStateOf(true) }
    var committing by remember(editor) { mutableStateOf(false) }
    val needsTime = draft?.needsTimeConfirmation == true
    val nextAt = remember(draft, now, zoneId) {
        draft?.takeUnless { it.needsTimeConfirmation }?.let {
            PreferenceReminderPromotion.nextOccurrenceMillis(it, now, zoneId)
        }
    }
    MuseDialog(
        title = stringResource(R.string.agent_reply_preference_title),
        onDismissRequest = onDismiss,
        confirmText = stringResource(R.string.agent_reply_preference_apply),
        confirmEnabled = text.isNotBlank() && !committing,
        onConfirm = {
            val currentDraft = draft
            val triggerAt = nextAt
            if (currentDraft != null && !currentDraft.needsTimeConfirmation && triggerAt != null) {
                val preference = text.take(MAX_REPLY_PREFERENCE_CHARS)
                val keep = keepOriginal
                committing = true
                scope.launch {
                    val reused = withContext(Dispatchers.IO) {
                        val outcome = ReminderStore(context.applicationContext).armAgreement(
                            title = currentDraft.reminderAction.take(80),
                            message = currentDraft.preferenceText,
                            at = triggerAt,
                            origin = null,
                            replayKey = currentDraft.dedupeKey,
                        )
                        outcome is ReminderStore.AgreementSchedule.Recorded && outcome.reused
                    }
                    MuseToast.show(
                        context.getString(
                            if (reused) R.string.audit11_pref_reminder_reused else R.string.audit11_pref_reminder_committed,
                        ),
                    )
                    committing = false
                    if (keep) onAttach(preference) else onDismiss()
                }
            } else {
                // 时间不明确（例如“周五早点叫我”）只保留为本次回复偏好，不创建提醒也不设闹钟。
                onAttach(text)
            }
        },
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                MuseTextField(
                    value = text,
                    onValueChange = { text = it.take(MAX_REPLY_PREFERENCE_CHARS) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.agent_reply_preference_input)) },
                    minLines = 2,
                    maxLines = 6,
                )
                if (draft != null) {
                    ReminderAgreementPreview(
                        draft = draft,
                        needsTime = needsTime,
                        nextAt = nextAt,
                        keepOriginal = keepOriginal,
                        onToggleKeep = { keepOriginal = !keepOriginal },
                    )
                }
            }
        },
    )
}

@Composable
private fun ReminderAgreementPreview(
    draft: PreferenceReminderDraft,
    needsTime: Boolean,
    nextAt: Long?,
    keepOriginal: Boolean,
    onToggleKeep: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
        Text(stringResource(R.string.audit11_pref_reminder_title), style = MaterialTheme.typography.titleSmall)
        if (needsTime) {
            Text(
                stringResource(R.string.audit11_pref_reminder_time_unclear),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        } else if (nextAt != null) {
            val formatted = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(nextAt))
            Text(
                stringResource(R.string.audit11_pref_reminder_next, formatted),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Text(
            stringResource(R.string.audit11_pref_reminder_repeat, preferenceRecurrenceLabel(draft)),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!needsTime) {
            Text(
                stringResource(R.string.audit11_pref_reminder_source),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            MuseCapsuleButton(
                text = stringResource(
                    if (keepOriginal) R.string.audit11_pref_reminder_keep else R.string.audit11_pref_reminder_archive,
                ),
                onClick = onToggleKeep,
                variant = IosCapsuleButtonVariant.Text,
                fillWidth = false,
                labelMaxLines = 3,
            )
        }
    }
}

@Composable
private fun preferenceRecurrenceLabel(draft: PreferenceReminderDraft): String = when (draft.recurrence) {
    ReminderRecurrence.ONCE -> stringResource(R.string.audit11_pref_reminder_repeat_once)
    ReminderRecurrence.DAILY -> stringResource(R.string.audit11_pref_reminder_repeat_daily)
    ReminderRecurrence.WEEKLY -> {
        val day = draft.dayOfWeek?.getDisplayName(TextStyle.FULL, Locale.getDefault()).orEmpty()
        stringResource(R.string.audit11_pref_reminder_repeat_weekly, day)
    }
}
