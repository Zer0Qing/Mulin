package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.form.MuseDropdown
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.web.WebSearchConfig
import io.zer0.muse.web.WebSearchMode
import io.zer0.muse.web.WebSearchProviderCatalog
import io.zer0.muse.web.buildSearchChain
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import org.koin.compose.koinInject
import org.koin.core.qualifier.named

@Composable
internal fun Ui106SearchLimit(label: Int, selected: Int, choices: List<Int>, onSelect: (Int) -> Unit) {
    val values = (choices + selected).distinct().sorted()
    MuseDropdown(
        label = stringResource(label),
        value = selected.toString(),
        options = values.map { it.toString() to it.toString() },
        onValueChange = { onSelect(it.toInt()) },
        modifier = Modifier.padding(MuseSpacing.xs),
    )
}

@Composable
internal fun Ui106WebSearchOrderControl(config: WebSearchConfig, settings: SettingsRepository) {
    val scope = rememberCoroutineScope()
    val failure = stringResource(R.string.common_save_failed)
    val client: OkHttpClient = koinInject(qualifier = named("webSearch"))
    val isLocalChain = config.enabled && (config.mode == WebSearchMode.AUTO || config.mode == WebSearchMode.LOCAL)
    val preview = remember(config, client, isLocalChain) {
        if (isLocalChain && WebSearchProviderCatalog.canonicalKey(config.providerName) == "Auto") {
            buildSearchChain(client, config).take(3).joinToString(" → ") { it.name }.ifBlank { null }
        } else {
            null
        }
    }

    var orderOpen by rememberSaveable { mutableStateOf(false) }
    val title = stringResource(R.string.settings_web_search_order_title)
    CardGroup(modifier = Modifier.padding(top = MusePaddings.cardGap)) {
        navigationItem(
            key = "web_search_order",
            title = title,
            subtitle = preview,
            icon = MuseIcons.arrowDown,
            onClick = { orderOpen = true },
        )
    }
    if (orderOpen) {
        MuseSelectionSheet(title = title, onDismissRequest = { orderOpen = false }) {
            WebSearchOrderSection(
                webSearchConfig = config,
                onSave = { order ->
                    scope.launch { settings.saveSearchChange(failure) { it.copy(providerOrder = order) } }
                },
                onMove = { key, delta ->
                    scope.launch {
                        settings.saveSearchChange(failure) { current ->
                            val order = current.ui106SearchOrder()
                            current.copy(providerOrder = WebSearchOrderState.moved(order, order.indexOf(key), delta))
                        }
                    }
                },
            )
        }
    }
}

@Composable
internal fun Ui106SearchOrderButton(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(MuseIconSizes.touchTarget)) {
        Icon(icon, contentDescription = label, modifier = Modifier.size(MuseIconSizes.iconMedium))
    }
}
