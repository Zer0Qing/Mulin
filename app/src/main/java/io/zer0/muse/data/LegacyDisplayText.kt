package io.zer0.muse.data

import android.content.res.Configuration
import android.content.res.Resources
import java.util.Locale

/** Matches stored text and legacy diagnostic messages before localization in the UI. */
internal object LegacyDisplayText {
    const val processStop = "Process ON_STOP: 释放 ChatViewModel 资源 + 停止 MemoryTicker"
    const val memoryStop = "记忆日检计时器已停止"
    const val defaultLibraryName = "默认知识库"
    const val defaultLibraryDescription = "所有未指定知识库的文档默认归入此处"
    const val memoryFacts = "## 重要事实"
    const val memoryToday = "## 今天"
    const val memoryWeek = "## 本周早些时候"
    const val memoryLongTerm = "## 长期情况"
    const val memoryEmpty = "（暂无）"
    const val proactiveDisabled = "主动消息未开启"
    const val catalogExpired = "目录已过期，请刷新"
    val memoryStart = Regex("""v3 已启动\(turn-based,daily check timer (\d+)min\)""")
}

private val AUDIT_LOCALIZED_LANGUAGES = setOf("es", "en")

/** Safely returns the active primary locale, falling back to [Locale.getDefault]. */
internal fun Configuration.primaryLocale(): Locale {
    val localeList = locales
    return if (!localeList.isEmpty) localeList[0] else Locale.getDefault()
}

/** Safely returns the active primary locale, falling back to [Locale.getDefault]. */
internal fun Resources.primaryLocale(): Locale = configuration.primaryLocale()

/** True when the active locale should resolve dynamic audit resources instead of raw source text. */
internal fun Resources.usesAuditLocalization(): Boolean =
    primaryLocale().language in AUDIT_LOCALIZED_LANGUAGES
