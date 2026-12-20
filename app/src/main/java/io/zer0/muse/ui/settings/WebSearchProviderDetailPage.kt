package io.zer0.muse.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.web.WebSearchProviderCatalog
import io.zer0.muse.web.selectProvider
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import org.koin.compose.koinInject
import org.koin.core.qualifier.named

/**
 * 单个联网搜索供应商的详情页。
 *
 * 供应商列表只负责导航；Key、默认地址、连接测试和保存都集中在这里，
 * 避免用户在一张长页面里来回切换不同供应商的字段。
 */
@Composable
fun SettingsWebSearchProviderDetailPage(providerKey: String, onBack: () -> Unit) {
    val settings: SettingsRepository = koinInject()
    val webSearchClient: OkHttpClient = koinInject(qualifier = named("webSearch"))
    val scope = rememberCoroutineScope()
    val saveFailure = stringResource(R.string.common_save_failed)
    val loaded by settings.webSearchConfigFlow.collectAsStateWithLifecycle(initialValue = null)
    val selectedProviderKey = WebSearchProviderCatalog.canonicalKey(providerKey)
    val isAuto = selectedProviderKey == "Auto"
    val title = ui106SearchProviderLabel(selectedProviderKey)
    val config = loaded
    if (config == null) {
        SettingsSubPageScaffold(title = title, onBack = onBack) {
            item { io.zer0.muse.ui.common.state.MuseLoadingState() }
        }
        return
    }
    val isCurrent = WebSearchProviderCatalog.canonicalKey(config.providerName)
        .equals(selectedProviderKey, ignoreCase = true)

    val currentProvider: androidx.compose.foundation.lazy.LazyListScope.() -> Unit = {
        item(key = "provider_current_group") {
            CardGroup {
                switchItem(
                    key = "provider_set_current",
                    modifier = if (isAuto) Modifier.settingsSearchTarget(SettingsSearchFocus.AutoService) else Modifier,
                    title = stringResource(R.string.settings_web_search_provider_set_current),
                    checked = isCurrent,
                    onCheckedChange = { checked ->
                        if (checked || isCurrent) {
                            scope.launch {
                                settings.saveSearchChange(saveFailure) {
                                    it.selectProvider(if (checked) selectedProviderKey else "Auto")
                                }
                            }
                        }
                    },
                    icon = MuseIcons.search,
                )
            }
        }
    }

    if (!isAuto && selectedProviderKey in WebSearchProviderCatalog.selectableTypes) {
        WebSearchProviderTypeSection(
            providerKey = selectedProviderKey,
            config = config,
            settings = settings,
            scope = scope,
            webSearchClient = webSearchClient,
            onBack = onBack,
            firstGroup = currentProvider,
        )
        return
    }

    SettingsSubPageScaffold(title = title, onBack = onBack) {
        currentProvider()
        if (isAuto) {
            item(key = "provider_auto_desc") {
                Ui106SearchModelFootnote(stringResource(R.string.settings_web_search_provider_auto_desc))
            }
            item(key = "provider_auto_order") { Ui106WebSearchOrderControl(config, settings) }
        }
    }
}
