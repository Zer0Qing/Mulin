package io.zer0.muse.ui.common

import android.content.Context
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.DiscoveryPrefs
import io.zer0.muse.data.DiscoveryStory
import io.zer0.muse.data.Ui107DailyInterestScope
import io.zer0.muse.qa91.captureQa91
import io.zer0.muse.schedule.DiscoveryShelf
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.theme.MuseTheme
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DiscoveryDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun label(id: Int) = context.getString(id)

    @Test
    fun realEntryOpensDiscoveryAndPreferences() {
        compose.setContent {
            MuseTheme {
                DailyBriefingScreen({}, {}, {}, { _, _, _, _ -> false })
            }
        }
        val tab = compose.onNodeWithText(label(R.string.discovery_tab))
        compose.waitUntil(12_000) { tab.isDisplayed() }
        tab.performClick()
        val open = compose.onNodeWithContentDescription(label(R.string.discovery_preferences))
        val fetch = compose.onNodeWithText(label(R.string.discover_fetch))
        compose.waitUntil(12_000) { fetch.isDisplayed() }
        compose.waitForIdle()
        captureQa91("discovery-cover")
        open.performClick()
        compose.waitForIdle()
        compose.onNodeWithText(label(R.string.discovery_preferences)).assertIsDisplayed()
        captureQa91("discovery-settings")
    }

    @Test
    fun isolatedEditionFeedbackSurvivesTabSwitchAndStaysScoped() {
        val space = UUID.randomUUID().toString()
        val owner = Ui107DailyInterestScope(space, "test-reader")
        val shelf = DiscoveryShelf.get(context)
        val sample = DiscoveryStory(
            "edition-1", "culture", "一粒稻米，如何撑起一座博物馆？",
            "上山博物馆把一粒长约 3.7 毫米的炭化稻米放大，悬在暗处。顺着这粒米，展览讲到人怎样从采集走向定居。",
            "https://www.chinanews.com.cn/cul/2026/12-17/10750680.shtml", "2026-12-17", "考古", "related",
            "如果由你拍这座博物馆，会选什么物件来衬托这粒米的大小？",
        )
        val second = DiscoveryStory("edition-2", "history", "一炉中国香里，藏着怎样的交流史？",
            "从丝绸之路到宋人书房，一缕香留下了跨越地域的线索。",
            "https://www.chinanews.com.cn/gn/2026/12-17/10750487.shtml", "2026-12-17", "文化", "explore")
        val dark = mutableStateOf(false)
        val data = listOf(sample, second)
        runBlocking { shelf.change(owner) { it.publish(data, LocalDate.now().toString(), emptySet()) } }
        try {
            compose.setContent {
                MuseTheme(darkTheme = dark.value) {
                    DailyDiscoveryFixture(space, owner.assistantId)
                }
            }
            val title = compose.onNodeWithText(sample.title)
            compose.waitUntil(12_000) { title.isDisplayed() }
            captureQa91("discovery-sample")
            compose.onAllNodesWithContentDescription(label(R.string.discover_like)).onFirst().performScrollTo().performClick()
            compose.waitUntil(5_000) { compose.onNodeWithContentDescription(label(R.string.discover_liked)).isDisplayed() }
            compose.onAllNodesWithContentDescription(label(R.string.discover_save)).onFirst().performClick()
            compose.waitUntil(5_000) { compose.onNodeWithContentDescription(label(R.string.discover_saved)).isDisplayed() }
            compose.runOnIdle { dark.value = true }
            compose.waitForIdle()
            captureQa91("discovery-night")
            compose.onNodeWithContentDescription(label(R.string.discover_later)).performClick()
            title.assertIsDisplayed()
            compose.onNodeWithText(second.title).assertDoesNotExist()
            runBlocking {
                val state = shelf.observe(owner).first()
                assertEquals(setOf(sample.id), state.likes.keys)
                assertEquals(listOf(sample), state.saved)
                assertEquals(DiscoveryPrefs(), shelf.observe(owner.copy(assistantId = "other")).first())
            }
        } finally {
            runBlocking { shelf.change(owner) { DiscoveryPrefs() } }
        }
    }
}

@androidx.compose.runtime.Composable
private fun DailyDiscoveryFixture(space: String, id: String) {
    MusePageScaffold(enableAutoBackdrop = false) {
        androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize().systemBarsPadding()) {
            DiscoveryPage(space, mapOf(id to "小花"), false, {}, org.koin.compose.koinInject(), null)
        }
    }
}
