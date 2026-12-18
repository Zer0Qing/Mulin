package io.zer0.muse.ui.agentbot

import android.app.Application
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.WorkspaceCandidateAction
import io.zer0.muse.data.agentbot.WorkspaceCandidateSaveState
import io.zer0.muse.workspace.WorkspaceFileSnapshot
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class WorkspaceCandidateActionsComposeTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Application>()
    private val target = WorkspaceFileSnapshot.missing("mount", "report.txt", null, "local")

    @Test fun conflictOffersCompareSaveCopyAndCancel() {
        val actions = mutableListOf<WorkspaceCandidateAction>()
        var cancelled = false
        compose.setContent {
            WorkspaceCandidateActions(WorkspaceCandidateSaveState.Conflict(target), false, false, actions::add) {
                cancelled = true
            }
        }
        compose.onNodeWithText(context.getString(R.string.workspace_candidate_compare)).assertIsEnabled().performClick()
        compose.onNodeWithText(context.getString(R.string.chat_annotation_save_copy)).performClick()
        compose.onNodeWithText(context.getString(R.string.common_cancel)).performClick()
        compose.runOnIdle {
            assertEquals(listOf(WorkspaceCandidateAction.COMPARE, WorkspaceCandidateAction.SAVE_COPY), actions)
            assertEquals(true, cancelled)
        }
    }

    @Test fun originalPreviewShowsFilenameAndConflictThenUsesExistingReaderForDiff() {
        val receipt = io.zer0.muse.data.agentbot.WorkspaceCandidateReceipt(
            io.zer0.muse.data.agentbot.WorkspaceCandidateOwner("task", "bot", "session", "run", 1, "report.txt", ""),
            WorkspaceCandidateSaveState.Conflict(target),
        )
        val preview = io.zer0.muse.data.agentbot.AgentBotUiState.CandidatePreview(
            stagedId = "cand-1", targetRef = "folder/report.txt", content = "draft contents",
            verificationState = "conflicted", taskRevision = 1, truncated = false, workspaceReceipt = receipt,
        )
        val presented = androidx.compose.runtime.mutableStateOf(preview)
        compose.setContent {
            AgentWorkspaceCandidatePreview(
                presented.value,
                onAction = { presented.value = preview.copy(comparisonDiff = "@@ -1 +1 @@\n-original\n+draft") },
                onCloseComparison = { presented.value = preview },
                onCancel = {},
            )
        }
        compose.onNodeWithText("report.txt").assertExists()
        compose.onNodeWithText(context.getString(R.string.workspace_candidate_changed)).assertExists()
        compose.onNodeWithText(context.getString(R.string.workspace_candidate_compare)).performClick()
        compose.onNodeWithText("@@ -1 +1 @@", substring = true).assertExists()
        compose.onNodeWithText(context.getString(R.string.chat_annotation_save_copy)).assertDoesNotExist()
    }

    @Test fun unknownOffersOnlyReadbackAndCancel() {
        val actions = mutableListOf<WorkspaceCandidateAction>()
        compose.setContent {
            WorkspaceCandidateActions(WorkspaceCandidateSaveState.CheckRequired(target, copy = false), false, false, actions::add) {}
        }
        compose.onNodeWithText(context.getString(R.string.chat_annotation_save_copy)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.workspace_candidate_compare)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.workspace_candidate_check)).performClick()
        compose.runOnIdle { assertEquals(listOf(WorkspaceCandidateAction.CHECK), actions) }
    }

    @Test fun busySaveDisablesDuplicateSubmission() {
        compose.setContent {
            WorkspaceCandidateActions(WorkspaceCandidateSaveState.Conflict(target), true, false, {}) {}
        }
        compose.onNodeWithText(context.getString(R.string.chat_annotation_save_copy)).assertIsNotEnabled()
        compose.onNodeWithText(context.getString(R.string.common_cancel)).assertIsEnabled()
    }
}
