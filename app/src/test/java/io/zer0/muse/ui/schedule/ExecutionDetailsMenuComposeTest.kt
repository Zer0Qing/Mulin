package io.zer0.muse.ui.schedule

import android.app.Application
import android.content.ClipboardManager
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.schedule.ScheduleRunSource
import io.zer0.muse.data.schedule.ScheduleRunStage
import io.zer0.muse.data.schedule.ScheduledTaskDao
import io.zer0.muse.data.schedule.ScheduledTaskEntity
import io.zer0.muse.data.schedule.ScheduledTaskExecutionDao
import io.zer0.muse.data.schedule.ScheduledTaskExecutionEntity
import io.zer0.muse.schedule.GroupTaskBinding
import io.zer0.muse.schedule.ScheduledTaskRunner
import io.zer0.muse.schedule.Ui107GroupScheduledTask
import io.zer0.muse.ui.common.feedback.MUSE_DIALOG_CARD_TAG
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.navigation.LocalUi107Navigation
import io.zer0.muse.ui.navigation.Ui107Navigation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-w390dp-h840dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ExecutionDetailsMenuComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val task = ScheduledTaskEntity("task", "Daily digest", prompt = "Summarize", enabled = false)
    private val receipt = ScheduledTaskExecutionEntity("exec-ui107-auto~original", task.id, replySummary = "Original result")
    private val retryId = ScheduleRunSource.retryId(task.id, receipt.id)
    private val executions = mockk<ScheduledTaskExecutionDao> {
        every { observeByTaskId(task.id, any()) } returns flowOf(emptyList())
    }

    @After
    fun clearToast() = MuseToast.clear()

    @Test
    fun closeStaysAvailableWhileCopyRequiresAReceiptAndRetryCanOpenItsOwnRecord() {
        val failRead = CompletableDeferred<Unit>()
        val stored = MutableStateFlow<ScheduledTaskExecutionEntity?>(null)
        val retried = MutableStateFlow<ScheduledTaskExecutionEntity?>(null)
        var reads = 0
        every { executions.observeExecution(task.id, receipt.id) } returns flow {
            if (++reads == 1) {
                failRead.await()
                error("Receipt read fixture")
            }
            emitAll(stored)
        }
        every { executions.observeExecution(task.id, retryId) } returns retried
        var modelOpens = 0
        showTask(onModels = { modelOpens++ })

        val close = dialogText(R.string.common_close)
        close.assertIsDisplayed().assertIsEnabled()
        more().assertDoesNotExist()
        compose.runOnIdle { failRead.complete(Unit) }
        dialogText(R.string.common_load_failed).assertExists()
        close.assertIsEnabled()
        more().assertDoesNotExist()
        dialogText(R.string.common_retry).performClick()
        dialogText(R.string.schedule_execution_not_found).assertExists()
        close.assertIsEnabled()
        more().assertDoesNotExist()

        val unknown = receipt.copy(status = "unknown", errorMessage = ScheduleRunStage.MODEL.encode("Model result unknown"))
        compose.runOnIdle { stored.value = unknown }
        dialogText(R.string.agent_bot_status_unknown).assertExists()
        dialogText(R.string.ui107_schedule_retry).assertDoesNotExist()
        dialogText(R.string.ui107_schedule_model_settings).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, modelOpens) }

        compose.runOnIdle { stored.value = unknown.copy(status = "failed") }
        dialogText(R.string.agent_bot_status_failed).assertExists()
        dialogText(R.string.ui107_schedule_retry).assertIsEnabled()
        assertCopies(receipt.id)

        compose.runOnIdle { retried.value = receipt.copy(id = retryId, replySummary = "Retry result") }
        dialogText(R.string.ui107_schedule_retry).assertDoesNotExist()
        every { executions.observeExecution(task.id, ScheduleRunSource.retryId(task.id, retryId)) } returns flowOf(null)
        dialogText(R.string.ui107_schedule_open_retry).performScrollTo().performClick()
        compose.onNodeWithText("Retry result").assertExists()
        assertCopies(retryId)
        close.performClick()
        dialogText(R.string.schedule_execution_details).assertDoesNotExist()
    }

    @Test
    fun retryStillOpensReviewBeforeItCanStartAnotherRun() {
        val failed = receipt.copy(status = "failed", errorMessage = ScheduleRunStage.MODEL.encode("Model unavailable"))
        every { executions.observeExecution(task.id, receipt.id) } returns flowOf(failed)
        every { executions.observeExecution(task.id, retryId) } returns flowOf(null)
        coEvery { executions.queryByTaskId(task.id, 100) } returns listOf(failed)
        coEvery { executions.getExecution(task.id, receipt.id) } returns failed
        coEvery { executions.getExecution(task.id, retryId) } returns null
        showTask()

        dialogText(R.string.ui107_schedule_retry).performScrollTo().performClick()
        dialogText(R.string.ui107_schedule_retry_effect).performScrollTo().assertIsDisplayed()
        dialogText(R.string.ui107_schedule_confirm_retry).assertIsEnabled()
        dialogText(R.string.common_cancel).performClick()
        dialogText(R.string.ui107_schedule_confirm_retry).assertDoesNotExist()
    }

    @Test
    fun permissionExpiredFailureShowsReasonAndSafeBoundaryWithoutRetry() {
        val expired = receipt.copy(
            status = ScheduledTaskRunner.STATUS_PERMISSION_EXPIRED,
            errorMessage = ScheduleRunStage.MODEL.encode("授权已过期"),
        )
        every { executions.observeExecution(task.id, receipt.id) } returns flowOf(expired)
        every { executions.observeExecution(task.id, retryId) } returns flowOf(null)
        showTask()

        dialogText(R.string.audit08_schedule_permission_expired).assertExists()
        compose.onNodeWithText(
            compose.activity.getString(R.string.audit08_schedule_failure_reason, "授权已过期"),
        ).assertExists()
        dialogText(R.string.audit08_schedule_pause_reason_disabled).performScrollTo().assertIsDisplayed()
        dialogText(R.string.audit08_schedule_retry_permission).performScrollTo().assertIsDisplayed()
        dialogText(R.string.ui107_schedule_retry).assertDoesNotExist()
    }

    @Test
    fun completedGroupReceiptKeepsItsResultAndOpensTheOriginalGroupMessage() {
        val groupTask = task.copy(
            actionType = Ui107GroupScheduledTask.ACTION_TYPE,
            assistantId = "writer",
            actionConfigJson = GroupTaskBinding("group", 1, "writer", 2).encode(),
        )
        every { executions.observeExecution(task.id, receipt.id) } returns flowOf(receipt)
        every { executions.observeExecution(task.id, retryId) } returns flowOf(null)
        val opened = mutableListOf<Triple<String, String, String?>>()
        val navigation = Ui107Navigation(
            openLocalModels = {}, openModelProviders = {}, openGroup = {},
            openGroupMessage = { group, message, anchor -> opened.add(Triple(group, message, anchor)) },
            openScheduledTask = { _, _ -> }, openKnowledge = {}, openKnowledgeDocument = {},
            openProfile = {}, openQuickNotes = {}, openTranslation = {}, openArtifacts = {},
        )
        showTask(groupTask, navigation)
        compose.onNodeWithText(receipt.replySummary).assertIsDisplayed()
        assertCopies(receipt.id)
        dialogText(R.string.ui107_schedule_open_group_result).performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(listOf(Triple("group", Ui107GroupScheduledTask.resultMessageId(receipt.id), null)), opened)
        }
    }

    private fun assertCopies(id: String) {
        val copy = compose.onNodeWithText(compose.activity.getString(R.string.schedule_copy_execution_id))
        copy.assertDoesNotExist()
        more().assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .performScrollTo().performClick()
        copy.assertIsDisplayed().performClick()
        compose.runOnIdle {
            val clipboard = checkNotNull(compose.activity.getSystemService(ClipboardManager::class.java))
            assertEquals(id, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
            assertEquals(compose.activity.getString(R.string.chat_copied_toast), MuseToast.message.value?.text)
        }
        copy.assertDoesNotExist()
    }

    private fun showTask(
        selectedTask: ScheduledTaskEntity = task,
        navigation: Ui107Navigation? = null,
        onModels: (() -> Unit)? = null,
    ) {
        val dao = mockk<ScheduledTaskDao> {
            every { observeAll() } returns flowOf(listOf(selectedTask))
            coEvery { getById(selectedTask.id) } returns selectedTask
        }
        val assistants = mockk<AssistantRepository> { every { observeAll } returns flowOf(emptyList()) }
        val runner = mockk<ScheduledTaskRunner>()
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalUi107Navigation provides navigation) {
                    ScheduledTasksScreen(
                        onBack = {}, initialTaskId = selectedTask.id, initialExecutionId = receipt.id,
                        dao = dao, executionDao = executions, assistantRepository = assistants, runner = runner,
                        onOpenModels = onModels,
                    )
                }
            }
        }
    }

    private fun more() = compose.onNode(
        hasContentDescription(compose.activity.getString(R.string.action_more)) and hasAnyAncestor(hasTestTag(MUSE_DIALOG_CARD_TAG)),
    )

    private fun dialogText(id: Int) = compose.onNode(
        hasText(compose.activity.getString(id)) and hasAnyAncestor(hasTestTag(MUSE_DIALOG_CARD_TAG)),
    )
}
