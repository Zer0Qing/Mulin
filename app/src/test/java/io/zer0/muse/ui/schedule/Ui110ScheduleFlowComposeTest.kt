package io.zer0.muse.ui.schedule

import android.app.Application
import android.content.Context
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.schedule.AutomationConfig
import io.zer0.muse.data.schedule.ScheduledTaskDao
import io.zer0.muse.data.schedule.ScheduledTaskExecutionDao
import io.zer0.muse.schedule.ScheduledTaskRunner
import io.zer0.muse.schedule.deviceDisplayName
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Ui110ScheduleFlowComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val dao = mockk<ScheduledTaskDao>()
    private val executionDao = mockk<ScheduledTaskExecutionDao>()
    private val assistants = mockk<AssistantRepository>()
    private val runner = mockk<ScheduledTaskRunner>()

    @Before fun setUp() {
        every { dao.observeAll() } returns flowOf(emptyList())
        coEvery { dao.getAll() } returns emptyList()
        coEvery { dao.listChainCandidates(any()) } returns emptyList()
        coEvery { dao.createFromConfirmedSchedule(any()) } returns false
        every { assistants.observeAll } returns flowOf(listOf(AssistantEntity(id = "default", name = "Assistant")))
        startKoin {
            modules(
                module {
                    single { dao }
                    single { executionDao }
                    single { assistants }
                    single { runner }
                },
            )
        }
    }

    @After fun tearDown() = stopKoin()

    @Test fun parsedWeekdaysAreReadableBeforePreviewAndEditedCronNeedsFinalConfirmation() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val workdays = context.getString(R.string.schedule_cron_workday, "12:30")
        val originalCron = "30 12 * * 1-5"
        val editedCron = "*/15 12 * * 1,5-6"
        compose.setContent { MaterialTheme { ScheduledTasksScreen(onBack = {}) } }

        node(R.string.schedule_new_task).performClick()
        node(R.string.ui107_schedule_use_daily_example).performScrollTo().performClick()
        node(R.string.ui107_schedule_parse_and_edit).performClick()

        node(R.string.schedule_edit_title).assertIsDisplayed()
        compose.onNodeWithText(workdays).performScrollTo().assertIsDisplayed()
        node(R.string.ui106_schedule_review).assertDoesNotExist()
        node(R.string.ui107_schedule_preview_task).performClick()

        node(R.string.ui106_schedule_review).assertIsDisplayed()
        compose.onNodeWithText(workdays).performScrollTo().assertIsDisplayed()
        coVerify(exactly = 0) { dao.createFromConfirmedSchedule(any()) }

        node(R.string.common_edit).performClick()
        compose.onNode(hasSetTextAction() and hasText(originalCron))
            .performScrollTo()
            .performTextReplacement(editedCron)
        node(R.string.ui107_schedule_preview_task).performClick()

        compose.onNodeWithText(editedCron).performScrollTo().assertIsDisplayed()
        coVerify(exactly = 0) { dao.createFromConfirmedSchedule(any()) }

        node(R.string.schedule_create_btn).performClick()
        compose.waitForIdle()
        coVerify(exactly = 1) {
            dao.createFromConfirmedSchedule(match { it.interval == "cron" && it.cronExpr == editedCron })
        }
    }

    @Test fun reminderRequestPreviewsDevicePermissionAndCreatesNotifyOnlyTask() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val saved = mutableListOf<io.zer0.muse.data.schedule.ScheduledTaskEntity>()
        coEvery { dao.createFromConfirmedSchedule(any()) } answers {
            saved.add(firstArg<io.zer0.muse.data.schedule.ScheduledTaskEntity>())
            true
        }
        compose.setContent { MaterialTheme { ScheduledTasksScreen(onBack = {}) } }

        node(R.string.schedule_new_task).performClick()
        node(R.string.audit08_schedule_use_reminder_example).performScrollTo().performClick()
        node(R.string.ui107_schedule_parse_and_edit).performClick()
        node(R.string.schedule_edit_title).assertIsDisplayed()
        node(R.string.ui107_schedule_preview_task).performClick()

        val device = deviceDisplayName(
            Build.MANUFACTURER,
            Build.MODEL,
            context.getString(R.string.audit08_schedule_device_unknown),
        )
        compose.onNodeWithText(context.getString(R.string.audit08_schedule_device, device))
            .performScrollTo()
            .assertIsDisplayed()
        compose.onNodeWithText(
            context.getString(
                R.string.audit08_schedule_permission,
                context.getString(R.string.audit08_schedule_permission_notify),
            ),
        ).performScrollTo().assertIsDisplayed()
        node(R.string.audit08_schedule_reminder_no_model).performScrollTo().assertIsDisplayed()

        node(R.string.schedule_create_btn).performClick()
        compose.waitForIdle()
        val created = saved.single()
        org.junit.Assert.assertEquals(AutomationConfig.Action.NOTIFY, created.actionType)
        org.junit.Assert.assertEquals("take medicine", created.prompt)
        org.junit.Assert.assertTrue(created.actionConfigJson.contains("\"message\""))
        val notification = io.zer0.muse.data.schedule.decodeScheduledAction(created.actionType, created.actionConfigJson)
        require(notification is io.zer0.muse.data.schedule.ScheduledTaskAction.Notification)
        org.junit.Assert.assertEquals("take medicine", notification.message)
    }

    private fun node(resId: Int) = compose.onNodeWithText(
        ApplicationProvider.getApplicationContext<Context>().getString(resId),
    )
}
