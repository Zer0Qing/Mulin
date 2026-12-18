package io.zer0.muse.ui.settings

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import java.util.Locale

/**
 * 设置检索用的标题解析：当前语言标题负责展示与排序，别名补充其他语言的写法。
 *
 * 别名只参与命中与次级排序，当前语言标题的精确命中始终排在别名之前。
 */
internal class SettingsSearchLabels(
    val titleOf: (Int) -> String,
    val groupTitleOf: (SettingsGroupKind) -> String,
    val aliasOf: (Int) -> List<String> = { emptyList() },
    val groupAliasOf: (SettingsGroupKind) -> List<String> = { emptyList() },
)

/**
 * 中英文标题缓存：按资源 id 解析中文与英文标题，作为当前语言之外的跨语言别名。
 *
 * 每个资源 id 只解析一次并缓存；与当前语言标题相同的别名会被丢弃，避免重复命中。
 */
internal class SettingsSearchTitleCache(
    context: Context,
    configuration: Configuration,
    private val currentOf: (Int) -> String,
) {
    private val aliasResources: List<Resources> = ALIAS_LOCALES.map { locale ->
        val override = Configuration(configuration).apply { setLocale(locale) }
        val base = context.applicationContext ?: context
        base.createConfigurationContext(override).resources
    }
    private val aliases = HashMap<Int, List<String>>()

    fun current(resId: Int): String = currentOf(resId)

    fun aliases(resId: Int): List<String> = aliases.getOrPut(resId) {
        val current = currentOf(resId)
        aliasResources.map { resources -> resources.getString(resId) }
            .filter { title -> title.isNotBlank() && !title.equals(current, ignoreCase = true) }
            .distinct()
    }

    private companion object {
        val ALIAS_LOCALES = listOf(Locale.SIMPLIFIED_CHINESE, Locale.US)
    }
}
