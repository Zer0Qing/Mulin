package io.zer0.muse.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.plugin.PluginManager
import io.zer0.muse.ui.common.form.MuseSettingsIcon
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.navigation.SettingsAppearanceSectionRoute
import io.zer0.muse.ui.screen.SearchNoResults
import io.zer0.muse.ui.screen.SearchPageScaffold
import io.zer0.muse.ui.theme.MusePaddings
import org.koin.compose.koinInject

@Composable
internal fun SettingsSearchPage(onBack: () -> Unit, onNavigate: (SettingsEntryAction.Navigate, Int) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var choosingLanguage by rememberSaveable { mutableStateOf(false) }
    val results = rememberUi106SettingsResults(query)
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
                                        onNavigate(action, record.titleRes)
                                    }
                                }
                                is SettingsEntryAction.Toggle -> onNavigate(
                                    SettingsEntryAction.Navigate(SettingsDirectory.route(record.group, record.entryId)),
                                    record.titleRes,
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
private fun rememberUi106SettingsResults(query: String): List<SettingsSearchRecord> {
    val phrase = query.trim()
    val labels = rememberSettingsSearchLabels(SettingsDirectory::title)
    if (phrase.isEmpty()) return emptyList()
    val pluginManager: PluginManager = koinInject()
    val revision by pluginManager.revisionFlow.collectAsStateWithLifecycle()
    val records = remember(pluginManager, revision) {
        SettingsSearchCatalog.records + ui106MemoryExperimentRecord +
            pluginManager.list().map { SettingsSearchCatalog.installedPlugin(it.id, it.name) }
    }
    return remember(phrase, labels, records) {
        matchSettingsSearch(
            records = records,
            query = phrase,
            labels = labels,
            additionalLabels = { listOfNotNull(settingsSearchHomeSection(it), ui106SettingsSearchArea(it)) },
        )
    }
}

@Composable
internal fun rememberMatchingSettings(query: String): List<SettingsSearchRecord> {
    val labels = rememberSettingsSearchLabels { SettingsCatalog.group(it).titleRes }
    return remember(query, labels) {
        filterSettingsSearch(
            records = SettingsSearchCatalog.records,
            query = query,
            labels = labels,
        )
    }
}

/**
 * 缓存当前语言标题与中英文别名：切换语言时 [LocalResources] / [LocalConfiguration] 会刷新，
 * 缓存随之重建；同一语言下每个资源 id 的中英文标题只解析一次。
 */
@Composable
private fun rememberSettingsSearchLabels(groupTitleRes: (SettingsGroupKind) -> Int): SettingsSearchLabels {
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
            groupTitleOf = { kind -> resources.getString(groupTitleRes(kind)) },
            aliasOf = cache::aliases,
            groupAliasOf = { kind -> cache.aliases(groupTitleRes(kind)) },
        )
    }
}

internal fun LazyListScope.settingsSearchItems(results: List<SettingsSearchRecord>, onSelect: (SettingsSearchRecord) -> Unit) {
    itemsIndexed(results, key = { index, record -> "setting_${record.titleRes}_$index" }) { _, record ->
        val title = record.installedPluginName ?: stringResource(record.displayTitleRes)
        val group = stringResource(record.breadcrumbRes ?: SettingsCatalog.group(record.group).titleRes)
        Row(
            modifier = Modifier.fillMaxWidth()
                .clickable { onSelect(record) }
                .padding(horizontal = MusePaddings.contentGap, vertical = MusePaddings.itemGap),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
        ) {
            MuseSettingsIcon(record.icon)
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                Text(
                    settingsBreadcrumb(groupTitle = group, entryTitle = title),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
