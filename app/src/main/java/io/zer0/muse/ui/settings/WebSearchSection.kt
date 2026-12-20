package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.form.MuseDropdown
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.web.WebSearchConfig
import io.zer0.muse.web.WebSearchCoordinator
import io.zer0.muse.web.WebSearchMode
import io.zer0.muse.web.WebSearchProviderCatalog
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
internal fun WebSearchSection(webSearchConfig: WebSearchConfig, settings: SettingsRepository, onOpenProviderList: () -> Unit) {
    val scope = rememberCoroutineScope()
    val saveFailure = stringResource(R.string.common_save_failed)
    val coordinator: WebSearchCoordinator = koinInject()
    val lastSearch by coordinator.lastResponse.collectAsStateWithLifecycle()
    val currentProviderKey = WebSearchProviderCatalog.canonicalKey(webSearchConfig.providerName)
    val currentService = ui106SearchProviderLabel(currentProviderKey)
    var showAdvanced by rememberSaveable { mutableStateOf(false) }
    var showDiagnosis by rememberSaveable { mutableStateOf(false) }

    CardGroup {
        switchItem(
            key = "web_search_enable",
            title = stringResource(R.string.settings_web_search_enable),
            checked = webSearchConfig.enabled,
            icon = MuseIcons.globe,
            onCheckedChange = { enabled ->
                scope.launch {
                    settings.saveSearchChange(saveFailure) { current ->
                        val mode = if (enabled) {
                            current.mode.takeUnless { it == WebSearchMode.OFF } ?: WebSearchMode.AUTO
                        } else {
                            WebSearchMode.OFF
                        }
                        current.copy(enabled = enabled, mode = mode)
                    }
                }
            },
        )
        content(key = "web_search_mode") {
            Column(Modifier.settingsSearchTarget(SettingsSearchFocus.WebMode).padding(MuseSpacing.xs)) {
                val mode = webSearchConfig.mode
                if (!webSearchConfig.enabled || mode == WebSearchMode.OFF) {
                    Ui106SearchModelNote(
                        stringResource(R.string.settings_search_mode_off),
                        Modifier.padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.xs),
                    )
                }
                MuseDropdown(
                    label = stringResource(R.string.settings_web_search_mode),
                    value = mode.name.takeIf { webSearchConfig.enabled && mode != WebSearchMode.OFF }.orEmpty(),
                    options = listOf(
                        WebSearchMode.AUTO.name to stringResource(R.string.settings_web_search_mode_auto),
                        WebSearchMode.LOCAL.name to stringResource(R.string.settings141_scope_service_mode),
                        WebSearchMode.NATIVE.name to stringResource(R.string.settings_web_search_mode_native),
                    ),
                    onValueChange = { value ->
                        scope.launch {
                            settings.saveSearchChange(saveFailure) {
                                it.copy(mode = WebSearchMode.valueOf(value), enabled = true)
                            }
                        }
                    },
                )
                if (mode == WebSearchMode.NATIVE) {
                    Ui106SearchModelNote(
                        stringResource(R.string.settings_web_search_native_unavailable),
                        Modifier.padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.xs),
                    )
                }
            }
        }
        navigationItem(
            key = "web_search_engine",
            modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.Engine),
            title = stringResource(R.string.settings_web_search_provider_list_title),
            subtitle = currentService,
            icon = MuseIcons.plug,
            onClick = onOpenProviderList,
        )
    }

    Ui106WebSearchOrderControl(webSearchConfig, settings)

    CardGroup(
        title = { Text(stringResource(R.string.settings_web_search_strategy)) },
        modifier = Modifier.padding(top = MusePaddings.cardGap),
    ) {
        switchItem(
            key = "web_search_fallback",
            title = stringResource(R.string.settings_web_search_fallback),
            checked = webSearchConfig.fallbackEnabled,
            onCheckedChange = { enabled ->
                scope.launch { settings.saveSearchChange(saveFailure) { it.copy(fallbackEnabled = enabled) } }
            },
        )
        content(key = "web_search_max_results") {
            Ui106SearchLimit(R.string.settings_web_search_max_results, webSearchConfig.maxResults, listOf(3, 5, 8, 10)) { n ->
                scope.launch { settings.saveSearchChange(saveFailure) { it.copy(maxResults = n) } }
            }
        }
        navigationItem(
            key = "web_search_advanced",
            title = stringResource(R.string.settings_common_advanced),
            expanded = showAdvanced,
            onClick = { showAdvanced = !showAdvanced },
        )
        if (showAdvanced) {
            content(key = "web_search_budget") {
                Ui106SearchLimit(R.string.settings_web_search_budget, webSearchConfig.maxSearchesPerTurn, listOf(5, 10, 20, 50)) { n ->
                    scope.launch { settings.saveSearchChange(saveFailure) { it.copy(maxSearchesPerTurn = n) } }
                }
            }
            content(key = "web_search_api_desc") {
                Ui106SearchModelNote(
                    stringResource(R.string.settings_web_search_api_services_desc),
                    Modifier.padding(MusePaddings.cardInner),
                )
            }
        }
    }

    if (showAdvanced) {
        CustomSearchEnginesSection(webSearchConfig = webSearchConfig, settings = settings)
    }

    CardGroup(
        modifier = Modifier.padding(top = MusePaddings.cardGap),
    ) {
        navigationItem(
            key = "web_search_diagnosis_toggle",
            title = stringResource(R.string.settings_web_search_diagnosis),
            subtitle = if (lastSearch == null) stringResource(R.string.settings_web_search_no_diagnosis) else null,
            expanded = showDiagnosis,
            enabled = lastSearch != null,
            onClick = { showDiagnosis = !showDiagnosis },
        )
        if (showDiagnosis) content(key = "web_search_diagnosis") {
            val response = lastSearch
            if (response != null) {
                Column(Modifier.padding(MusePaddings.cardInner)) {
                    Text(
                        text = stringResource(R.string.settings_web_search_diagnostic_query, response.normalizedQuery),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        text = stringResource(
                            R.string.settings_web_search_diagnostic_status,
                            response.status,
                            response.provider ?: stringResource(R.string.settings_web_search_diagnostic_unknown_provider),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = stringResource(R.string.settings_web_search_diagnostic_results, response.results.size),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    response.attempts.forEach { attempt ->
                        Text(
                            listOfNotNull(
                                attempt.provider,
                                attempt.status.name,
                                attempt.message?.takeIf { it.matches(Regex("HTTP [0-9]{3}")) },
                                "${attempt.elapsedMs}ms",
                            ).joinToString(" · "),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

internal suspend fun SettingsRepository.saveSearchChange(failure: String, change: (WebSearchConfig) -> WebSearchConfig) {
    try {
        updateWebSearchConfig(change)
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        io.zer0.muse.ui.common.feedback.MuseToast.show(failure)
    }
}
