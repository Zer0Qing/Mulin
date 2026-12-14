package io.zer0.muse.ui.screen

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.ui.chat.ConversationListActions
import io.zer0.muse.ui.theme.MuseDrawerSizes
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DrawerFocusDeviceTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun drawerSearchFocusReturnsBeforeDrawerCloses() {
        compose.setContent {
            MuseTheme {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    var visible by remember { mutableStateOf(true) }
                    var query by remember { mutableStateOf("") }
                    val motion = rememberDrawerResumeMotion(visible, false) {}
                    DrawerHomeNavigationOverlay(
                        drawerMotion = motion,
                        resumedTitleId = null,
                        visible = visible,
                        drawerWidth = maxWidth * MuseDrawerSizes.widthFraction,
                        activeCanvas = DrawerHomeCanvas.TASK,
                        currentSessionId = null,
                        openingConversation = false,
                        sessionsLoading = false,
                        sessionsError = null,
                        onRetrySessions = {},
                        sessions = emptyList(),
                        folders = emptyList(),
                        searchQuery = query,
                        onSearchQueryChange = { query = it },
                        onClose = { visible = false },
                        onCreateNewTask = {},
                        onOpenGlobalSearch = {},
                        tools = { emptyList() },
                        onOpenFolder = {},
                        onCreateFolder = { true },
                        onRenameFolder = { _, _ -> true },
                        onMoveFolder = { _, _ -> true },
                        onDeleteFolder = { true },
                        conversationActions = ConversationListActions(
                            { _, _ -> true },
                            { _, _ -> true },
                            { _, _, _ -> true },
                            { _, _ -> true },
                            { true },
                        ),
                        onOpenSession = {},
                        onOpenSettings = {},
                        assistants = emptyList(),
                        activeAssistantId = null,
                        onOpenAssistant = {},
                    )
                }
            }
        }
        val search = compose.onNodeWithContentDescription(
            compose.activity.getString(R.string.classic_home_search_sessions),
        )
        val closeLabel = compose.activity.getString(R.string.home_drawer_close_cd)
        compose.onAllNodesWithContentDescription(closeLabel).assertCountEquals(1)
        search.assertIsFocused()
        search.performClick()
        compose.onNode(hasSetTextAction()).assertIsFocused()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        search.assertIsFocused()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        search.assertDoesNotExist()
    }
}
