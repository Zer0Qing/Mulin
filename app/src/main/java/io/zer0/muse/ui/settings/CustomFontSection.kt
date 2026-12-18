package io.zer0.muse.ui.settings

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.AppearanceSettingsStore
import io.zer0.muse.data.CustomFontDraft
import io.zer0.muse.data.CustomFontReference
import io.zer0.muse.data.CustomFontStore
import io.zer0.muse.data.FontImportIssue
import io.zer0.muse.data.FontPreparation
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.rememberLoadedCustomFont
import io.zer0.muse.util.launchSafely
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

internal data class FontSelection(val previous: CustomFontReference?, val generation: Long)
internal data class FontPreview(val selection: FontSelection, val draft: CustomFontDraft)

internal class CustomFontEditorState : ViewModel() {
    private var pending by mutableStateOf<FontSelection?>(null)
    var preparing by mutableStateOf(false)
        private set
    var saving by mutableStateOf(false)
        private set
    var preview by mutableStateOf<FontPreview?>(null)
        private set
    var issue by mutableStateOf<FontImportIssue?>(null)
        private set

    val busy get() = pending != null || preparing || saving || preview != null

    fun pick(previous: CustomFontReference?, launch: () -> Boolean) {
        if (busy) return
        issue = null
        pending = FontSelection(previous, ProcessWriteGate.generation)
        if (!launch()) pending = null
    }

    fun received(context: Context, uri: Uri?) {
        val selection = pending ?: return
        pending = null
        if (uri == null) return
        val app = context.applicationContext
        preparing = true
        viewModelScope.launch {
            var unclaimedFile: File? = null
            try {
                val result = withContext(Dispatchers.IO) {
                    CustomFontStore.prepare(app, uri).also { result ->
                        if (result is FontPreparation.Ready) unclaimedFile = result.draft.file
                    }
                }
                when (result) {
                    is FontPreparation.Ready -> {
                        preview = FontPreview(selection, result.draft)
                        unclaimedFile = null
                    }
                    is FontPreparation.Rejected -> issue = result.issue
                }
            } finally {
                unclaimedFile?.let(CustomFontStore::remove)
                preparing = false
            }
        }
    }

    fun dismiss() {
        if (saving) return
        preview?.draft?.file?.let(CustomFontStore::remove)
        preview = null
        issue = null
    }

    fun usePreview(context: Context, settings: AppearanceSettingsStore) {
        val selected = preview ?: return
        if (saving) return
        applyFont(context, settings, selected.selection, selected.draft)
    }

    fun reset(context: Context, settings: AppearanceSettingsStore, previous: CustomFontReference) {
        if (busy) return
        applyFont(context, settings, FontSelection(previous, ProcessWriteGate.generation), draft = null)
    }

    private fun applyFont(context: Context, settings: AppearanceSettingsStore, selection: FontSelection, draft: CustomFontDraft?) {
        val app = context.applicationContext
        saving = true
        issue = null
        viewModelScope.launch {
            try {
                val result = withContext(NonCancellable + Dispatchers.IO) { save(app, settings, selection, draft) }
                if (result != FontImportIssue.SAVE_FAILED) {
                    draft?.file?.let(CustomFontStore::remove)
                    preview = null
                }
                issue = result
            } finally {
                if (!isActive) draft?.file?.let(CustomFontStore::remove)
                saving = false
            }
        }
    }

    private suspend fun save(
        context: Context,
        settings: AppearanceSettingsStore,
        selection: FontSelection,
        draft: CustomFontDraft?,
    ): FontImportIssue? {
        var published: File? = null
        var committed = false
        try {
            val replacement = draft?.let {
                val file = CustomFontStore.publish(context, it)
                published = file
                CustomFontReference(file.absolutePath, it.displayName)
            }
            committed = settings.replaceCustomFont(selection.previous, replacement, selection.generation)
            if (!committed) return FontImportIssue.CHANGED
            if (!ProcessWriteGate.restoring && ProcessWriteGate.generation == selection.generation) {
                selection.previous?.let { CustomFontStore.discardPrevious(context, it) }
            }
            return null
        } catch (error: IOException) {
            Logger.w("CustomFont", "Could not save the selected font", error)
            return FontImportIssue.SAVE_FAILED
        } catch (error: SecurityException) {
            Logger.w("CustomFont", "Could not write the selected font", error)
            return FontImportIssue.SAVE_FAILED
        } finally {
            if (!committed) published?.let(CustomFontStore::remove)
        }
    }

    override fun onCleared() {
        if (!saving) preview?.draft?.file?.let(CustomFontStore::remove)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CustomFontSection(settings: AppearanceSettingsStore) {
    val context = LocalContext.current
    val reference by settings.customFontFlow.collectAsStateWithLifecycle(initialValue = null)
    val active = reference
    val loaded = rememberLoadedCustomFont(active)?.takeIf { it.reference == active }
    val state = viewModel<CustomFontEditorState>()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> state.received(context, uri) }
    val defaultName = stringResource(R.string.settings_font_body_default)
    val unknownName = stringResource(R.string.settings_font_custom_name)
    val failedName = stringResource(R.string.settings_font_unavailable)
    val pickerFailure = stringResource(R.string.settings_font_open_picker_failed)
    val currentName = when {
        active == null -> defaultName
        loaded != null && loaded.family == null -> failedName
        else -> active.displayName ?: unknownName
    }

    CardGroup(
        title = { Text(stringResource(R.string.settings_font_section_title)) },
        modifier = Modifier.padding(top = MusePaddings.cardGap),
    ) {
        item(
            key = "custom_font_current",
            headlineContent = { Text(stringResource(R.string.settings_font_body_label)) },
            supportingContent = { Text(currentName, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        )
        content(key = "custom_font_actions") {
            Column(
                modifier = Modifier.padding(MusePaddings.cardInner),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                Text(
                    stringResource(R.string.settings_font_types_and_limit, CustomFontStore.MAX_MIB),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    MuseCapsuleButton(
                        text = stringResource(if (active == null) R.string.settings_font_import else R.string.settings_font_replace),
                        onClick = {
                            state.pick(active) { picker.launchSafely(fontMimeTypes(), context, pickerFailure) }
                        },
                        enabled = !state.busy,
                        loading = state.preparing,
                        fillWidth = false,
                        variant = IosCapsuleButtonVariant.Secondary,
                    )
                    if (active != null) {
                        MuseCapsuleButton(
                            text = stringResource(R.string.settings_font_clear),
                            onClick = { state.reset(context, settings, active) },
                            enabled = !state.busy,
                            fillWidth = false,
                            variant = IosCapsuleButtonVariant.Text,
                        )
                    }
                }
                if (state.preview == null) state.issue?.let { Text(fontIssueText(it), color = MaterialTheme.colorScheme.error) }
            }
        }
    }

    state.preview?.let { selected ->
        MuseDialog(
            title = stringResource(R.string.settings_font_preview_title),
            onDismissRequest = state::dismiss,
            confirmText = stringResource(R.string.settings_font_apply),
            onConfirm = { state.usePreview(context, settings) },
            confirmEnabled = !state.saving,
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.md)) {
                    Text(
                        selected.draft.displayName ?: unknownName,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        stringResource(R.string.settings_font_preview_sample),
                        style = MaterialTheme.typography.titleLarge.copy(fontFamily = selected.draft.family),
                    )
                    Text(
                        stringResource(R.string.settings_theme_font_preview_body),
                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = selected.draft.family),
                    )
                    state.issue?.let { Text(fontIssueText(it), color = MaterialTheme.colorScheme.error) }
                }
            },
        )
    }
}

private fun fontMimeTypes() = arrayOf(
    "font/*",
    "application/octet-stream",
    "application/x-font-ttf",
    "application/x-font-opentype",
    "application/font-sfnt",
    "application/vnd.ms-opentype",
)

@Composable
private fun fontIssueText(issue: FontImportIssue): String = when (issue) {
    FontImportIssue.UNSUPPORTED -> stringResource(R.string.settings_font_import_failed)
    FontImportIssue.TOO_LARGE -> stringResource(R.string.settings_font_too_large, CustomFontStore.MAX_MIB)
    FontImportIssue.UNREADABLE -> stringResource(R.string.settings_font_unreadable)
    FontImportIssue.SAVE_FAILED -> stringResource(R.string.settings_appearance_save_failed)
    FontImportIssue.CHANGED -> stringResource(R.string.settings_font_changed)
}
