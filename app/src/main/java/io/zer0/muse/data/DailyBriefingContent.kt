package io.zer0.muse.data

import android.content.Context
import android.content.res.Configuration
import io.zer0.muse.R
import io.zer0.muse.util.AppLocales
import java.util.Locale

internal fun dailyBriefingPlaceholders(context: Context): Set<String> {
    // Stored recap text can outlive the locale that produced it.
    val locales = AppLocales.Language.entries.mapNotNull { AppLocales.parse(it.code) } +
        listOf(Locale.FRENCH, Locale.GERMAN)
    return locales.flatMapTo(mutableSetOf()) { locale ->
        val config = Configuration(context.resources.configuration).apply { setLocale(locale) }
        val resources = context.createConfigurationContext(config).resources
        listOf(
            resources.getString(R.string.daily_summary_light_fallback),
            resources.getString(R.string.daily_summary_rest_fallback),
            resources.getString(R.string.daily_summary_none_fallback),
            resources.getString(R.string.daily_summary_legacy_light_fallback),
        )
    }
}

internal fun DailyBriefingRecord.storedBody(): String {
    val trimmed = text.trim()
    return if (trimmed.substringBefore('\n').trim() == date) trimmed.substringAfter('\n', "").trim() else trimmed
}

internal fun String.isEmptyDailyBriefing(placeholders: Set<String>): Boolean = isBlank() || trim() in placeholders
