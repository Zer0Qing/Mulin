package io.zer0.muse.ui.common.form

import android.app.Application
import android.text.format.DateFormat
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-rUS-w420dp-h900dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MuseCalendarGridComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun reverseWhileTurningKeepsOneActiveMonthAndTheNavigationFocus() {
        val today = LocalDate.of(2026, 3, 18)
        var month by mutableStateOf(YearMonth.from(today))
        var selected by mutableStateOf(today)
        compose.setContent {
            MuseTheme(darkTheme = false) {
                MuseMotion.WithAnimatorScale(1f) {
                    Column {
                        MuseTactileButton(
                            icon = MuseIcons.chevronRight,
                            contentDescription = "Advance",
                            onClick = { month = month.plusMonths(1) },
                        )
                        MuseCalendarGrid(month, selected, today, onDateChange = { selected = it })
                    }
                }
            }
        }

        focusKeyboardWindow()
        val advance = compose.onNodeWithContentDescription("Advance")
        advance.performSemanticsAction(SemanticsActions.RequestFocus) { assertTrue(it()) }
        advance.assertIsFocused()
        compose.mainClock.autoAdvance = false
        try {
            advance.performClick()
            compose.mainClock.advanceTimeBy(48)
            dateNode(today).assertDoesNotExist()
            dateNode(today.plusMonths(1)).assertIsDisplayed()
            advance.assertIsFocused()

            compose.runOnIdle { month = month.minusMonths(1) }
            compose.mainClock.advanceTimeByFrame()
            dateNode(today.plusMonths(1)).assertDoesNotExist()
            dateNode(today).assertIsSelected()
            advance.assertIsFocused()

            val newDay = today.minusDays(1)
            dateNode(newDay).performTouchInput { click(center) }
            compose.mainClock.advanceTimeByFrame()
            dateNode(newDay).assertIsSelected()
            dateNode(today).assertIsNotSelected()
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test fun reducedMotionCommitsSelectionOnANarrowGridWithFutureDaysDisabled() {
        val today = LocalDate.of(2026, 3, 27)
        val calls = mutableListOf<LocalDate>()
        var selected by mutableStateOf(today.minusDays(1))
        compose.setContent {
            MuseTheme(darkTheme = false) {
                MuseMotion.WithAnimatorScale(0f) {
                    Box(Modifier.width(240.dp)) {
                        MuseCalendarGrid(
                            month = YearMonth.from(today),
                            selection = selected,
                            today = today,
                            latest = today,
                            onDateChange = {
                                calls.add(it)
                                selected = it
                            },
                        )
                    }
                }
            }
        }

        val future = dateNode(today.plusDays(1))
        future.performScrollTo().assertIsDisplayed().assertIsNotEnabled()
        future.performTouchInput { click(center) }
        compose.runOnIdle { assertEquals(emptyList<LocalDate>(), calls) }

        dateNode(today).performScrollTo().performClick().assertIsSelected()
        dateNode(today.minusDays(1)).assertIsNotSelected()
        compose.runOnIdle { assertEquals(listOf(today), calls) }
    }

    private fun focusKeyboardWindow() {
        compose.runOnIdle {
            val controller = ReflectionHelpers.getField<ActivityController<ComponentActivity>>(
                shadowOf(compose.activity),
                "controller",
            )
            controller.windowFocusChanged(true)
            InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
            ReflectionHelpers.callInstanceMethod<Unit>(
                compose.activity.window.decorView.viewTreeObserver,
                "dispatchOnTouchModeChanged",
                ClassParameter.from(Boolean::class.java, false),
            )
        }
        compose.mainClock.advanceTimeByFrame()
    }

    private fun dateNode(date: LocalDate) = compose.onNodeWithContentDescription(
        date.format(DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(Locale.US, "yMMMMEEEEd"), Locale.US)),
    )
}
