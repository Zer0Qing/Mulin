package io.zer0.muse.data.agentbot

import android.content.Context
import android.content.Intent
import android.net.Uri
import io.zer0.muse.quicktask.QuickTaskDraft
import io.zer0.muse.quicktask.QuickTaskPlatform
import io.zer0.muse.ui.common.findActivity
import io.zer0.muse.util.ShareIntentHelper

internal fun botLiveWorkMailIntent(): Intent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))

internal fun BotLiveWorkDraft.Mail.editorIntent(): Intent =
    Intent(Intent.ACTION_SENDTO, Uri.fromParts("mailto", recipient.trim(), null)).apply {
        putExtra(Intent.EXTRA_EMAIL, arrayOf(recipient.trim()))
        putExtra(Intent.EXTRA_SUBJECT, subject)
        putExtra(Intent.EXTRA_TEXT, body)
    }

internal fun BotLiveWorkDraft.Calendar.editorIntent(context: Context): Intent = QuickTaskPlatform(context).calendarEditor(
    QuickTaskDraft(title = title, location = location),
    startMillis,
    endMillis,
)

internal enum class BotLiveWorkHandoff { OPENED_UNCONFIRMED, NO_EDITOR }

internal fun openBotLiveWorkEditor(context: Context, intent: Intent): BotLiveWorkHandoff =
    botLiveWorkAttempt(onFailure = { BotLiveWorkHandoff.NO_EDITOR }) {
        val activity = context.findActivity() ?: return@botLiveWorkAttempt BotLiveWorkHandoff.NO_EDITOR
        if (activity.isFinishing || activity.isDestroyed) return@botLiveWorkAttempt BotLiveWorkHandoff.NO_EDITOR
        val opened = if (intent.action == Intent.ACTION_SENDTO) {
            ShareIntentHelper.tryStartChooser(activity, intent, null)
        } else {
            activity.startActivity(intent)
            true
        }
        if (opened) BotLiveWorkHandoff.OPENED_UNCONFIRMED else BotLiveWorkHandoff.NO_EDITOR
    }
