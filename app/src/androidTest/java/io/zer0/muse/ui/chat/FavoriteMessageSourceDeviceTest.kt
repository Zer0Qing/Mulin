package io.zer0.muse.ui.chat

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.screen.FavoritesScreen
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.UUID
import kotlin.uuid.Uuid

@RunWith(AndroidJUnit4::class)
class FavoriteMessageSourceDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun unreadableSwitchAndRemovedSourceKeepTheReaderOpen() {
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val repository = koin.get<SessionRepository>()
        val viewModel = koin.get<ChatViewModel>()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val previous = viewModel.snapshot.currentSessionId
        val origin = UUID.randomUUID().toString()
        val source = UUID.randomUUID().toString()
        val trigger = "reject_favorite_switch_" + origin.replace("-", "")
        val favorite = UIMessage(role = MessageRole.USER, content = "Keep this reader open after a failed jump.", favorite = true)
        val opened = mutableStateOf(false)

        try {
            runBlocking {
                database.sessionDao().insert(SessionEntity(origin, "Favorite jump origin", 1, 1))
                database.sessionDao().insert(SessionEntity(source, "Favorite jump source", 1, 1, archived = true))
                repository.appendMessage(source, favorite)
            }
            compose.setContent {
                MuseTheme {
                    FavoritesScreen(onBack = {}, viewModel = viewModel, onSourceOpened = { opened.value = true })
                }
            }
            compose.runOnIdle { viewModel.switchSession(origin) }
            compose.waitUntil(12_000) {
                effectiveChatSessionId(viewModel.snapshot) == origin && !viewModel.snapshot.isSwitchingSession &&
                    viewModel.snapshot.favoriteMessages.any { it.id == favorite.id }
            }
            database.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER $trigger BEFORE UPDATE OF input_draft ON sessions " +
                    "WHEN OLD.id = '$origin' BEGIN SELECT RAISE(ABORT, 'fixture rejected composer save'); END",
            )
            compose.runOnIdle { viewModel.updateInput("Unsaved draft owned by the current chat") }
            compose.onNodeWithText(favorite.content).performClick()
            val open = hasText(context.getString(R.string.quote_open_source)) and hasAnyAncestor(isDialog())
            compose.waitUntil(8_000) { compose.onAllNodes(open and isEnabled()).fetchSemanticsNodes().size == 1 }
            compose.onNode(open).performClick()
            val retryNote = hasText(context.getString(R.string.favorites_source_open_failed)) and hasAnyAncestor(isDialog())
            compose.waitUntil(8_000) { compose.onAllNodes(retryNote).fetchSemanticsNodes().size == 1 }
            assertEquals(origin, effectiveChatSessionId(viewModel.snapshot))
            assertEquals("Unsaved draft owned by the current chat", viewModel.snapshot.input)
            assertTrue(!opened.value)

            database.openHelper.writableDatabase.execSQL("DROP TRIGGER $trigger")
            runBlocking { database.messageDao().deleteById(favorite.id.toString()) }
            compose.onNode(open).performClick()
            val unavailable = hasText(context.getString(R.string.quote_source_unavailable)) and hasAnyAncestor(isDialog())
            compose.waitUntil(8_000) { compose.onAllNodes(unavailable).fetchSemanticsNodes().size == 1 }
            compose.onNode(open).assertIsNotEnabled()
            compose.onNode(hasText(favorite.content) and hasAnyAncestor(isDialog())).assertIsDisplayed()
            assertEquals(origin, effectiveChatSessionId(viewModel.snapshot))
            assertTrue(!opened.value)
        } finally {
            database.openHelper.writableDatabase.execSQL("DROP TRIGGER IF EXISTS $trigger")
            compose.runOnIdle {
                viewModel.cancelMessageLocation()
                previous?.let(viewModel::switchSession)
                MuseToast.clear()
            }
            runBlocking {
                database.messageDao().deleteBySession(source)
                database.sessionDao().deleteById(source)
                database.sessionDao().deleteById(origin)
            }
        }
    }

    @Test
    fun opensTheSavedReplyVersionFromTheFavoritesReader() {
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val repository = koin.get<SessionRepository>()
        val viewModel = koin.get<ChatViewModel>()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val previous = viewModel.snapshot.currentSessionId
        val source = UUID.randomUUID().toString()
        val another = UUID.randomUUID().toString()
        val distant = UUID.randomUUID().toString()
        val distantId = UUID.randomUUID().toString()
        val failedFavoriteTrigger = "reject_fixture_favorite_${another.replace("-", "")}"
        val customGroup = "__ungrouped__"
        val oldBody = "A saved message from far back in the conversation"
        val favorites = mutableStateOf(true)
        val question = UIMessage(role = MessageRole.USER, content = "Which route should I take?")
        val saved = UIMessage(
            role = MessageRole.ASSISTANT,
            content = "Favorite fixture: cross the silver footbridge.",
            favorite = true,
            variantGroupId = "$source-replies",
            variantCount = 2,
            parentGroupId = question.id.toString(),
        )
        val latest = saved.copy(id = Uuid.random(), content = "Take the new tunnel.", favorite = false, variantIndex = 1)
        val anotherQuestion = UIMessage(role = MessageRole.USER, content = "An unrelated conversation", favorite = true)

        try {
            runBlocking {
                database.sessionDao().insert(SessionEntity(source, "Favorite source fixture", 1, 1, archived = true))
                database.sessionDao().insert(SessionEntity(another, "Other fixture", 1, 1))
                database.sessionDao().insert(SessionEntity(distant, "Distant favorite fixture", 1, 1))
                listOf(question, saved, latest).forEach { repository.appendMessage(source, it) }
                repository.appendMessage(another, anotherQuestion)
                database.messageDao().upsertAll(
                    List(105) { index ->
                        val sequence = index + 1L
                        val isFavorite = index == 1
                        MessageEntity(
                            if (isFavorite) distantId else UUID.randomUUID().toString(),
                            distant,
                            if (index % 2 == 0) MessageRole.USER.name else MessageRole.ASSISTANT.name,
                            if (isFavorite) oldBody else "History message $index",
                            createdAt = sequence,
                            seq = sequence,
                            favorite = isFavorite,
                            favoriteTag = customGroup.takeIf { isFavorite },
                        )
                    },
                )
            }
            compose.setContent {
                MuseTheme {
                    if (favorites.value) {
                        FavoritesScreen(onBack = {}, viewModel = viewModel, onSourceOpened = {
                            favorites.value = false
                        })
                    } else {
                        ChatScreen(onOpenProviderSettings = {}, viewModel = viewModel)
                    }
                }
            }
            compose.runOnIdle { viewModel.switchSession(another) }
            compose.waitUntil(12_000) {
                viewModel.messages.value.singleOrNull()?.id == anotherQuestion.id &&
                    viewModel.snapshot.favoriteMessages.count { it.id == saved.id || it.id == anotherQuestion.id } == 2
            }
            val search = compose.onNode(hasSetTextAction())
            search.performTextReplacement(anotherQuestion.content)
            compose.onNodeWithContentDescription(context.getString(R.string.favorites_group_action_cd)).performClick()
            compose.onNode(hasAnyAncestor(isDialog()) and hasText(customGroup)).performClick()
            compose.onNodeWithText(context.getString(R.string.favorites_tag_edit_confirm)).performClick()
            compose.waitUntil(8_000) {
                viewModel.snapshot.favoriteMessages.firstOrNull { it.id == anotherQuestion.id }?.favoriteTag == customGroup
            }
            search.performTextReplacement("")
            compose.onNodeWithContentDescription(context.getString(R.string.favorites_select_mode)).performClick()
            compose.onNodeWithContentDescription(context.getString(R.string.favorites_unfavorite_cd)).assertDoesNotExist()
            compose.onNodeWithText(saved.content, substring = true).performClick()
            compose.onNodeWithText(anotherQuestion.content, substring = true).performClick()
            search.performTextReplacement(anotherQuestion.content)
            compose.onNodeWithText(context.getString(R.string.favorites_selected_count, 1)).assertIsDisplayed()
            compose.onNodeWithText(context.getString(R.string.favorites_clear_selection)).performClick()
            compose.onNodeWithText(context.getString(R.string.favorites_selected_count, 0)).assertIsDisplayed()
            compose.onNodeWithText(context.getString(R.string.favorites_select_all)).performClick()
            database.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER $failedFavoriteTrigger BEFORE UPDATE OF favorite ON messages " +
                    "WHEN OLD.id = '${anotherQuestion.id}' AND NEW.favorite = 0 " +
                    "BEGIN SELECT RAISE(ABORT, 'fixture rejected removal'); END",
            )
            compose.onNodeWithText(context.getString(R.string.favorites_batch_unfavorite)).performClick()
            val confirmRemoval = hasAnyAncestor(isDialog()) and hasText(context.getString(R.string.favorites_batch_unfavorite))
            compose.onNode(confirmRemoval).performClick()
            compose.waitUntil(8_000) { MuseToast.message.value?.text == context.getString(R.string.common_save_failed) }
            compose.onNodeWithText(context.getString(R.string.favorites_selected_count, 1)).assertIsDisplayed()
            assertTrue(viewModel.snapshot.favoriteMessages.any { it.id == anotherQuestion.id })
            database.openHelper.writableDatabase.execSQL("DROP TRIGGER $failedFavoriteTrigger")
            compose.onNode(confirmRemoval).performClick()
            compose.waitUntil(8_000) { viewModel.snapshot.favoriteMessages.none { it.id == anotherQuestion.id } }
            assertTrue(viewModel.snapshot.favoriteMessages.any { it.id == saved.id })
            search.performTextReplacement("")
            compose.onNodeWithContentDescription(context.getString(R.string.favorites_exit_select)).performClick()
            compose.onNodeWithText(saved.content, substring = true).assertIsDisplayed().performClick()
            val open = context.getString(R.string.quote_open_source)
            compose.waitUntil(8_000) { compose.onAllNodes(hasText(open) and isEnabled()).fetchSemanticsNodes().size == 1 }
            compose.onNodeWithText(open).performClick()

            compose.waitUntil(12_000) {
                effectiveChatSessionId(viewModel.snapshot) == source &&
                    viewModel.messages.value.lastOrNull()?.id == saved.id &&
                    viewModel.snapshot.highlightedMessageId == saved.id.toString()
            }
            compose.onNodeWithText(saved.content, substring = true).assertIsDisplayed()
            assertEquals(listOf(question.id, saved.id), viewModel.messages.value.map { it.id })
            assertTrue(runBlocking { database.sessionDao().getById(source)?.archived == true })
            assertTrue(requireNotNull(runBlocking { repository.getMessageById(saved.id.toString()) }).favorite)

            compose.runOnIdle { favorites.value = true }
            compose.onNodeWithText(context.getString(R.string.favorites_tag_chip, customGroup, 1)).performClick()
            compose.onNodeWithText(saved.content, substring = true).assertDoesNotExist()
            compose.onNodeWithText(oldBody).performClick()
            compose.waitUntil(8_000) { compose.onAllNodes(hasText(open) and isEnabled()).fetchSemanticsNodes().size == 1 }
            compose.onNodeWithText(open).performClick()
            val contextBody = hasAnyAncestor(isDialog()) and hasText(oldBody)
            compose.waitUntil(12_000) {
                !favorites.value && viewModel.messageLocation.value?.messageId == distantId &&
                    compose.onAllNodes(contextBody).fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(distant, effectiveChatSessionId(viewModel.snapshot))
            assertEquals(distantId, viewModel.messageLocation.value?.messageId)
            compose.onNode(contextBody).assertIsDisplayed()
        } finally {
            database.openHelper.writableDatabase.execSQL("DROP TRIGGER IF EXISTS $failedFavoriteTrigger")
            compose.runOnIdle {
                viewModel.cancelMessageLocation()
                viewModel.setFavoriteTagFilter(FavoriteTagFilter.All)
                previous?.let(viewModel::switchSession)
                MuseToast.clear()
            }
            runBlocking {
                database.messageDao().deleteBySession(source)
                database.messageDao().deleteBySession(another)
                database.messageDao().deleteBySession(distant)
                database.sessionDao().deleteById(source)
                database.sessionDao().deleteById(another)
                database.sessionDao().deleteById(distant)
            }
        }
    }
}
