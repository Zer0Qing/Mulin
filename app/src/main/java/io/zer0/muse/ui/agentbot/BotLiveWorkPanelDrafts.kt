package io.zer0.muse.ui.agentbot

import android.content.Context
import android.content.Intent
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.BotLiveWorkClick
import io.zer0.muse.data.agentbot.BotLiveWorkDraft
import io.zer0.muse.data.agentbot.BotLiveWorkFence
import io.zer0.muse.data.agentbot.BotLiveWorkGate
import io.zer0.muse.data.agentbot.BotLiveWorkHandoff
import io.zer0.muse.data.agentbot.botLiveWorkAttempt
import io.zer0.muse.data.agentbot.editorIntent
import io.zer0.muse.data.agentbot.openBotLiveWorkEditor
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.theme.MuseSpacing
import java.time.ZoneId
import java.util.Date
import java.util.TimeZone
import kotlinx.coroutines.launch

internal enum class BotLiveWorkDraftKind { FORM, MAIL, CALENDAR }

@Composable
internal fun BotLiveWorkDraftPanel(
    kind: BotLiveWorkDraftKind,
    fence: BotLiveWorkFence,
    gate: BotLiveWorkGate,
    enabled: Boolean,
    editorAvailable: Boolean = true,
    handoff: (Context, Intent) -> BotLiveWorkHandoff = ::openBotLiveWorkEditor,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var formFields by remember { mutableStateOf(listOf(BotLiveWorkDraft.Form.Field())) }
    var title by remember { mutableStateOf("") }
    var recipient by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }
    var location by remember { mutableStateOf("") }
    var begin by remember { mutableStateOf("") }
    var end by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<BotLiveWorkDraft?>(null) }
    var click by remember { mutableStateOf<BotLiveWorkClick<BotLiveWorkDraft>?>(null) }
    var notice by remember { mutableStateOf<Int?>(null) }
    var running by remember { mutableStateOf(false) }
    LaunchedEffect(enabled) {
        if (!enabled) click = null
    }
    fun edited() {
        preview = null
        click = null
        notice = null
    }

    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
        val canEdit = enabled && !running
        if (kind == BotLiveWorkDraftKind.MAIL) {
            BotLiveWorkField(R.string.bot_live_work_recipient, recipient, canEdit, "bot_live_work_recipient") {
                recipient = it.take(254)
                edited()
            }
        }
        BotLiveWorkField(
            if (kind == BotLiveWorkDraftKind.MAIL) R.string.bot_live_work_subject else R.string.bot_live_work_name,
            title,
            canEdit,
            "bot_live_work_draft_title",
        ) {
            title = it.take(200)
            edited()
        }
        when (kind) {
            BotLiveWorkDraftKind.FORM -> {
                formFields.forEachIndexed { index, field ->
                    BotLiveWorkField(R.string.bot_live_work_field, field.name, canEdit, "bot_live_work_field_$index") {
                        val updated = field.copy(name = it.take(120))
                        formFields = formFields.toMutableList().apply { set(index, updated) }
                        edited()
                    }
                    BotLiveWorkField(
                        R.string.bot_live_work_value,
                        field.value,
                        canEdit,
                        "bot_live_work_field_value_$index",
                        singleLine = false,
                    ) {
                        val updated = field.copy(value = it.take(1_000))
                        formFields = formFields.toMutableList().apply { set(index, updated) }
                        edited()
                    }
                }
                if (formFields.size < 6) {
                    BotLiveWorkButton(
                        stringResource(R.string.bot_live_work_add_field),
                        "bot_live_work_add_field",
                        canEdit,
                    ) {
                        formFields = formFields + BotLiveWorkDraft.Form.Field()
                        edited()
                    }
                }
            }
            BotLiveWorkDraftKind.MAIL -> BotLiveWorkField(
                R.string.bot_live_work_body,
                body,
                canEdit,
                "bot_live_work_body",
                singleLine = false,
            ) {
                body = it.take(8_000)
                edited()
            }
            BotLiveWorkDraftKind.CALENDAR -> {
                BotLiveWorkField(
                    R.string.bot_live_work_starts,
                    begin,
                    canEdit,
                    "bot_live_work_start",
                    placeholder = "2026-12-20 09:00",
                ) {
                    begin = it.take(25)
                    edited()
                }
                BotLiveWorkField(
                    R.string.bot_live_work_ends,
                    end,
                    canEdit,
                    "bot_live_work_end",
                    placeholder = "2026-12-20 10:00",
                ) {
                    end = it.take(25)
                    edited()
                }
                BotLiveWorkField(R.string.bot_live_work_location, location, canEdit, "bot_live_work_location") {
                    location = it.take(300)
                    edited()
                }
            }
        }
        BotLiveWorkButton(
            stringResource(R.string.bot_live_work_prepare),
            "bot_live_work_prepare_draft",
            canEdit && title.isNotBlank(),
        ) {
            val candidate = when (kind) {
                BotLiveWorkDraftKind.FORM -> BotLiveWorkDraft.Form(
                    title.trim(),
                    formFields.filter { it.name.isNotBlank() },
                ).takeIf { it.fields.isNotEmpty() && formFields.none { field -> field.name.isBlank() && field.value.isNotBlank() } }
                BotLiveWorkDraftKind.MAIL -> BotLiveWorkDraft.Mail(recipient.trim(), title.trim(), body)
                    .takeIf(BotLiveWorkDraft.Mail::isValid)
                BotLiveWorkDraftKind.CALENDAR -> BotLiveWorkDraft.Calendar.preview(title, location, begin, end, ZoneId.systemDefault())
            }
            if (candidate == null) {
                notice = when (kind) {
                    BotLiveWorkDraftKind.FORM -> R.string.bot_live_work_bad_form
                    BotLiveWorkDraftKind.MAIL -> R.string.bot_live_work_bad_mail
                    BotLiveWorkDraftKind.CALENDAR -> R.string.bot_live_work_bad_time
                }
            } else {
                running = true
                scope.launch {
                    try {
                        if (botLiveWorkAttempt({ false }) { gate.current() }) {
                            preview = candidate
                            click = BotLiveWorkClick(fence, candidate)
                            notice = null
                        } else {
                            notice = R.string.bot_live_work_locked
                        }
                    } finally {
                        running = false
                    }
                }
            }
        }
        if (running) MuseSpinner()
        preview?.let { draft ->
            Ui106BotDeskSurface {
                Column(
                    Modifier.padding(MuseSpacing.md),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    BotLiveWorkNote(R.string.bot_live_work_draft_preview)
                    BotLiveDraftReadout(draft)
                }
            }
            if (draft is BotLiveWorkDraft.Form) {
                BotLiveWorkNote(R.string.bot_live_work_form_manual)
            } else if (!editorAvailable) {
                BotLiveWorkNote(R.string.bot_live_work_no_editor)
            } else {
                BotLiveWorkButton(
                    stringResource(
                        if (draft is BotLiveWorkDraft.Mail) {
                            R.string.bot_live_work_open_mail
                        } else {
                            R.string.bot_live_work_open_calendar
                        },
                    ),
                    "bot_live_work_open_editor",
                    canEdit && click != null,
                ) {
                    val approval = click ?: return@BotLiveWorkButton
                    click = null
                    running = true
                    scope.launch {
                        try {
                            notice = botLiveWorkAttempt({ R.string.bot_live_work_no_editor }) {
                                var feedback = R.string.bot_live_work_locked
                                gate.useClick(approval) { accepted ->
                                    val intent = when (accepted) {
                                        is BotLiveWorkDraft.Form -> return@useClick
                                        is BotLiveWorkDraft.Mail -> accepted.editorIntent()
                                        is BotLiveWorkDraft.Calendar -> accepted.editorIntent(context)
                                    }
                                    feedback = when (handoff(context, intent)) {
                                        BotLiveWorkHandoff.OPENED_UNCONFIRMED -> if (accepted is BotLiveWorkDraft.Mail) {
                                            R.string.bot_live_work_mail_unknown
                                        } else {
                                            R.string.bot_live_work_calendar_unknown
                                        }
                                        BotLiveWorkHandoff.NO_EDITOR -> R.string.bot_live_work_no_editor
                                    }
                                }
                                feedback
                            }
                        } finally {
                            running = false
                        }
                    }
                }
            }
        }
        notice?.let { BotLiveWorkNote(it) }
    }
}

@Composable
private fun BotLiveDraftReadout(draft: BotLiveWorkDraft) {
    val context = LocalContext.current
    SelectionContainer {
        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
            when (draft) {
                is BotLiveWorkDraft.Form -> {
                    BotLiveWorkText(draft.title)
                    draft.fields.forEach { field ->
                        BotLiveWorkText(
                            stringResource(
                                R.string.bot_live_work_field_pair,
                                field.name,
                                field.value.ifBlank { stringResource(R.string.bot_live_work_field_blank) },
                            ),
                        )
                    }
                }
                is BotLiveWorkDraft.Mail -> {
                    BotLiveWorkText(
                        stringResource(
                            R.string.bot_live_work_field_pair,
                            stringResource(R.string.bot_live_work_recipient),
                            draft.recipient,
                        ),
                    )
                    BotLiveWorkText(draft.subject)
                    BotLiveWorkText(draft.body)
                }
                is BotLiveWorkDraft.Calendar -> {
                    val date = DateFormat.getDateFormat(context).apply { timeZone = TimeZone.getTimeZone(draft.zone.id) }
                    val time = DateFormat.getTimeFormat(context).apply { timeZone = TimeZone.getTimeZone(draft.zone.id) }
                    val start = Date(draft.startMillis)
                    val end = Date(draft.endMillis)
                    BotLiveWorkText(draft.title)
                    BotLiveWorkText(
                        stringResource(
                            R.string.bot_live_work_calendar_span,
                            date.format(start),
                            time.format(start),
                            date.format(end),
                            time.format(end),
                            draft.zone.id,
                        ),
                    )
                    if (draft.location.isNotBlank()) BotLiveWorkText(draft.location)
                }
            }
        }
    }
}
