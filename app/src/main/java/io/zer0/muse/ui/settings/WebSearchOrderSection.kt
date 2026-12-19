package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import io.zer0.muse.R
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.actionItem
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.web.WebSearchConfig
import io.zer0.muse.web.WebSearchProviderCatalog
import java.text.NumberFormat
import io.zer0.muse.data.primaryLocale

@Composable
internal fun WebSearchOrderSection(
    webSearchConfig: WebSearchConfig,
    onSave: (List<String>) -> Unit,
    onMove: ((String, Int) -> Unit)? = null,
) {
    val order = webSearchConfig.ui106SearchOrder()
    val numberFormat = NumberFormat.getIntegerInstance(LocalConfiguration.current.primaryLocale())

    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
        val orderNote = if (webSearchConfig.fallbackEnabled) {
            R.string.settings_web_search_order_subtitle
        } else {
            R.string.settings_web_search_order_without_fallback
        }
        Ui106SearchModelNote(stringResource(orderNote))
        CardGroup {
            order.forEachIndexed { index, key ->
                val name = webSearchConfig.ui106SearchEngineName(key)
                val status = webSearchConfig.ui106SearchProviderStatus(key)
                val hasSetupRequirement = key in WebSearchProviderCatalog.chainKeys &&
                    status != R.string.settings_web_search_provider_status_ready
                content(key = key) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(
                            start = MusePaddings.cardInner.calculateStartPadding(LocalLayoutDirection.current),
                        ),
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(numberFormat.format(index + 1), style = MaterialTheme.typography.labelMedium)
                        Column(Modifier.weight(1f).padding(vertical = MuseSpacing.sm)) {
                            Text(name, style = MaterialTheme.typography.bodyMedium)
                            if (hasSetupRequirement) Ui106SearchModelNote(stringResource(status))
                        }
                        Ui106SearchOrderButton(
                            icon = MuseIcons.arrowUp,
                            label = stringResource(R.string.ui106_searchmodel_move_up, name),
                            enabled = index > 0,
                            onClick = { onMove?.invoke(key, -1) ?: onSave(WebSearchOrderState.moved(order, index, -1)) },
                        )
                        Ui106SearchOrderButton(
                            icon = MuseIcons.arrowDown,
                            label = stringResource(R.string.ui106_searchmodel_move_down, name),
                            enabled = index < order.lastIndex,
                            onClick = { onMove?.invoke(key, 1) ?: onSave(WebSearchOrderState.moved(order, index, 1)) },
                        )
                    }
                }
            }
            actionItem(
                key = "web_search_order_reset",
                title = stringResource(R.string.settings_web_search_order_reset),
                icon = MuseIcons.refresh,
                enabled = webSearchConfig.providerOrder.isNotEmpty(),
                onClick = { onSave(WebSearchOrderState.defaultOrder) },
            )
        }
    }
}
