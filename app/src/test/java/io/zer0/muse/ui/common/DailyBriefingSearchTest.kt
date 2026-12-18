package io.zer0.muse.ui.common

import io.zer0.muse.R
import io.zer0.muse.ui.navigation.DailyBriefingRoute
import io.zer0.muse.ui.settings.SettingsEntryAction
import io.zer0.muse.ui.settings.SettingsSearchCatalog
import io.zer0.muse.ui.settings.filterSettingsSearch
import org.junit.Assert.assertEquals
import org.junit.Test

class DailyBriefingSearchTest {
    @Test
    fun newTitleAndPreviousSearchWordsOpenTheExistingRoute() {
        val title = "今日拾光"
        for (query in listOf(title, "每日简报", "daily briefing", "resumen diario")) {
            val results = filterSettingsSearch(
                records = SettingsSearchCatalog.records,
                query = query,
                titleOf = { id -> if (id == R.string.daily_briefing_title) title else "" },
                groupTitleOf = { "" },
            )
            assertEquals(
                SettingsEntryAction.Navigate(DailyBriefingRoute),
                results.single { it.titleRes == R.string.daily_briefing_title }.action,
            )
        }
    }
}
