package io.zer0.muse.ui.assistant

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.config.BundlePluginRequirement
import io.zer0.muse.data.config.ConfigBundleExporter
import io.zer0.muse.data.config.ConfigBundleImporter
import io.zer0.muse.data.config.ConfigBundleParse
import io.zer0.muse.data.config.ConfigBundlePreflight
import io.zer0.muse.data.config.ConfigBundlePreview
import io.zer0.muse.data.config.ConfigDependencyState
import io.zer0.muse.data.config.ConfigInstalledPlugin
import io.zer0.muse.data.config.ConfigItemState
import io.zer0.muse.data.config.MuseConfigBundle
import io.zer0.muse.data.plugin.PluginManager
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.skill.SkillEntity
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseCheckbox
import io.zer0.muse.util.launchSafely
import io.zer0.muse.worldbook.WorldBookEntryEntity
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

internal data class AssistantConfigBundleActions(
    val openImport: () -> Unit,
    val openExport: (AssistantEntity) -> Unit,
)

private data class ExportSelection(
    val assistant: AssistantEntity,
    val books: List<WorldBookEntryEntity>,
    val skills: List<SkillEntity>,
    val selected: Set<String> = emptySet(),
)

@Composable
internal fun rememberAssistantConfigBundleActions(): AssistantConfigBundleActions {
    val context = LocalContext.current
    val failedLabel = stringResource(R.string.assistant_bundle_failed)
    val savedLabel = stringResource(R.string.assistant_bundle_saved)
    val importedLabel = stringResource(R.string.assistant_bundle_imported)
    val alreadyLabel = stringResource(R.string.assistant_bundle_already)
    val invalidBundleLabel = stringResource(R.string.assistant_bundle_invalid_file)
    val incompatibleBundleLabel = stringResource(R.string.assistant_bundle_incompatible)
    val scope = rememberCoroutineScope()
    val db: MuseDb = koinInject()
    val plugins: PluginManager = koinInject()
    var export by remember { mutableStateOf<ExportSelection?>(null) }
    var staged by remember { mutableStateOf<MuseConfigBundle?>(null) }
    var inspection by remember { mutableStateOf<Pair<MuseConfigBundle, ConfigBundlePreview>?>(null) }

    fun installedPlugins() = plugins.list().filter { it.enabled }.map { ConfigInstalledPlugin(it.id, it.version) }
    fun failure(error: Throwable?) {
        Logger.w("AssistantConfigBundle", "配置包操作失败", error)
        MuseToast.show(failedLabel)
    }

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val bundle = staged
        staged = null
        if (uri != null && bundle == null) MuseToast.show(failedLabel)
        if (uri != null && bundle != null) {
            scope.launch {
                ConfigBundleExporter.export(context, bundle, uri)
                    .onSuccess { MuseToast.show(savedLabel) }
                    .onFailure(::failure)
            }
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                resultOf {
                    val parsed = ConfigBundleExporter.read(context, uri)
                    val bundle = when (parsed) {
                        is ConfigBundleParse.Ok -> parsed.bundle
                        is ConfigBundleParse.Invalid -> {
                            MuseToast.show(if (parsed.field == "schemaVersion") incompatibleBundleLabel else invalidBundleLabel)
                            return@resultOf
                        }
                    }
                    val existing = ConfigBundleImporter.existingState(db, bundle, installedPlugins())
                    inspection = bundle to ConfigBundlePreflight.inspect(bundle, existing)
                }.onError { _, error -> failure(error) }
            }
        }
    }

    export?.let { selection ->
        fun select(key: String, enabled: Boolean) {
            export = selection.copy(selected = if (enabled) selection.selected + key else selection.selected - key)
        }
        MuseDialog(
            onDismissRequest = { export = null },
            title = stringResource(R.string.assistant_bundle_export),
            content = {
                Column {
                    Text(selection.assistant.name, style = MaterialTheme.typography.titleSmall)
                    selection.books.forEach { entry ->
                        val key = "book:${entry.id}"
                        BundleChoice(entry.name, key in selection.selected) { select(key, it) }
                    }
                    if (selection.selected.none { it.startsWith("skill:") }) {
                        Text(stringResource(R.string.persona_bundle_unrestricted_skills))
                    }
                    selection.skills.forEach { skill ->
                        val key = "skill:${skill.id}"
                        BundleChoice(skill.name, key in selection.selected) { select(key, it) }
                    }
                }
            },
            confirmText = stringResource(R.string.assistant_bundle_save),
            onConfirm = {
                val books = selection.books.filter { "book:${it.id}" in selection.selected }
                val skills = selection.skills.filter { "skill:${it.id}" in selection.selected }
                val versions = plugins.list().associate { it.id to it.version }
                val requirements = skills.mapNotNull { skill ->
                    val key = skill.implementationKotlin.takeIf { it.startsWith("plugin:") }
                        ?.removePrefix("plugin:")?.substringBefore(':') ?: return@mapNotNull null
                    versions[key]?.let { BundlePluginRequirement(key, it) }
                }
                staged = ConfigBundleExporter.build(selection.assistant, books, skills, requirements)
                export = null
                save.launchSafely("assistant.muse-config", context)
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { export = null },
        )
    }

    inspection?.let { (bundle, preview) ->
        MuseDialog(
            onDismissRequest = { inspection = null },
            title = stringResource(R.string.assistant_bundle_import),
            content = {
                Column {
                    Text(stringResource(R.string.assistant_bundle_copy_scope))
                    if (bundle.skillRefs.isEmpty()) Text(stringResource(R.string.persona_bundle_unrestricted_skills))
                    (listOf(preview.assistant) + preview.worldBookEntries).forEach { item ->
                        val label = when (item.state) {
                            ConfigItemState.NEW -> R.string.assistant_bundle_new
                            ConfigItemState.SAME_ID_SAME_CONTENT -> R.string.assistant_bundle_same
                            ConfigItemState.SAME_ID_DIFFERENT_CONTENT -> R.string.assistant_bundle_conflict
                        }
                        Text(stringResource(label, item.displayName))
                    }
                    preview.unresolvedDependencies.forEach { dependency ->
                        val label = when (dependency.state) {
                            ConfigDependencyState.VERSION_TOO_LOW -> R.string.assistant_bundle_old_dependency
                            ConfigDependencyState.MISSING, ConfigDependencyState.INSTALLED -> R.string.assistant_bundle_missing
                        }
                        Text(stringResource(label, dependency.displayName))
                    }
                }
            },
            confirmText = stringResource(R.string.assistant_bundle_copy),
            onConfirm = {
                inspection = null
                scope.launch {
                    resultOf { ConfigBundleImporter.importCopy(db, bundle, installedPlugins()) }
                        .onSuccess { created ->
                            MuseToast.show(if (created) importedLabel else alreadyLabel)
                        }
                        .onError { _, error -> failure(error) }
                }
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { inspection = null },
        )
    }

    return AssistantConfigBundleActions(
        openImport = { open.launchSafely(arrayOf("*/*"), context) },
        openExport = { assistant ->
            scope.launch {
                resultOf {
                    val skillIds = AppJson.decodeFromString<List<String>>(assistant.skillIdsJson)
                    val books = db.worldBookDao().getAll().filter { it.assistantId == null || it.assistantId == assistant.id }
                    export = ExportSelection(assistant, books, skillIds.mapNotNull { db.skillDao().getById(it) })
                }.onError { _, error -> failure(error) }
            }
        },
    )
}

@Composable
private fun BundleChoice(title: String, checked: Boolean, onChecked: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        MuseCheckbox(checked = checked, onCheckedChange = onChecked)
        Text(title)
    }
}
