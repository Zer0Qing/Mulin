package io.zer0.muse.ui.settings

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.web.WebSearchConfig
import io.zer0.muse.web.WebSearchProviderCatalog
import org.koin.compose.koinInject

@Composable
fun SettingsWebSearchProviderListPage(onBack: () -> Unit, onOpenProvider: (String) -> Unit) {
    val settings: SettingsRepository = koinInject()
    val loaded by settings.webSearchConfigFlow.collectAsStateWithLifecycle(initialValue = null)
    val config = loaded

    SettingsSubPageScaffold(
        title = stringResource(R.string.settings_web_search_provider_list_title),
        onBack = onBack,
    ) {
        if (config == null) {
            item { MuseLoadingState() }
        } else {
            val current = WebSearchProviderCatalog.canonicalKey(config.providerName)
            val available = WebSearchProviderCatalog.selectableTypes.filterNot { it == current }
            val (ready, needsSetup) = available.partition {
                WebSearchProviderCatalog.setupState(config, it) == WebSearchProviderCatalog.ProviderSetupState.READY
            }
            ui106SearchProviderGroup(
                R.string.settings_web_search_provider_current,
                listOf(current).filter { it in WebSearchProviderCatalog.selectableTypes },
                config,
                onOpenProvider,
            )
            ui106SearchProviderGroup(R.string.ui106_searchmodel_ready_services, ready, config, onOpenProvider)
            ui106SearchProviderGroup(R.string.ui106_searchmodel_setup_services, needsSetup, config, onOpenProvider)
            item(key = "provider_order") { Ui106WebSearchOrderControl(config, settings) }
        }
    }
}

private fun LazyListScope.ui106SearchProviderGroup(
    title: Int,
    providers: List<String>,
    config: WebSearchConfig,
    onOpenProvider: (String) -> Unit,
) {
    if (providers.isEmpty()) return
    item(key = title) {
        CardGroup(title = { Text(stringResource(title)) }) {
            providers.forEach { provider ->
                val status = config.ui106SearchProviderStatus(provider)
                navigationItem(
                    key = "provider_$provider",
                    title = ui106SearchProviderLabel(provider),
                    subtitle = if (status == R.string.settings_web_search_provider_status_ready) {
                        null
                    } else {
                        stringResource(status)
                    },
                    icon = if (provider == "Auto") MuseIcons.sparkle else MuseIcons.search,
                    onClick = { onOpenProvider(provider) },
                )
            }
        }
    }
}
