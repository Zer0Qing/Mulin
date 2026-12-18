package io.zer0.muse.ui

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.data.session.FolderEntity
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.ui.chat.ChatFolderRow
import io.zer0.muse.ui.chat.ListNameDialog
import io.zer0.muse.ui.screen.FolderDetailScreen
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 38/文件夹详情页：空文件夹给出可读空态 + 两个动作入口，不再"建了没用"。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "zh-rCN")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FolderDetailScreenTest {

    @get:Rule
    val rule = createComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun `空文件夹显示空态与新建添加入口`() {
        rule.setContent {
            MaterialTheme {
                FolderDetailScreen(
                    folderName = "旅行",
                    parentPath = null,
                    childFolders = emptyList(),
                    sessions = emptyList(),
                    ungroupedSessions = emptyList(),
                    creatingSession = false,
                    onBack = {},
                    onOpenFolder = {},
                    onOpenSession = { true },
                    onSessionOpened = {},
                    onCreateInFolder = {},
                    onAddSession = { true },
                    onRemoveSession = { true },
                )
            }
        }
        rule.onNodeWithText(context.getString(R.string.folder_detail_empty_title)).assertExists()
        rule.onNodeWithText(context.getString(R.string.folder_detail_new_here)).assertExists()
        rule.onNodeWithText(context.getString(R.string.folder_detail_add_existing)).assertExists()
    }

    @Test
    fun `从文件夹打开子目录并能搜索要添加的对话`() {
        var opened = ""
        var added = ""
        rule.setContent {
            MaterialTheme {
                FolderDetailScreen(
                    folderName = "旅行",
                    parentPath = "个人",
                    childFolders = listOf(FolderEntity(id = "child", name = "周边")),
                    sessions = emptyList(),
                    ungroupedSessions = listOf(
                        SessionEntity(id = "s1", title = "周末计划", createdAt = 0, updatedAt = 0, lastMessagePreview = "车票"),
                        SessionEntity(id = "s2", title = "下周行程", createdAt = 0, updatedAt = 0),
                    ),
                    creatingSession = false,
                    onBack = {},
                    onOpenFolder = { opened = it },
                    onOpenSession = { true },
                    onSessionOpened = {},
                    onCreateInFolder = {},
                    onAddSession = {
                        added = it
                        true
                    },
                    onRemoveSession = { true },
                )
            }
        }
        rule.onNodeWithText("周边").performClick()
        assertEquals("child", opened)
        rule.onNodeWithText(context.getString(R.string.folder_detail_empty_title)).assertDoesNotExist()
        rule.onNodeWithText(context.getString(R.string.folder_detail_add_existing)).performClick()
        rule.onNode(hasSetTextAction()).performTextInput("车票")
        rule.onNodeWithText("下周行程").assertDoesNotExist()
        rule.onNodeWithText("周末计划").performClick()
        rule.runOnIdle { assertEquals("s1", added) }
    }

    @Test
    fun `a failed folder save leaves the entered name and retries it once`() {
        val showing = mutableStateOf(true)
        val firstWrite = CompletableDeferred<Boolean>()
        val attempts = mutableListOf<String>()
        rule.setContent {
            MaterialTheme {
                if (showing.value) {
                    ListNameDialog("Folder", "", "Create", onDismiss = { showing.value = false }) { name ->
                        attempts += name
                        attempts.size != 1 || firstWrite.await()
                    }
                }
            }
        }
        rule.onNodeWithText("Create").assertIsNotEnabled()
        rule.onNode(hasSetTextAction()).performTextInput("  Travel plans  ")
        rule.onNodeWithText("Create").performClick()
        rule.onNodeWithText("Create").assertIsNotEnabled()
        firstWrite.complete(false)
        rule.onNodeWithText(context.getString(R.string.common_save_failed)).assertExists()
        rule.onNodeWithText("  Travel plans  ").assertExists()
        rule.onNodeWithText("Create").performClick()
        rule.onNodeWithText("Create").assertDoesNotExist()
        rule.runOnIdle { assertEquals(listOf("Travel plans", "Travel plans"), attempts) }
    }

    @Test
    fun `failed add preserves search and only a successful move leaves the picker`() {
        var attempts = 0
        rule.setContent {
            MaterialTheme {
                FolderDetailScreen(
                    folderName = "旅行",
                    parentPath = null,
                    childFolders = emptyList(),
                    sessions = emptyList(),
                    ungroupedSessions = listOf(SessionEntity("chat", "周末计划", 1L, 1L, lastMessagePreview = "车票")),
                    creatingSession = false,
                    onBack = {},
                    onOpenFolder = {},
                    onOpenSession = { true },
                    onSessionOpened = {},
                    onCreateInFolder = {},
                    onAddSession = { ++attempts > 1 },
                    onRemoveSession = { true },
                )
            }
        }

        rule.onNodeWithText(context.getString(R.string.folder_detail_add_existing)).performClick()
        rule.onNode(hasSetTextAction()).performTextInput("车票")
        rule.onNodeWithText("周末计划").performClick()
        rule.onNodeWithText(context.getString(R.string.folder_detail_add_failed)).assertExists()
        rule.onNode(hasSetTextAction()).assert(
            androidx.compose.ui.test.SemanticsMatcher.expectValue(
                androidx.compose.ui.semantics.SemanticsProperties.EditableText,
                androidx.compose.ui.text.AnnotatedString("车票"),
            ),
        )
        rule.onNodeWithText("周末计划").performClick()
        rule.onNodeWithText("旅行").assertExists()
        rule.onNode(hasSetTextAction()).assertDoesNotExist()
        rule.runOnIdle { assertEquals(2, attempts) }
    }

    @Test
    fun `visible folder actions keep delete confirmation open until the operation succeeds`() {
        val folder = FolderEntity("folder", "旅行")
        val exists = mutableStateOf(true)
        var attempts = 0
        rule.setContent {
            MaterialTheme {
                if (exists.value) {
                    ChatFolderRow(
                        folder = folder,
                        folders = listOf(folder),
                        sessionCount = 1,
                        onMoveFolder = { _, _ -> true },
                        onSelectFolder = {},
                        onRenameFolder = { _, _ -> true },
                        onDeleteFolder = {
                            attempts++
                            if (attempts > 1) exists.value = false
                            !exists.value
                        },
                    )
                }
            }
        }

        rule.onNodeWithContentDescription(context.getString(R.string.chat_list_item_more_actions, folder.name)).performClick()
        rule.onNodeWithText(context.getString(R.string.common_delete)).performClick()
        val confirmation = context.getString(R.string.chat_list_delete_folder_confirm, folder.name)
        rule.onNodeWithText(confirmation).assertExists()
        rule.onNodeWithText(context.getString(R.string.common_delete)).performClick()
        rule.onNodeWithText(context.getString(R.string.chat_message_delete_failed)).assertExists()
        rule.onNodeWithText(confirmation).assertExists()
        rule.onNodeWithText(context.getString(R.string.common_delete)).performClick()
        rule.onNodeWithText(confirmation).assertDoesNotExist()
        rule.runOnIdle { assertEquals(2, attempts) }
    }
}
