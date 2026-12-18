package io.zer0.muse.ui.chat

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.session.MessageFtsDdl
import io.zer0.muse.data.session.MessageImageStore
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.screen.ArchivedChatsScreen
import io.zer0.muse.ui.screen.RecentlyDeletedScreen
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ConversationArchiveDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun anArchivedAgentOpensOnlyAfterTheOriginalDraftCanBeSaved() {
        val koin = GlobalContext.get()
        val db = koin.get<MuseDb>()
        val repository = koin.get<SessionRepository>()
        val viewModel = koin.get<ChatViewModel>()
        val previous = viewModel.snapshot.currentSessionId
        val origin = UUID.randomUUID().toString()
        val target = UUID.randomUUID().toString()
        val trigger = "reject_archive_switch_" + origin.replace("-", "")
        val now = System.currentTimeMillis()
        val targetName = "Archived agent fixture"
        val targetMessage = UIMessage(role = MessageRole.USER, content = "Archived Agent history fixture")
        val opened = mutableStateOf(false)
        try {
            runBlocking {
                db.sessionDao().insert(SessionEntity(origin, "Current task fixture", now, now))
                db.sessionDao().insert(SessionEntity(target, targetName, now, now, archived = true, isAgentSession = true))
                repository.appendMessage(target, targetMessage)
            }
            compose.setContent {
                MuseTheme {
                    val state by viewModel.state.collectAsStateWithLifecycle()
                    if (opened.value) {
                        Text("Destination reached")
                    } else {
                        ArchivedChatsScreen(
                            sessions = state.archivedSessions,
                            onBack = {},
                            onChangeArchived = viewModel::setSessionArchived,
                            onOpenSession = viewModel::openArchivedConversation,
                            onSessionOpened = { opened.value = true },
                            loading = state.isArchivedSessionsLoading,
                            error = state.archivedSessionsError,
                            onRetry = viewModel::retryLoadArchivedSessions,
                        )
                    }
                }
            }
            compose.runOnIdle { viewModel.switchSession(origin) }
            compose.waitUntil(12_000) {
                effectiveChatSessionId(viewModel.snapshot) == origin && !viewModel.snapshot.isSwitchingSession &&
                    viewModel.snapshot.archivedSessions.any { it.id == target }
            }
            db.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER $trigger BEFORE UPDATE OF input_draft ON sessions " +
                    "WHEN OLD.id = '$origin' BEGIN SELECT RAISE(ABORT, 'archive fixture rejected draft'); END",
            )
            compose.runOnIdle { viewModel.updateInput("Draft kept in the task conversation") }
            compose.onNodeWithText(targetName).performClick()
            await(R.string.archived_open_failed)
            assertFalse(opened.value)
            assertEquals(origin, effectiveChatSessionId(viewModel.snapshot))
            assertEquals("Draft kept in the task conversation", viewModel.snapshot.input)

            db.openHelper.writableDatabase.execSQL("DROP TRIGGER $trigger")
            compose.onNodeWithText(targetName).performClick()
            awaitText("Destination reached")
            assertEquals(target, effectiveChatSessionId(viewModel.snapshot))
            assertTrue(viewModel.snapshot.isAgentMode)
            assertTrue(viewModel.messages.value.any { it.id == targetMessage.id })
            assertTrue(runBlocking { db.sessionDao().getById(target)?.archived == true })
            assertTrue(runBlocking { repository.readComposerDraft(origin).contains("Draft kept in the task conversation") })
        } finally {
            db.openHelper.writableDatabase.execSQL("DROP TRIGGER IF EXISTS $trigger")
            compose.runOnIdle {
                viewModel.consumePendingHomeTab()
                previous?.let(viewModel::switchSession)
                MuseToast.clear()
            }
            runBlocking {
                db.messageDao().deleteBySession(target)
                db.sessionDao().deleteById(target)
                db.sessionDao().deleteById(origin)
            }
        }
    }

    @Test
    fun unarchiveCanBeRetriedAndUndoneFromTheList() {
        val koin = GlobalContext.get()
        val db = koin.get<MuseDb>()
        val viewModel = koin.get<ChatViewModel>()
        val id = UUID.randomUUID().toString()
        val trigger = "reject_unarchive_" + id.replace("-", "")
        val now = System.currentTimeMillis()
        val title = "Unarchive retry fixture"
        try {
            runBlocking { db.sessionDao().insert(SessionEntity(id, title, now, now, archived = true)) }
            compose.setContent {
                MuseTheme {
                    val state by viewModel.state.collectAsStateWithLifecycle()
                    ArchivedChatsScreen(
                        sessions = state.archivedSessions.filter { it.id == id },
                        onBack = {},
                        onChangeArchived = viewModel::setSessionArchived,
                        onOpenSession = viewModel::openArchivedConversation,
                        onSessionOpened = {},
                        loading = state.isArchivedSessionsLoading,
                        error = state.archivedSessionsError,
                    )
                }
            }
            awaitText(title)
            db.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER $trigger BEFORE UPDATE OF archived ON sessions " +
                    "WHEN OLD.id = '$id' BEGIN SELECT RAISE(IGNORE); END",
            )
            click(R.string.chat_list_unarchive)
            await(R.string.chat_list_session_action_failed)
            compose.onNodeWithText(title).assertIsDisplayed()
            db.openHelper.writableDatabase.execSQL("DROP TRIGGER $trigger")
            click(R.string.chat_list_unarchive)
            compose.waitUntil(12_000) { runBlocking { db.sessionDao().getById(id)?.archived == false } }
            await(R.string.action_undo)
            click(R.string.action_undo)
            compose.waitUntil(12_000) { runBlocking { db.sessionDao().getById(id)?.archived == true } }
            awaitText(title)
        } finally {
            db.openHelper.writableDatabase.execSQL("DROP TRIGGER IF EXISTS $trigger")
            runBlocking { db.sessionDao().deleteById(id) }
        }
    }

    @Test
    fun permanentDeletePreservesItsConfirmationOnFailureAndRejectsAnOlderTrashEntry() {
        val db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java)
            .addCallback(object : RoomDatabase.Callback() {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(MessageFtsDdl.createSql(useFts5 = false))
                }
            })
            .build()
        val repository = SessionRepository(
            sessionDao = db.sessionDao(),
            messageDao = db.messageDao(),
            database = db,
            context = context,
            messageImageStore = MessageImageStore(File(context.cacheDir, "trash-device-fixture")),
        )
        val target = "trash-fixture"
        val now = System.currentTimeMillis()
        try {
            runBlocking { db.sessionDao().insert(SessionEntity(target, "Trash fixture", now, now, deletedAt = now)) }
            compose.setContent { MuseTheme { RecentlyDeletedScreen({}, repository) } }
            awaitText("Trash fixture")
            click(R.string.recently_deleted_permanent_delete)
            val confirm = hasText(label(R.string.common_delete)) and hasAnyAncestor(isDialog())
            db.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER reject_trash_fixture BEFORE DELETE ON sessions WHEN OLD.id = '$target' " +
                    "BEGIN SELECT RAISE(IGNORE); END",
            )
            compose.onNode(confirm).performClick()
            await(R.string.recently_deleted_delete_failed)
            assertTrue(runBlocking { db.sessionDao().getById(target) != null })
            db.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_trash_fixture")
            runBlocking {
                db.sessionDao().restore(target)
                db.sessionDao().softDelete(target, now + 1)
            }
            compose.onNode(confirm).performClick()
            await(R.string.recently_deleted_entry_changed)
            compose.onNode(confirm).assertIsNotEnabled()
            assertEquals(now + 1, runBlocking { db.sessionDao().getById(target)?.deletedAt })
            click(R.string.common_cancel)
            click(R.string.recently_deleted_permanent_delete)
            compose.onNode(confirm).performClick()
            await(R.string.recently_deleted_empty)
            assertEquals(null, runBlocking { db.sessionDao().getById(target) })

            runBlocking {
                db.sessionDao().insert(SessionEntity(target, "Restore agent", now, now, isAgentSession = true, deletedAt = now))
            }
            awaitText("Restore agent")
            db.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER reject_restore_fixture BEFORE UPDATE OF deletedAt ON sessions " +
                    "WHEN OLD.id = '$target' AND NEW.deletedAt IS NULL BEGIN SELECT RAISE(IGNORE); END",
            )
            click(R.string.recently_deleted_restore)
            compose.waitUntil(8_000) { MuseToast.message.value?.text == label(R.string.recently_deleted_restore_failed) }
            assertEquals(now, runBlocking { db.sessionDao().getById(target)?.deletedAt })
            db.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_restore_fixture")
            click(R.string.recently_deleted_restore)
            compose.waitUntil(8_000) { MuseToast.message.value?.text == label(R.string.recently_deleted_restored_to_agent) }
            assertEquals(null, runBlocking { db.sessionDao().getById(target)?.deletedAt })
        } finally {
            db.close()
            compose.runOnIdle { MuseToast.clear() }
        }
    }

    private fun label(id: Int) = context.getString(id)
    private fun click(id: Int) = compose.onNodeWithText(label(id)).performClick()
    private fun await(id: Int) = awaitText(label(id))
    private fun awaitText(value: String) = compose.waitUntil(12_000) {
        compose.onAllNodes(hasText(value)).fetchSemanticsNodes().isNotEmpty()
    }
}
