package io.zer0.muse.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.ai.plugin.ProviderPluginRegistry
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.plugin.PluginManager
import io.zer0.muse.ui.common.form.MuseSettingsIcon
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.navigation.InstalledPluginRoute
import io.zer0.muse.ui.navigation.SettingsAppearanceSectionRoute
import io.zer0.muse.ui.screen.SearchNoResults
import io.zer0.muse.ui.screen.SearchPageScaffold
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSettingsSizes
import org.koin.compose.currentKoinScope
import org.koin.compose.koinInject

@Composable
internal fun SettingsSearchPage(onBack: () -> Unit, onNavigate: (SettingsEntryAction.Navigate, SettingsSearchFocus?) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var choosingLanguage by rememberSaveable { mutableStateOf(false) }
    val results = rememberMatchingSettings(query)
    val resultsScroll = key(query) { rememberLazyListState() }
    val actionHost = rememberSettingsActionHost()
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val submit: () -> Unit = {
        focusManager.clearFocus()
        keyboard?.hide()
    }
    SearchPageScaffold(
        query = query,
        placeholder = stringResource(R.string.settings_search_hint),
        onQueryChange = { query = it },
        onClear = { query = "" },
        onSubmit = submit,
        onBack = {
            submit()
            onBack()
        },
    ) {
        when {
            query.isBlank() -> {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    item("suggestions") {
                        CardGroup(
                            modifier = Modifier.padding(horizontal = MusePaddings.screen),
                            title = { Text(stringResource(R.string.ui106_settings_search_suggestions)) },
                        ) {
                            ui106SettingsSearchSuggestions.forEach { label ->
                                val text = stringResource(label)
                                navigationItem(
                                    key = label,
                                    title = text,
                                    icon = MuseIcons.search,
                                    titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                                    onClick = {
                                        query = text
                                        submit()
                                    },
                                )
                            }
                        }
                    }
                }
            }
            results.isEmpty() -> {
                SearchNoResults(
                    modifier = Modifier.fillMaxSize(),
                    title = stringResource(R.string.settings_search_no_results),
                    showSearchTip = false,
                )
            }
            else -> {
                LazyColumn(
                    state = resultsScroll,
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                    contentPadding = PaddingValues(horizontal = MusePaddings.screen, vertical = MusePaddings.contentGap),
                ) {
                    item("settings-results") {
                        Ui106SettingsSearchResults(results, actionHost.busyAction) { record ->
                            submit()
                            when (val action = record.action) {
                                is SettingsEntryAction.Navigate -> {
                                    if (action.route == SettingsAppearanceSectionRoute(AppearanceSection.LANGUAGE.name)) {
                                        choosingLanguage = true
                                    } else {
                                        onNavigate(action, record.focus)
                                    }
                                }
                                is SettingsEntryAction.Toggle -> onNavigate(
                                    SettingsEntryAction.Navigate(SettingsDirectory.route(record.group, record.entryId)),
                                    record.focus,
                                )
                                is SettingsEntryAction.Action -> actionHost.run(action.id)
                            }
                        }
                    }
                }
            }
        }
    }
    if (choosingLanguage) {
        val settings: SettingsRepository = koinInject()
        val language by settings.languageFlow.collectAsStateWithLifecycle(initialValue = settings.getLanguageSync())
        LanguageChoiceDialog(settings, language, onClose = { choosingLanguage = false })
    }
}

@Composable
private fun rememberInstalledSettings(): List<SettingsSearchRecord> {
    val scope = currentKoinScope()
    val manager = remember(scope) { scope.getOrNull<PluginManager>() }
    val providers = remember(scope) { scope.getOrNull<ProviderPluginRegistry>() }
    val revision = manager?.revisionFlow?.collectAsStateWithLifecycle()?.value
    val external = remember(manager, revision) {
        manager?.list().orEmpty().map { SettingsSearchCatalog.installedPlugin(it.id, it.name) }
    }
    val imported by remember(providers) {
        derivedStateOf {
            providers?.listImported().orEmpty().map { SettingsSearchCatalog.installedPlugin(it.id, it.displayName, provider = true) }
        }
    }
    return remember(external, imported) { external + imported }
}

@Composable
internal fun rememberMatchingSettings(query: String, includePlugins: Boolean = true): List<SettingsSearchRecord> {
    if (query.isBlank()) return emptyList()
    val labels = rememberSettingsSearchLabels()
    val plugins = if (includePlugins) rememberInstalledSettings() else emptyList()
    return remember(query, labels, plugins) {
        filterSettingsSearch(SettingsSearchCatalog.records + plugins, query, labels)
    }
}

internal val SettingsSearchRecord.resultKey: String
    get() {
        val route = (action as? SettingsEntryAction.Navigate)?.route
        return when (route) {
            is InstalledPluginRoute -> "plugin_${route.provider}_${route.pluginId}"
            else -> "setting_${entryId}_${focus}_${titleRes}_${serviceName.orEmpty()}"
        }
    }

@Composable
internal fun SettingsSearchRecord.resultPath(): String {
    val resources = LocalResources.current
    return settingsSearchPath(this).joinToString(SETTINGS_BREADCRUMB_SEPARATOR) { resources.getString(it) }
}

@Composable
internal fun SettingsSearchRecord.resultTitle() = installedPluginName ?: serviceName ?: stringResource(displayTitleRes)

/**
 * 缓存当前语言标题与中英文别名：切换语言时 [LocalResources] / [LocalConfiguration] 会刷新，
 * 缓存随之重建；同一语言下每个资源 id 的中英文标题只解析一次。
 */
@Composable
private fun rememberSettingsSearchLabels(): SettingsSearchLabels {
    val context = LocalContext.current
    val resources = LocalResources.current
    val configuration = LocalConfiguration.current
    return remember(context, resources, configuration) {
        val cache = SettingsSearchTitleCache(
            context = context,
            configuration = configuration,
            currentOf = { resId -> resources.getString(resId) },
        )
        SettingsSearchLabels(
            titleOf = cache::current,
            groupTitleOf = { kind -> resources.getString(SettingsDirectory.title(kind)) },
            aliasOf = cache::aliases,
            groupAliasOf = { kind -> cache.aliases(SettingsDirectory.title(kind)) },
        )
    }
}

internal fun LazyListScope.settingsSearchItems(
    results: List<SettingsSearchRecord>,
    busyAction: SettingsActionId?,
    onSelect: (SettingsSearchRecord) -> Unit,
) {
    items(results, key = { it.resultKey }) { record ->
        var returning by rememberSaveable(record.resultKey) { mutableStateOf(false) }
        val action = record.action as? SettingsEntryAction.Action
        val enabled = action == null || busyAction == null
        val busy = action != null && busyAction == action.id
        Row(
            modifier = Modifier.fillMaxWidth()
                .heightIn(min = MuseSettingsSizes.rowMinHeight)
                .testTag("settings-global-result")
                .settingsResultReturnFocus(returning) { returning = false }
                .clickable(enabled = enabled) {
                    returning = action == null
                    onSelect(record)
                }
                .padding(horizontal = MusePaddings.contentGap, vertical = MusePaddings.itemGap),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
        ) {
            if (busy) MuseSpinner() else MuseSettingsIcon(record.icon)
            Column(modifier = Modifier.weight(1f)) {
                Text(record.resultTitle(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                Text(record.resultPath(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                settingsSearchHint(record)?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}
