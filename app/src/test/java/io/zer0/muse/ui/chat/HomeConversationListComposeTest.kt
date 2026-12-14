package io.zer0.muse.ui.chat

import android.app.Application
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.R
import io.zer0.muse.data.knowledge.KnowledgeDocDao
import io.zer0.muse.data.session.FolderEntity
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "zh-rCN-w390dp-h840dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeConversationListComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val knowledge = mockk<KnowledgeDocDao> {
        every { observeUserVisibleCount() } returns flowOf(0)
    }
    private val actions = mockk<ConversationListActions>(relaxed = true)

    @Test
    fun skeletonGroupReportsOneProgressNodeUntilSuccessFailureOrEmpty() {
        val resolver = compose.activity.contentResolver
        val previousScale = Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        try {
            var read by mutableStateOf(CompletableDeferred<Result<List<SessionEntity>>>())
            var result by mutableStateOf<Result<List<SessionEntity>>?>(null)
            var retries = 0
            fun startRead() {
                result = null
                read = CompletableDeferred()
            }
            compose.setContent {
                MuseTheme {
                    LaunchedEffect(read) { result = read.await() }
                    ChatListScreen(
                        sessions = result?.getOrNull().orEmpty(),
                        folders = emptyList(),
                        currentSessionId = null,
                        onSelect = {},
                        onCreate = {},
                        actions = actions,
                        onCreateFolder = { false },
                        onRenameFolder = { _, _ -> false },
                        onDeleteFolder = { false },
                        onToggleFolderExpanded = { _, _ -> },
                        onEditTaskSessions = { _, _, _ -> },
                        showListToolbar = false,
                        classic = true,
                        hasVisibleCreateAction = true,
                        isSessionsLoading = result == null,
                        sessionsError = result?.exceptionOrNull()?.message,
                        onRetryLoadSessions = {
                            retries++
                            startRead()
                        },
                        knowledgeDocDao = knowledge,
                    )
                }
            }

            val progress = compose.onAllNodes(
                SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate),
                useUnmergedTree = true,
            )
            val empty = compose.onNodeWithText(label(R.string.chat_list_no_recent_title))
            val loaded = compose.onNodeWithText("Loaded conversation")
            val failure = compose.onNodeWithText("Failed to read conversations")
            progress.assertCountEquals(1)
            empty.assertDoesNotExist()

            compose.runOnIdle { read.complete(Result.success(listOf(SessionEntity("c1", "Loaded conversation", 1L, 1L)))) }
            progress.assertCountEquals(0)
            loaded.assertIsDisplayed()

            compose.runOnIdle { startRead() }
            progress.assertCountEquals(1)
            compose.runOnIdle { read.complete(Result.failure(IllegalStateException("Failed to read conversations"))) }
            progress.assertCountEquals(0)
            failure.assertIsDisplayed()
            empty.assertDoesNotExist()

            compose.onNodeWithText(label(R.string.common_retry)).performClick()
            compose.runOnIdle { assertEquals(1, retries) }
            progress.assertCountEquals(1)
            compose.runOnIdle { read.complete(Result.success(emptyList())) }
            progress.assertCountEquals(0)
            failure.assertDoesNotExist()
            empty.assertIsDisplayed()
        } finally {
            Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, previousScale)
        }
    }

    @Test
    fun emptyRecentListOffersCreateOnlyWhenTheDockHasNoCreateAction() {
        var dockHasCreateAction by mutableStateOf(false)
        var sessions by mutableStateOf(emptyList<SessionEntity>())
        var folders by mutableStateOf(emptyList<FolderEntity>())
        var creates = 0
        compose.setContent {
            MuseTheme {
                ChatListScreen(
                    sessions = sessions,
                    folders = folders,
                    currentSessionId = null,
                    onSelect = {},
                    onCreate = { creates++ },
                    actions = actions,
                    onCreateFolder = { false },
                    onRenameFolder = { _, _ -> false },
                    onDeleteFolder = { false },
                    onToggleFolderExpanded = { _, _ -> },
                    onEditTaskSessions = { _, _, _ -> },
                    showListToolbar = false,
                    classic = true,
                    hasVisibleCreateAction = dockHasCreateAction,
                    knowledgeDocDao = knowledge,
                )
            }
        }

        val create = compose.onNodeWithText(label(R.string.home_drawer_mode_new_task))
        val empty = compose.onNodeWithText(label(R.string.chat_list_no_recent_title))
        create.assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .performClick()
        empty.assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(1, creates)
            dockHasCreateAction = true
        }

        create.assertDoesNotExist()
        empty.assertIsDisplayed().assert(!hasClickAction())
        compose.runOnIdle {
            sessions = listOf(SessionEntity("p", "Pinned conversation", 1L, 1L, pinned = true))
            folders = listOf(FolderEntity("f", "Projects"))
        }
        compose.onNodeWithText("Pinned conversation").assertIsDisplayed()
        compose.onNodeWithText("Projects").assertIsDisplayed()
        empty.assertDoesNotExist()
        create.assertDoesNotExist()
    }

    private fun label(id: Int): String = compose.activity.getString(id)
}
