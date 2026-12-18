package io.zer0.muse.web

enum class WebSearchRegion(val storedValue: String) {
    DEFAULT(""),
    SIMPLIFIED_CHINESE("zh-CN"),
    ENGLISH("en"),
    UNRESTRICTED("all");

    val searxngLanguage: String?
        get() = storedValue.takeIf(String::isNotEmpty)

    val braveLanguage: String?
        get() = when (this) {
            DEFAULT, UNRESTRICTED -> null
            SIMPLIFIED_CHINESE -> "zh-hans"
            ENGLISH -> "en"
        }

    val serperLocale: Pair<String, String>?
        get() = when (this) {
            DEFAULT, UNRESTRICTED -> null
            SIMPLIFIED_CHINESE -> "cn" to "zh-cn"
            ENGLISH -> "us" to "en"
        }

    companion object {
        private const val EXTRA_KEY = "searchRegion"
        private val supportedProviders = setOf("Brave", "Serper", "SearXNG", "Bing")

        fun options(provider: String): List<WebSearchRegion> = when {
            provider == "SearXNG" -> entries
            provider in supportedProviders -> listOf(DEFAULT, SIMPLIFIED_CHINESE, ENGLISH)
            else -> emptyList()
        }

        fun from(extras: Map<String, String>): WebSearchRegion =
            entries.firstOrNull { it.storedValue == extras[EXTRA_KEY] } ?: DEFAULT

        fun update(extras: Map<String, String>, region: WebSearchRegion): Map<String, String> =
            if (region == DEFAULT) extras - EXTRA_KEY else extras + (EXTRA_KEY to region.storedValue)
    }
}

internal fun WebSearchConfig.searchRegion(provider: String): WebSearchRegion =
    WebSearchRegion.from(providerEntry(provider)?.takeIf { it.enabled }?.extras.orEmpty())
