package io.zer0.muse.miniphone.ui.misc

import android.content.Context
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.miniphone.R
import io.zer0.muse.miniphone.data.db.entity.MpHolidayEventEntity
import io.zer0.muse.miniphone.ui.misc.MiniPhoneMiscTags.Holiday
import io.zer0.muse.miniphone.ui.theme.MiniPhoneTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/** 节日页：状态由可替换的 Flow 与回调驱动，不碰 Room。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@OptIn(ExperimentalTestApi::class)
class MiniPhoneHolidayScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private val rows = MutableStateFlow(emptyList<MpHolidayEventEntity>())
    private val added = mutableListOf<List<String>>()
    private val deleted = mutableListOf<String>()
    private var backClicks = 0
    private var nextId = 0
    private var failNextWrite = false
    private var writeAttempts = 0

    private fun res(id: Int): String = ApplicationProvider.getApplicationContext<Context>().getString(id)

    private fun event(id: String, dateKey: String, name: String, year: Int) = MpHolidayEventEntity(
        id = id,
        dateKey = dateKey,
        name = name,
        note = "",
        year = year,
    )

    private fun render() {
        compose.setContent {
            MiniPhoneTheme(darkTheme = false) {
                MiniPhoneHolidayScreen(
                    events = rows,
                    onAdd = { dateKey, name, note, year ->
                        writeAttempts += 1
                        if (failNextWrite) {
                            failNextWrite = false
                            error("write failed")
                        }
                        added += listOf(dateKey, name, note, year.toString())
                        rows.value = rows.value + event("h-${nextId++}", dateKey, name, year)
                    },
                    onDelete = { id ->
                        deleted += id
                        rows.value = rows.value.filterNot { it.id == id }
                    },
                    onBack = { backClicks += 1 },
                )
            }
        }
    }

    @Test
    fun `空态提示可见`() {
        render()
        compose.onNodeWithTag(Holiday.LIST).performScrollToIndex(1)
        compose.onNodeWithTag(Holiday.EMPTY).assertIsDisplayed()
        compose.onNodeWithTag(Holiday.PAGE).assertIsDisplayed()
        compose.onNodeWithText(res(R.string.mp_holiday_empty)).assertIsDisplayed()
    }

    @Test
    fun `默认每年重复添加带零年份`() {
        render()
        compose.onNodeWithTag(Holiday.NAME_INPUT).performTextInput("情人节")
        pickDate(month = 2, day = 14)
        compose.onNodeWithTag(Holiday.ADD).performClick()
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag(Holiday.event("h-0")).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(listOf(listOf("02-14", "情人节", "", "0")), added)
    }

    @Test
    fun `切到只一次后添加带正年份`() {
        render()
        compose.onNodeWithTag(Holiday.MODE_ONCE).performClick()
        compose.onNodeWithTag(Holiday.NAME_INPUT).performTextInput("纪念日")
        val year = LocalDate.now().year
        pickDate(month = 2, day = 14, year = year)
        compose.onNodeWithTag(Holiday.ADD).performClick()
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag(Holiday.event("h-0")).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(listOf(listOf("$year-02-14", "纪念日", "", year.toString())), added)
    }

    @Test
    fun `列表区分每年重复与只一次`() {
        rows.value = listOf(event("rec", "02-14", "每年情人节", 0), event("once", "2026-02-14", "一次性纪念日", 2026))
        render()
        val recurring = res(R.string.mp_holiday_recurring)
        val once = res(R.string.mp_holiday_once)
        // 顶部模式选择用的也是这两句话，只数整句会一直成立：断言要落在列表里各自那一行上。
        // The form occupies the first item in the scrollable list.
        compose.onNodeWithTag(Holiday.LIST).performScrollToIndex(1)
        compose.onNodeWithTag(Holiday.event("rec")).assertIsDisplayed()
        compose.onNode(hasTestTag(Holiday.event("rec")) and hasAnyDescendant(hasText(recurring)))
            .assertIsDisplayed()
        compose.onNode(hasTestTag(Holiday.event("rec")) and hasAnyDescendant(hasText(once)))
            .assertDoesNotExist()
        compose.onNodeWithTag(Holiday.LIST).performScrollToIndex(2)
        compose.onNodeWithTag(Holiday.event("once")).assertIsDisplayed()
        compose.onNode(hasTestTag(Holiday.event("once")) and hasAnyDescendant(hasText(once)))
            .assertIsDisplayed()
        compose.onNode(hasTestTag(Holiday.event("once")) and hasAnyDescendant(hasText(recurring)))
            .assertDoesNotExist()
    }

    @Test
    fun `点返回触发回调`() {
        render()
        compose.onNodeWithTag(Holiday.BACK).performClick()
        assertEquals(1, backClicks)
    }

    @Test
    fun `取消日期选择保留上一次确认的闰日`() {
        render()
        compose.onNodeWithTag(Holiday.MODE_RECURRING).assertIsSelected()
        compose.onNodeWithTag(Holiday.NAME_INPUT).performTextInput("Leap day")
        pickDate(month = 2, day = 29)
        openPicker()
        compose.onNodeWithTag(Holiday.PICKER_YEAR).assertDoesNotExist()
        compose.onNodeWithTag(Holiday.day(29)).assertIsSelected()
        selectMonth(4)
        compose.onNodeWithTag(Holiday.day(30)).performScrollTo().performClick()
        compose.onNodeWithTag(Holiday.PICKER_CANCEL).performScrollTo().performClick()
        compose.onNodeWithTag(Holiday.PICKER).assertDoesNotExist()

        compose.onNodeWithTag(Holiday.ADD).performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(listOf(listOf("02-29", "Leap day", "", "0")), added)
        }
    }

    @Test
    fun `取消首选日期后保存仍不可用且两个模式的日期独立`() {
        render()
        compose.onNodeWithTag(Holiday.NAME_INPUT).performTextInput("Date")
        openPicker()
        compose.onNodeWithTag(Holiday.PICKER_CANCEL).performScrollTo().performClick()
        compose.onNodeWithTag(Holiday.ADD).assertIsNotEnabled()

        pickDate(month = 2, day = 29)
        compose.onNodeWithTag(Holiday.MODE_ONCE).performClick().assertIsSelected()
        compose.onNodeWithTag(Holiday.ADD).assertIsNotEnabled()
        pickDate(month = 4, day = 7)
        compose.onNodeWithTag(Holiday.MODE_RECURRING).performClick().assertIsSelected()
        openPicker()
        compose.onNodeWithTag(Holiday.day(29)).assertIsSelected()
        compose.onNodeWithTag(Holiday.PICKER_CANCEL).performScrollTo().performClick()

        compose.onNodeWithTag(Holiday.MODE_ONCE).performClick()
        openPicker()
        compose.onNodeWithTag(Holiday.PICKER_YEAR).assertIsDisplayed()
        compose.onNodeWithTag(Holiday.day(7)).assertIsSelected()
    }

    @Test
    fun `写入失败后保留名称日期备注并允许原样重试`() {
        failNextWrite = true
        render()
        compose.onNodeWithTag(Holiday.NAME_INPUT).performTextInput("Anniversary")
        compose.onNodeWithTag(Holiday.NOTE_INPUT).performTextInput("Keep this")
        pickDate(month = 2, day = 29)
        val add = compose.onNodeWithTag(Holiday.ADD)
        add.performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(1, writeAttempts)
            assertEquals(emptyList<List<String>>(), added)
        }
        add.assertIsEnabled()
        openPicker()
        compose.onNodeWithTag(Holiday.day(29)).assertIsSelected()
        compose.onNodeWithTag(Holiday.PICKER_CONFIRM).performScrollTo().performClick()
        add.performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(2, writeAttempts)
            assertEquals(listOf(listOf("02-29", "Anniversary", "Keep this", "0")), added)
        }
        add.assertIsNotEnabled()
    }

    @Test
    fun `更改一次性闰年时选中的闰日调整为有效日期`() {
        var confirmed: LocalDate? = null
        compose.setContent {
            MiniPhoneTheme(darkTheme = false) {
                HolidayDatePicker(
                    once = true,
                    initial = LocalDate.of(2028, 2, 29),
                    onDismiss = {},
                    onConfirm = { confirmed = it },
                )
            }
        }
        selectYear(2029)
        compose.onNodeWithTag(Holiday.day(29)).assertDoesNotExist()
        compose.onNodeWithTag(Holiday.day(28)).assertIsSelected()
        compose.onNodeWithTag(Holiday.PICKER_CONFIRM).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(LocalDate.of(2029, 2, 28), confirmed) }
    }

    private fun openPicker() {
        compose.onNodeWithTag(Holiday.DATE_INPUT)
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.ContentDescription,
                    listOf(res(R.string.mp_holiday_date_label)),
                ),
            )
            .performScrollTo()
            .performClick()
    }

    private fun pickDate(month: Int, day: Int, year: Int? = null) {
        openPicker()
        if (year != null) selectYear(year)
        selectMonth(month)
        compose.onNodeWithTag(Holiday.day(day)).performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithTag(Holiday.PICKER_CONFIRM).performScrollTo().performClick()
    }

    private fun selectMonth(month: Int) {
        compose.onNodeWithTag(Holiday.PICKER_MONTH).performScrollTo().performClick()
        selectOption(Holiday.month(month))
    }

    private fun selectYear(year: Int) {
        compose.onNodeWithTag(Holiday.PICKER_YEAR).performScrollTo().performClick()
        selectOption(Holiday.year(year))
    }

    private fun selectOption(tag: String) {
        compose.onNode(hasClickAction() and hasAnyDescendant(hasTestTag(tag)), useUnmergedTree = true)
            .performScrollTo()
            .performClick()
    }
}
