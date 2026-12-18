package io.zer0.muse.data.preset

import io.zer0.ai.core.catalogProviderId

object CatalogProviderIds {
    fun toCatalogId(specId: String): String = catalogProviderId(specId.trim())
}
