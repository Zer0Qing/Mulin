package io.zer0.muse.ui.common

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.data.BriefingArticle
import io.zer0.muse.data.BriefingConversations
import io.zer0.muse.data.DailyBriefingRecord
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "zh-rCN-w360dp-h760dp")
class DailyBriefingEditorialPaperTest {

    @get:Rule
    val compose = createComposeRule()

    private val context: Application
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun storyCardDisplaysAuthorStampReasonStripAndOneTapAskPill() {
        val entry = DailyBriefingRecord(
            date = "2026-12-18",
            text = "昨日重点回顾与今日行动建议",
            assistantId = "assistant-1",
            assistantName = "沐聆",
            read = false,
            slotKey = "2026-12-18#0830",
        )
        val article = BriefingArticle(
            title = "本周架构收口与体验打磨",
            lead = "把核心交互的毛刺全部收平，让每一次切换都像翻开纸页一样自然。",
            points = listOf("统一三态能力开关", "补齐动效与叠纸层次"),
            reason = "基于你昨天多次讨论界面动效与日报排版整理",
            suggestion = "帮我核对下一版发布清单",
        )
        val live = BriefingConversations.Content.Available(
            excerpt = article.lead,
            article = article,
            image = null,
            sourceTitle = "架构讨论",
            eventAt = null,
            canRecordObservation = false,
        )
        var continueClicks = 0
        var reasonClicks = 0
        var menuClicks = 0

        compose.setContent {
            MuseTheme {
                val colors = briefingPaperColors(dark = false)
                DailyBriefingStoryCard(
                    entry = entry,
                    live = live,
                    colors = colors,
                    actions = BriefingRecordActions(
                        onMenu = { menuClicks++ },
                        onPreview = {},
                        onOpenSource = {},
                        onContinue = { continueClicks++ },
                        onOpenReason = { reasonClicks++ },
                    ),
                    onPreview = null,
                )
            }
        }

        compose.onNodeWithTag(BRIEFING_AUTHOR_STAMP_TAG).assertIsDisplayed()
        compose.onNodeWithText("本周架构收口与体验打磨").assertIsDisplayed()
        compose.onNodeWithText("基于你昨天多次讨论界面动效与日报排版整理").performScrollTo().assertIsDisplayed()

        compose.onNodeWithTag(BRIEFING_ASK_PILL_TAG).performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription(context.getString(R.string.ux91_daily_why)).performScrollTo().performClick()
        compose.onNodeWithContentDescription(context.getString(R.string.ux91_daily_options)).performClick()

        compose.runOnIdle {
            assertEquals(1, continueClicks)
            assertEquals(1, reasonClicks)
            assertEquals(1, menuClicks)
        }
    }

    @Test
    fun homeBriefingEntryWithStackedPaperEmblemIsClickable() {
        var opened = 0
        compose.setContent {
            MuseTheme {
                DailyBriefingEntry(
                    latestDate = "2026-12-18",
                    unread = true,
                    inCard = true,
                    onClick = { opened++ },
                )
            }
        }

        compose.onNodeWithText(context.getString(R.string.daily_briefing_title)).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, opened) }
    }

    @Test
    fun cornerPeekCardDisplaysUnreadCountAndOpensBriefing() {
        var opened = 0
        compose.setContent {
            MuseTheme {
                BriefingCornerPeekCard(
                    latestDate = "2026-12-18",
                    unreadCount = 3,
                    onClick = { opened++ },
                )
            }
        }

        compose.onNodeWithTag(BRIEFING_CORNER_PEEK_TAG).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.briefing_corner_peek_unread_count, 3)).assertIsDisplayed()
        compose.onNodeWithTag(BRIEFING_CORNER_PEEK_TAG).performClick()
        compose.runOnIdle { assertEquals(1, opened) }
    }
}
