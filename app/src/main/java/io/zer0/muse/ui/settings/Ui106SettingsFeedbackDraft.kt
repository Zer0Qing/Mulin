package io.zer0.muse.ui.settings

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.util.ShareIntentHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val FEEDBACK_DRAFT_FILE = "settings_feedback_draft"
private const val FEEDBACK_DRAFT_KEY = "draft"
private const val FEEDBACK_DRAFT_LIMIT = 280

@Composable
internal fun Ui106SettingsFeedbackDraft() {
    val context = LocalContext.current
    val prefs = remember(context) {
        context.applicationContext.getSharedPreferences(FEEDBACK_DRAFT_FILE, Context.MODE_PRIVATE)
    }
    var saved by remember(prefs) { mutableStateOf(prefs.getString(FEEDBACK_DRAFT_KEY, "").orEmpty()) }
    var input by rememberSaveable { mutableStateOf("") }
    var editing by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val title = stringResource(R.string.ui106_settings_feedback)
    val shareLabel = stringResource(R.string.ui106_settings_feedback_share)
    CardGroup {
        navigationItem(
            key = "edit_feedback",
            title = title,
            subtitle = if (saved.isBlank()) null else stringResource(R.string.ui106_settings_feedback_saved),
            icon = MuseIcons.edit,
            titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
            onClick = {
                input = saved
                error = false
                editing = true
            },
        )
        if (saved.isNotBlank()) {
            navigationItem(
                key = "share_feedback",
                title = shareLabel,
                titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                onClick = {
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, saved)
                    }
                    ShareIntentHelper.startChooserSafely(context, intent, shareLabel)
                },
            )
        }
    }

    if (editing) {
        val dismiss: () -> Unit = { if (!saving) editing = false }
        val draft = input.trim()
        MuseDialog(
            onDismissRequest = dismiss,
            onDismiss = dismiss,
            title = title,
            content = {
                MuseTextField(
                    value = input,
                    onValueChange = { next ->
                        if (next.length <= FEEDBACK_DRAFT_LIMIT) {
                            input = next
                            error = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !saving,
                    label = { Text(stringResource(R.string.ui106_settings_feedback_prompt)) },
                    supportingText = {
                        Text(
                            when {
                                saving -> stringResource(R.string.ui106_settings_working)
                                error -> stringResource(R.string.settings_fix_save_failed)
                                else -> stringResource(R.string.ui106_settings_feedback_count, input.length, FEEDBACK_DRAFT_LIMIT)
                            },
                        )
                    },
                    isError = error,
                    minLines = 3,
                    maxLines = 5,
                )
            },
            confirmText = stringResource(
                when {
                    draft.isBlank() -> R.string.common_clear
                    else -> R.string.ui106_settings_feedback_save
                },
            ),
            confirmEnabled = !saving && draft != saved,
            onConfirm = {
                saving = true
                scope.launch {
                    val persisted = withContext(Dispatchers.IO) {
                        val edit = prefs.edit()
                        if (draft.isBlank()) edit.remove(FEEDBACK_DRAFT_KEY) else edit.putString(FEEDBACK_DRAFT_KEY, draft)
                        edit.commit()
                    }
                    saving = false
                    if (persisted) {
                        saved = draft
                        editing = false
                    } else {
                        error = true
                    }
                }
            },
        )
    }
}
