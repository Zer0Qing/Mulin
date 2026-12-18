package io.zer0.muse.ui.common

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.data.BriefingConversations
import io.zer0.muse.data.DailyBriefingRecord
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class DailyBriefingFeedDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun tapOpensReadingAndLongPressOnlyOpensActions() {
        val entry = DailyBriefingRecord(
            date = "2026-12-14",
            text = "Synthetic reading preview",
            assistantName = "Synthetic assistant",
        )
        val conversations = GlobalContext.get().get<BriefingConversations>()
        val opened = mutableListOf<String>()
        val menus = mutableListOf<String>()

        compose.setContent {
            MuseTheme {
                Ui106DailyFeed(
                    entries = listOf(entry),
                    conversations = conversations,
                    onRead = { opened += it.id },
                    onMenu = { menus += it.id },
                    empty = {},
                    publicUpdates = {},
                )
            }
        }

        val row = compose.onNode(hasClickAction() and hasText(entry.text)).assertIsDisplayed()
        row.performTouchInput { longClick() }
        compose.runOnIdle {
            assertEquals(emptyList<String>(), opened)
            assertEquals(listOf(entry.id), menus)
        }
        row.performClick()
        compose.runOnIdle {
            assertEquals(listOf(entry.id), opened)
            assertEquals(listOf(entry.id), menus)
        }
    }
}
