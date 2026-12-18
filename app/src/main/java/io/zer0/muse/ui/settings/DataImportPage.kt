package io.zer0.muse.ui.settings

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewModelScope
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.audit.AuditLogger
import io.zer0.muse.data.audit.Ui107DataAuditActions
import io.zer0.muse.data.`import`.ConversationImportFormat
import io.zer0.muse.data.`import`.ConversationImportOutcome
import io.zer0.muse.data.`import`.ConversationImportPolicy
import io.zer0.muse.data.`import`.ConversationImportPreview
import io.zer0.muse.data.`import`.ImportResult
import io.zer0.muse.data.`import`.ThirdPartyImportReview
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.importer.ConfigImporter
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSettingsSizes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.util.launchSafely
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
fun SettingsDataImportPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val settings: SettingsRepository = koinInject()
    val assistants: AssistantRepository = koinInject()
    val sessions: SessionRepository = koinInject()
    val database: MuseDb = koinInject()
    val configs: ConfigImporter = koinInject()
    val audit: AuditLogger = koinInject()
    val controller = viewModel {
        ImportPageController(ThirdPartyImportReview(context.applicationContext, settings, assistants, sessions, database, configs), audit)
    }
    val state = controller.state
    val feedback = rememberSettingsFeedback(state::class)
    var pendingSource by rememberSaveable { mutableStateOf(ImportSource.Auto) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) controller.read(uri)
    }
    val chooseAnotherFile: () -> Unit = { picker.launchSafely(pendingSource.mimeTypes.toTypedArray(), context) }
    val back = {
        if (state == ImportPageState.Sources) onBack() else controller.reset()
    }
    BackHandler(enabled = state != ImportPageState.Sources, onBack = back)
    key(state::class) {
        when (state) {
            ImportPageState.Sources -> ImportSources(onBack, pendingSource) { source ->
                pendingSource = source
                picker.launchSafely(source.mimeTypes.toTypedArray(), context)
            }
            ImportPageState.Reading -> ImportProgress(R.string.ui107_importdata_reading, feedback, back)
            ImportPageState.Writing -> ImportProgress(R.string.settings_importing, feedback, null)
            ImportPageState.Failed -> SettingsSubPageScaffold(
                title = stringResource(R.string.settings_import_page_title),
                onBack = back,
            ) {
                item {
                    CardGroup {
                        content {
                            Text(
                                stringResource(R.string.ui107_importdata_retry),
                                modifier = Modifier.settingsFeedback(feedback, MaterialTheme.colorScheme.error)
                                    .padding(MusePaddings.cardInner)
                                    .semantics { liveRegion = LiveRegionMode.Polite },
                            )
                        }
                    }
                }
                item {
                    MuseCapsuleButton(
                        stringResource(R.string.import_review_choose_another),
                        chooseAnotherFile,
                        labelMaxLines = Int.MAX_VALUE,
                    )
                }
            }
            is ImportPageState.Review -> key(state.revision) {
                ImportPreview(state.preview, pendingSource, state.changed, back, chooseAnotherFile, controller::confirm)
            }
            is ImportPageState.Complete -> ImportReport(state.outcome, feedback, back)
        }
    }
}

private sealed interface ImportPageState {
    data object Sources : ImportPageState
    data object Reading : ImportPageState
    data object Writing : ImportPageState
    data object Failed : ImportPageState
    data class Review(val preview: ConversationImportPreview, val changed: Boolean, val revision: Int) : ImportPageState
    data class Complete(val outcome: ConversationImportOutcome.Finished) : ImportPageState
}

private class ImportPageController(
    private val importer: ThirdPartyImportReview,
    private val audit: AuditLogger,
) : ViewModel() {
    var state by mutableStateOf<ImportPageState>(ImportPageState.Sources)
        private set
    private var task: Job? = null
    private var revision = 0

    fun reset() {
        if (state == ImportPageState.Writing) return
        task?.cancel()
        state = ImportPageState.Sources
    }

    fun read(uri: Uri) {
        if (state == ImportPageState.Reading || state == ImportPageState.Writing || state is ImportPageState.Complete) return
        state = ImportPageState.Reading
        task = viewModelScope.launch {
            try {
                showPreview(importer.preview(uri), changed = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w("DataImportPage", "Could not preview selected document (${error.javaClass.simpleName})")
                audit.log(category = "user_action", action = Ui107DataAuditActions.IMPORT_PREVIEW, success = false)
                state = ImportPageState.Failed
            }
        }
    }

    private fun showPreview(preview: ConversationImportPreview, changed: Boolean) {
        audit.log(
            category = "user_action",
            action = Ui107DataAuditActions.IMPORT_PREVIEW,
            detail = mapOf(
                "sessions" to preview.rows.size,
                "configuration_available" to preview.hasConfiguration,
                "issues" to preview.diagnostics.errors.size,
            ),
            success = preview.digest.isNotEmpty() && (preview.formats.isNotEmpty() || preview.hasConfiguration) &&
                preview.diagnostics.errors.isEmpty() && !preview.diagnostics.rikkaHubHistoryNotImported,
        )
        state = ImportPageState.Review(preview, changed = changed, revision = ++revision)
    }

    fun confirm(selected: Set<String>, policy: ConversationImportPolicy, configuration: Boolean, copyTitle: (String, Int) -> String) {
        val review = state as? ImportPageState.Review ?: return
        state = ImportPageState.Writing
        task = viewModelScope.launch {
            try {
                when (val outcome = importer.execute(review.preview, selected, policy, configuration, copyTitle)) {
                    is ConversationImportOutcome.Changed -> showPreview(outcome.preview, changed = true)
                    is ConversationImportOutcome.Finished -> {
                        val providerResult = outcome.providerResult
                        val emptyProviderImport = providerResult?.let { it.imported == 0 && it.skipped == 0 } == true
                        audit.log(
                            category = "user_action",
                            action = Ui107DataAuditActions.IMPORT_APPLY,
                            detail = mapOf(
                                "sessions" to outcome.sessions,
                                "messages" to outcome.messages,
                                "copies" to outcome.copies,
                                "skipped" to outcome.skipped,
                                "providers" to (outcome.diagnostics.providersImported + (providerResult?.imported ?: 0)),
                                "assistants" to outcome.diagnostics.assistantsImported,
                                "issues" to outcome.diagnostics.errors.size,
                            ),
                            success = outcome.diagnostics.errors.isEmpty() &&
                                !outcome.diagnostics.rikkaHubHistoryNotImported && !emptyProviderImport,
                        )
                        state = ImportPageState.Complete(outcome)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w("DataImportPage", "Third-party import could not be committed (${error.javaClass.simpleName})")
                audit.log(category = "user_action", action = Ui107DataAuditActions.IMPORT_APPLY, success = false)
                state = ImportPageState.Failed
            }
        }
    }
}

internal enum class ImportSource(val title: String, val steps: List<Int>, val mimeTypes: List<String>) {
    Auto("", emptyList(), listOf("*/*")),
    ChatGpt("ChatGPT", listOf(R.string.settings_import_chatgpt_step1, R.string.settings_import_chatgpt_step2, R.string.settings_import_chatgpt_step3), listOf("application/zip", "application/json", "text/plain", "application/octet-stream")),
    Rikka("RikkaHub", listOf(R.string.settings_import_rikkahub_step1, R.string.settings_import_rikkahub_step2, R.string.settings_import_rikkahub_step3), listOf("application/zip", "application/json", "application/octet-stream")),
    Kelivo("Kelivo", listOf(R.string.settings_import_kelivo_step1, R.string.settings_import_kelivo_step2, R.string.settings_import_kelivo_step3), listOf("application/zip", "application/octet-stream")),
    DeepSeek("DeepSeek", listOf(R.string.settings_import_deepseek_step1, R.string.settings_import_deepseek_step2, R.string.settings_import_deepseek_step3), listOf("application/zip", "application/octet-stream")),
    Desktop("", listOf(R.string.settings_import_cherrystudio_step1, R.string.settings_import_cherrystudio_step2, R.string.ui107_importdata_desktop_help), listOf("application/zip", "application/json", "text/plain", "application/octet-stream")),
}

@Composable
private fun ImportSource.label(): String = when (this) {
    ImportSource.Auto -> stringResource(R.string.ui107_importdata_auto)
    ImportSource.Desktop -> stringResource(R.string.settings_import_cherrystudio_title)
    else -> title
}

@Composable
internal fun ConversationImportFormat.label(): String = when (this) {
    ConversationImportFormat.ChatGpt -> ImportSource.ChatGpt.title
    ConversationImportFormat.Claude -> "Claude"
    ConversationImportFormat.DeepSeek -> ImportSource.DeepSeek.title
    ConversationImportFormat.Rikka -> ImportSource.Rikka.title
    ConversationImportFormat.Kelivo -> ImportSource.Kelivo.title
    ConversationImportFormat.Cherry -> "Cherry Studio"
    ConversationImportFormat.Chatbox -> "Chatbox"
    ConversationImportFormat.DesktopConfiguration -> stringResource(R.string.settings_import_cherrystudio_title)
}

internal fun ImportSource.accepts(format: ConversationImportFormat): Boolean = when (this) {
    ImportSource.Auto -> true
    ImportSource.ChatGpt -> format == ConversationImportFormat.ChatGpt
    ImportSource.DeepSeek -> format == ConversationImportFormat.DeepSeek
    ImportSource.Rikka -> format == ConversationImportFormat.Rikka
    ImportSource.Kelivo -> format == ConversationImportFormat.Kelivo
    ImportSource.Desktop -> format in setOf(ConversationImportFormat.DesktopConfiguration, ConversationImportFormat.Cherry, ConversationImportFormat.Chatbox)
}

@Composable
private fun ImportSources(onBack: () -> Unit, priorSource: ImportSource, onPick: (ImportSource) -> Unit) {
    var source by rememberSaveable { mutableStateOf(priorSource) }
    var showHelp by rememberSaveable { mutableStateOf(false) }
    SettingsSubPageScaffold(title = stringResource(R.string.settings_import_page_title), onBack = onBack) {
        item {
            CardGroup(
                title = { Text(stringResource(R.string.ui106_safety_import_source)) },
                modifier = Modifier.selectableGroup(),
            ) {
                ImportSource.entries.forEach { candidate ->
                    content(key = candidate) {
                        ImportRadioRow(candidate.label(), selected = source == candidate) {
                            source = candidate
                            showHelp = false
                        }
                    }
                }
            }
        }
        item {
            MuseCapsuleButton(
                text = stringResource(R.string.quick_task_choose_file),
                onClick = { onPick(source) },
                leadingIcon = MuseIcons.folder,
                labelMaxLines = Int.MAX_VALUE,
            )
        }
        if (source.steps.isNotEmpty()) {
            item {
                CardGroup {
                    navigationItem(
                        title = stringResource(R.string.ui106_safety_export_help),
                        expanded = showHelp,
                        titleMaxLines = Int.MAX_VALUE,
                        onClick = { showHelp = !showHelp },
                    )
                    if (showHelp) {
                        content {
                            Column(
                                modifier = Modifier.padding(MusePaddings.cardInner),
                                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                            ) {
                                source.steps.forEach { Text(stringResource(it), style = MaterialTheme.typography.bodyMedium) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ImportProgress(@StringRes message: Int, feedback: State<Float>, onBack: (() -> Unit)?) {
    SettingsSubPageScaffold(title = stringResource(R.string.settings_import_page_title), onBack = onBack) {
        item {
            CardGroup {
                content {
                    SettingsProgressStatus(
                        stringResource(message),
                        modifier = Modifier.settingsFeedback(feedback, MaterialTheme.colorScheme.primary)
                            .padding(MusePaddings.cardInner),
                    )
                }
            }
        }
    }
}

@Composable
internal fun ImportRadioRow(title: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = MuseSettingsSizes.rowMinHeight)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .padding(MusePaddings.cardInner),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.titleSmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        RadioButton(selected = selected, onClick = null)
    }
}

@Composable
private fun ImportReport(report: ConversationImportOutcome.Finished, feedback: State<Float>, onBack: () -> Unit) {
    SettingsSubPageScaffold(title = stringResource(R.string.ui107_importdata_result), onBack = onBack) {
        item {
            CardGroup {
                content {
                    Column(
                        Modifier.fillMaxWidth().settingsFeedback(feedback, MaterialTheme.colorScheme.primary)
                            .padding(MusePaddings.cardInner).semantics { liveRegion = LiveRegionMode.Polite },
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    ) {
                        if (report.sessions > 0) {
                            Text(stringResource(R.string.settings_import_conversations_count, report.sessions))
                            Text(stringResource(R.string.settings_import_messages_count, report.messages))
                        }
                        if (report.copies > 0) Text(stringResource(R.string.ui107_importdata_copies, report.copies))
                        if (report.skipped > 0) Text(stringResource(R.string.ui107_importdata_skipped, report.skipped))
                        if (report.diagnostics.providersImported > 0) {
                            Text(stringResource(R.string.settings_import_providers_count, report.diagnostics.providersImported))
                        }
                        if (report.diagnostics.assistantsImported > 0) {
                            Text(stringResource(R.string.settings_import_assistants_count, report.diagnostics.assistantsImported))
                        }
                        report.providerResult?.let { providers ->
                            Text(stringResource(R.string.settings_import_providers_count, providers.imported))
                            Text(stringResource(R.string.settings_import_json_skipped_count, providers.skipped))
                            if (providers.imported == 0 && providers.skipped == 0) {
                                Text(stringResource(R.string.settings_import_json_no_result))
                            }
                        }
                        ImportIssues(report.diagnostics)
                    }
                }
            }
        }
        item { MuseCapsuleButton(stringResource(R.string.common_done), onBack, labelMaxLines = Int.MAX_VALUE) }
    }
}

@Composable
internal fun ImportIssues(diagnostics: ImportResult, duplicateCount: Int = 0) {
    if (duplicateCount > 0) Text(stringResource(R.string.ui107_importdata_duplicates, duplicateCount))
    if (diagnostics.rikkaHubHistoryNotImported) Text(stringResource(R.string.ui107_importdata_empty_history))
    if (diagnostics.configurationConflictsSkipped > 0) {
        Text(stringResource(R.string.import_review_configuration_skipped, diagnostics.configurationConflictsSkipped))
    }
    val malformedConfiguration = if (diagnostics.rikkaHubConfigurationMalformed) {
        Text(stringResource(R.string.import_review_malformed_configuration), color = MaterialTheme.colorScheme.error)
        1
    } else {
        0
    }
    val failed = diagnostics.errors.size - diagnostics.configurationConflictsSkipped - malformedConfiguration
    if (failed > 0) {
        Text(
            stringResource(R.string.ui107_importdata_issues, failed),
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}
