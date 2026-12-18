package io.zer0.muse.ui.chat

import android.content.Context
import android.os.Looper
import android.view.KeyEvent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.Lifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.navigation.ChatDetailRoute
import io.zer0.muse.ui.navigation.FavoriteDetailRoute
import io.zer0.muse.ui.navigation.FavoritesRoute
import io.zer0.muse.ui.navigation.assistantNavGraph
import io.zer0.muse.ui.navigation.chatNavGraph
import io.zer0.muse.ui.navigation.navigateSingleTop
import io.zer0.muse.ui.screen.FavoritesScreen
import io.zer0.muse.ui.screen.ui106FindMetadata
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.uuid.Uuid

@RunWith(AndroidJUnit4::class)
class FavoriteMessageSourceDeviceTest {
    // 回源跨越数据库线程，导航和生命周期更新必须由测试时钟在主线程调度。
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createComposeRule(effectContext = StandardTestDispatcher())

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
            val open = sourceButton(context)
            compose.waitUntil(8_000) { compose.onAllNodes(open and isEnabled()).fetchSemanticsNodes().size == 1 }
            assertFooterActions(context)
            compose.onNode(open).performClick()
            val retryNote = hasText(context.getString(R.string.favorites_source_open_failed)) and hasAnyAncestor(isDialog())
            compose.waitUntil(8_000) { compose.onAllNodes(retryNote).fetchSemanticsNodes().size == 1 }
            assertEquals(origin, effectiveChatSessionId(viewModel.snapshot))
            assertEquals("Unsaved draft owned by the current chat", viewModel.snapshot.input)
            assertTrue(!opened.value)

            database.openHelper.writableDatabase.execSQL("DROP TRIGGER $trigger")
            compose.onNode(retryNote).assertIsDisplayed()
            compose.onNode(open).assertIsDisplayed().assertIsEnabled()
            // 删除可能先由收藏流发布，也可能在重试时才被发现。两条路径都要保留正文。
            database.openHelper.writableDatabase.execSQL(
                "DELETE FROM messages WHERE id = ?",
                arrayOf(favorite.id.toString()),
            )
            assertNull(runBlocking { database.messageDao().getByMessageId(favorite.id.toString()) })
            compose.onNode(open).assertIsDisplayed().performClick()
            val unavailable = hasText(context.getString(R.string.quote_source_unavailable)) and hasAnyAncestor(isDialog())
            compose.waitUntil(8_000) { compose.onAllNodes(unavailable).fetchSemanticsNodes().size == 1 }
            compose.onNode(unavailable).assertIsDisplayed()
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
                    viewModel.snapshot.favoriteMessages.count { it.id == saved.id || it.id == anotherQuestion.id } == 2 &&
                    viewModel.snapshot.favoriteMessages.any { it.id.toString() == distantId && it.favoriteTag == customGroup }
            }
            val search = compose.onNode(hasSetTextAction())
            search.performTextReplacement(anotherQuestion.content)
            val inList = hasAnyAncestor(hasTestTag("favorites-message-list"))
            val row = viewModel.snapshot.favoriteMessages.single { it.id == anotherQuestion.id }
            val time = SimpleDateFormat(MuseDateFormats.DATE_TIME_FULL, Locale.getDefault()).format(Date(row.createdAt))
            fun more(tag: String?) = hasContentDescription(
                context.getString(
                    R.string.chat_list_item_more_actions,
                    ui106FindMetadata(context.getString(R.string.favorites_role_user), tag, row.modelId, time),
                ),
            ) and inList
            compose.onNode(hasText(anotherQuestion.content) and inList).assertIsDisplayed()
            compose.onNode(more(null)).assertIsDisplayed().performClick()
            val setGroup = hasText(context.getString(R.string.favorites_group_action_cd)) and hasAnyAncestor(isPopup())
            compose.onNode(setGroup).assertIsDisplayed().performClick()
            // 已有分组可能占满首屏，目标标签滚入横向列表后才会生成语义节点。
            val horizontal = SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange) and
                SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)
            val inDialog = hasAnyAncestor(isDialog())
            val group = hasText(customGroup) and hasClickAction()
            compose.onNode(horizontal and inDialog).performScrollToNode(group)
            val option = compose.onNode(group and inDialog and hasAnyAncestor(horizontal))
            option.performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
            option.assertIsSelected()
            compose.onNode(hasText(context.getString(R.string.favorites_tag_edit_confirm)) and inDialog)
                .assertIsDisplayed().assertIsEnabled().performClick()
            compose.waitUntil(8_000) {
                viewModel.snapshot.favoriteMessages.firstOrNull { it.id == anotherQuestion.id }?.favoriteTag == customGroup
            }
            search.performTextReplacement("")
            compose.onNodeWithContentDescription(context.getString(R.string.favorites_select_mode)).performClick()
            compose.onNodeWithContentDescription(context.getString(R.string.favorites_unfavorite_cd)).assertDoesNotExist()
            compose.onNode(more(customGroup)).assertDoesNotExist()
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
            val open = sourceButton(context)
            compose.waitUntil(8_000) { compose.onAllNodes(open and isEnabled()).fetchSemanticsNodes().size == 1 }
            assertFooterActions(context)
            compose.onNode(open).performClick()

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
            val filter = hasText(context.getString(R.string.favorites_tag_chip, customGroup, 1)) and hasClickAction()
            compose.onNode(horizontal and !inDialog).performScrollToNode(filter)
            compose.onNode(filter and !inDialog).performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
            compose.onNode(filter and !inDialog).assertIsSelected()
            compose.onNodeWithText(saved.content, substring = true).assertDoesNotExist()
            compose.onNodeWithText(oldBody).performClick()
            compose.waitUntil(8_000) { compose.onAllNodes(open and isEnabled()).fetchSemanticsNodes().size == 1 }
            compose.onNode(open).assertIsDisplayed().performClick()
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

    @Test
    fun footerOpensTheStoredNonUuidKeyAndBackRestoresTheScrolledList() {
        verifyScrolledFavorite(systemBack = false)
    }

    @Test
    fun systemBackFromSourceRestoresTheScrolledListAndRawKeyDetailOpens() {
        verifyScrolledFavorite(systemBack = true)
    }

    @Test
    fun systemBackFromOlderPageRestoresTheExactRawKey() {
        verifyScrolledFavorite(systemBack = true, count = 112)
    }

    private fun verifyScrolledFavorite(systemBack: Boolean, count: Int = 32) {
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val viewModel = koin.get<ChatViewModel>()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val previous = viewModel.snapshot.currentSessionId
        val source = UUID.randomUUID().toString()
        val storedKey = "favorite-original-$source"
        val group = "Footer fixture $source"
        val savedBody = "Return to this scrolled favorite"
        lateinit var nav: NavHostController

        try {
            runBlocking {
                database.sessionDao().insert(SessionEntity(source, "Footer favorite fixture", 1, 1))
                database.messageDao().upsertAll(
                    List(count) { index ->
                        val time = index + 1L
                        MessageEntity(
                            if (index == 0) storedKey else UUID.randomUUID().toString(),
                            source,
                            MessageRole.USER.name,
                            if (index == 0) savedBody else "Footer favorite $index",
                            createdAt = time,
                            seq = time,
                            favorite = true,
                            favoriteTag = group,
                        )
                    },
                )
            }
            compose.setContent {
                MuseTheme {
                    nav = rememberNavController()
                    NavHost(nav, startDestination = FavoritesRoute) {
                        if (systemBack) {
                            assistantNavGraph(nav, viewModel)
                            chatNavGraph(nav, viewModel)
                            return@NavHost
                        }
                        composable<FavoritesRoute> {
                            FavoritesScreen(
                                onBack = {},
                                viewModel = viewModel,
                                onSourceOpened = {
                                    assertTrue(Looper.myLooper() == Looper.getMainLooper())
                                    nav.navigateSingleTop(ChatDetailRoute)
                                },
                            )
                        }
                        composable<ChatDetailRoute> {
                            ChatScreen(onOpenProviderSettings = {}, viewModel = viewModel)
                        }
                    }
                }
            }
            compose.waitUntil(12_000) {
                viewModel.snapshot.favoriteMessages.count { it.favoriteTag == group } == count
            }
            compose.runOnIdle {
                nav.addOnDestinationChangedListener { _, destination, _ ->
                    if (destination.hasRoute<ChatDetailRoute>()) {
                        assertTrue(Looper.myLooper() == Looper.getMainLooper())
                    }
                }
                viewModel.setFavoriteTagFilter(FavoriteTagFilter.Named(group))
            }
            compose.onNode(hasTestTag("favorites-message-list")).performScrollToNode(hasText(savedBody))
            val listCard = compose.onNodeWithText(savedBody)
            val listTop = listCard.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
            listCard.performClick()
            compose.onNode(hasContentDescription(context.getString(R.string.action_back)) and hasAnyAncestor(isDialog()))
                .performClick()
            assertEquals(listTop, listCard.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top, 1f)

            listCard.performClick()
            val open = sourceButton(context)
            compose.waitUntil(8_000) { compose.onAllNodes(open and isEnabled()).fetchSemanticsNodes().size == 1 }
            compose.onNode(open).assertIsDisplayed().performClick()
            val inContext = hasText(savedBody) and hasAnyAncestor(isDialog())
            val contextTitle = hasText(context.getString(R.string.chat_message_context_title)) and hasAnyAncestor(isDialog())
            compose.waitUntil(12_000) {
                viewModel.messageLocation.value?.messageId == storedKey &&
                    compose.onAllNodes(contextTitle).fetchSemanticsNodes().size == 1 &&
                    compose.onAllNodes(inContext).fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(source, effectiveChatSessionId(viewModel.snapshot))
            assertEquals(storedKey, viewModel.messageLocation.value?.messageId)
            compose.onNode(contextTitle).assertIsDisplayed()
            compose.onNode(inContext).assertIsDisplayed()
            compose.runOnIdle {
                val chat = checkNotNull(nav.currentBackStackEntry)
                assertTrue(chat.destination.hasRoute<ChatDetailRoute>())
                assertEquals(Lifecycle.State.RESUMED, chat.lifecycle.currentState)
            }
            if (systemBack) {
                val instrumentation = InstrumentationRegistry.getInstrumentation()
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                compose.waitUntil(8_000) {
                    viewModel.messageLocation.value == null && compose.onAllNodes(contextTitle).fetchSemanticsNodes().isEmpty()
                }
                compose.runOnIdle {
                    val chat = checkNotNull(nav.currentBackStackEntry)
                    assertTrue(chat.destination.hasRoute<ChatDetailRoute>())
                    assertEquals(Lifecycle.State.RESUMED, chat.lifecycle.currentState)
                }
                compose.onNode(hasContentDescription("Footer favorite fixture", substring = true)).assertIsDisplayed()
                val original = hasText(savedBody) and !hasAnyAncestor(isDialog())
                compose.waitUntil(8_000) { compose.onAllNodes(original).fetchSemanticsNodes().size == 1 }
                compose.onNode(original).assertIsDisplayed()
                assertEquals(source, effectiveChatSessionId(viewModel.snapshot))
                val target = viewModel.messages.value.single { it.storedKey?.id == storedKey }
                assertEquals(source, target.storedKey?.sessionId)
                assertEquals(savedBody, target.content)
                compose.onNodeWithText("Footer favorite ${count - 1}").assertDoesNotExist()
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                compose.waitUntil(8_000) {
                    compose.onAllNodes(hasTestTag("favorites-message-list")).fetchSemanticsNodes().size == 1
                }
            } else {
                compose.runOnIdle {
                    viewModel.cancelMessageLocation()
                    assertTrue(nav.popBackStack())
                }
            }
            compose.runOnIdle {
                val list = checkNotNull(nav.currentBackStackEntry)
                assertTrue(list.destination.hasRoute<FavoritesRoute>())
                assertEquals(Lifecycle.State.RESUMED, list.lifecycle.currentState)
            }
            assertEquals(listTop, listCard.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top, 1f)
            if (systemBack) {
                compose.onNode(contextTitle).assertDoesNotExist()
                compose.onNode(open).assertDoesNotExist()
                compose.runOnIdle { nav.navigateSingleTop(FavoriteDetailRoute(storedKey)) }
                compose.waitUntil(8_000) { compose.onAllNodes(open and isEnabled()).fetchSemanticsNodes().size == 1 }
                compose.onNode(inContext).assertIsDisplayed()
                compose.onNode(open).assertIsDisplayed().performClick()
                compose.waitUntil(12_000) {
                    viewModel.messageLocation.value?.messageId == storedKey &&
                        compose.onAllNodes(contextTitle).fetchSemanticsNodes().size == 1
                }
                compose.onNode(inContext).assertIsDisplayed()
                assertEquals(source, effectiveChatSessionId(viewModel.snapshot))
            }
        } finally {
            compose.runOnIdle {
                viewModel.cancelMessageLocation()
                viewModel.setFavoriteTagFilter(FavoriteTagFilter.All)
                previous?.let(viewModel::switchSession)
                MuseToast.clear()
            }
            runBlocking {
                database.messageDao().deleteBySession(source)
                database.sessionDao().deleteById(source)
            }
        }
    }

    private fun sourceButton(context: Context) =
        hasText(context.getString(R.string.quote_open_source)) and hasAnyAncestor(isDialog())

    private fun assertFooterActions(context: Context) {
        val copy = compose.onNode(hasText(context.getString(R.string.common_copy)) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val source = compose.onNode(sourceButton(context)).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(copy.right <= source.left || source.right <= copy.left)
        assertEquals(copy.center.y, source.center.y, 1f)
    }
}
