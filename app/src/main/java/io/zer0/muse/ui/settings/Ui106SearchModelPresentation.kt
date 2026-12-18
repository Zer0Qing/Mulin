package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.zer0.muse.R
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.web.WebSearchConfig
import io.zer0.muse.web.WebSearchProviderCatalog
import io.zer0.muse.web.orderKey
import io.zer0.muse.web.resolvedSearchOrder

@Composable
internal fun Ui106SearchModelNote(
    text: String,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
    announce: Boolean = false,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = if (announce) modifier.semantics { liveRegion = LiveRegionMode.Polite } else modifier,
    )
}

@Composable
internal fun Ui106SearchModelFootnote(text: String) {
    val horizontalPadding = MusePaddings.cardInner.calculateStartPadding(LocalLayoutDirection.current)
    Ui106SearchModelNote(text, Modifier.padding(horizontal = horizontalPadding))
}

@Composable
internal fun ui106SearchProviderLabel(key: String): String =
    if (key == "Auto") stringResource(R.string.settings_web_search_mode_auto) else key

internal fun WebSearchConfig.ui106SearchOrder(): List<String> =
    WebSearchOrderState.displayedOrder(
        customEngines.filter { it.enabled && it.endpoint.isNotBlank() }.map { it.orderKey },
        resolvedSearchOrder(),
    )

internal fun WebSearchConfig.ui106SearchEngineName(key: String): String {
    val engine = customEngines.firstOrNull { it.orderKey == key }
        ?: return WebSearchOrderState.displayName(key)
    val sameName = customEngines.filter { it.name == engine.name }
    return if (sameName.size == 1) engine.name else "${engine.name} (${sameName.indexOf(engine) + 1})"
}

internal fun WebSearchConfig.ui106SearchProviderStatus(key: String): Int =
    when (WebSearchProviderCatalog.setupState(this, key)) {
        WebSearchProviderCatalog.ProviderSetupState.READY -> R.string.settings_web_search_provider_status_ready
        WebSearchProviderCatalog.ProviderSetupState.NEEDS_KEY -> R.string.settings_web_search_provider_status_needs_key
        WebSearchProviderCatalog.ProviderSetupState.NEEDS_URL -> R.string.settings_web_search_provider_status_needs_url
    }
