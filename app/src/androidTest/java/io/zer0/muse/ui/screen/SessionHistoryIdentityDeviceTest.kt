package io.zer0.muse.ui.screen

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.os.ConfigurationCompat
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.session.MessageFtsDdl
import io.zer0.muse.data.session.MessageImageStore
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.chat.effectiveChatSessionId
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.File
import java.util.Locale
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SessionHistoryIdentityDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun restoredConfirmationKeepsTheSelectedAssistantAndDeleteRevision() = withHistory { db, sessions, assistants ->
        val minute = System.currentTimeMillis() / 60_000 * 60_000
        val first = session("first", "first-assistant", minute + 1_000)
            .copy(deletedAt = minute + 1_000, archived = true)
        val second = session("second", "second-assistant", minute + 2_000)
            .copy(deletedAt = minute + 2_000)
        runBlocking {
            db.sessionDao().insert(first)
            db.sessionDao().insert(second)
        }

        val restoration = StateRestorationTester(compose)
        restoration.setContent { MuseTheme { RecentlyDeletedScreen({}, sessions, assistants) } }
        await(assistant("North"))
        await(assistant("South"))
        val remove = label(R.string.recently_deleted_permanent_delete)
        val confirm = hasText(label(R.string.common_delete)) and hasAnyAncestor(isDialog())
        val deletedTime = label(R.string.ux91_identity_deleted_at, time(second.updatedAt))
        compose.onAllNodesWithText(remove)[0].performClick()
        compose.onNode(hasText(assistant("South")) and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onNode(hasText(deletedTime) and hasAnyAncestor(isDialog())).assertIsDisplayed()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNode(hasText(deletedTime) and hasAnyAncestor(isDialog())).assertIsDisplayed()
        awaitDialog(assistant("South"))
        compose.onNodeWithText(label(R.string.common_cancel)).performClick()
        runBlocking {
            assertEquals(first.deletedAt, db.sessionDao().getById(first.id)?.deletedAt)
            assertEquals(second.deletedAt, db.sessionDao().getById(second.id)?.deletedAt)
        }

        compose.onAllNodesWithText(remove)[0].performClick()
        runBlocking { db.assistantDao().deleteById(second.assistantId) }
        awaitDialog(label(R.string.ux91_identity_assistant_unavailable))
        runBlocking { db.sessionDao().update(second.copy(assistantId = first.assistantId)) }
        compose.onNode(confirm).performClick()
        awaitDialog(label(R.string.recently_deleted_entry_changed))
        compose.onNode(confirm).assertIsNotEnabled()
        compose.onNodeWithText(label(R.string.common_cancel)).performClick()

        runBlocking { db.sessionDao().update(second) }
        await(label(R.string.ux91_identity_assistant_unavailable))
        compose.onAllNodesWithText(remove)[0].performClick()
        compose.onNode(confirm).performClick()
        compose.waitUntil(12_000) { runBlocking { db.sessionDao().getById(second.id) == null } }
        assertEquals(first.deletedAt, runBlocking { db.sessionDao().getById(first.id)?.deletedAt })
        compose.onNodeWithText(label(R.string.recently_deleted_restore)).performClick()
        compose.waitUntil(12_000) {
            MuseToast.message.value?.text == label(R.string.recently_deleted_restored_to_archive)
        }
        val restored = runBlocking { db.sessionDao().getById(first.id) }
        assertNull(restored?.deletedAt)
        assertEquals(first.assistantId, restored?.assistantId)
        assertEquals(true, restored?.archived)
    }

    @Test
    fun archiveMergesTheBoundNameAndTimestampIntoTheOpenRowAndKeepsActionsOnTheirId() = withHistory { db, sessions, assistants ->
        val minute = System.currentTimeMillis() / 60_000 * 60_000
        val first = session("first", "first-assistant", minute + 1_000).copy(archived = true)
        val second = session("second", "second-assistant", minute + 2_000).copy(archived = true)
        runBlocking {
            db.sessionDao().insert(first)
            db.sessionDao().insert(second)
        }
        val listed = mutableStateOf(listOf(second, first))
        val openedIds = mutableListOf<String>()
        val archiveChanges = mutableListOf<Pair<String, Boolean>>()
        var navigated = false
        compose.setContent {
            MuseTheme {
                val rows by listed
                ArchivedChatsScreen(
                    sessions = rows,
                    onBack = {},
                    onChangeArchived = { id, archived, done ->
                        archiveChanges += id to archived
                        done(true)
                    },
                    onOpenSession = { id ->
                        openedIds += id
                        val target = sessions.getArchivedConversation(id)
                        target != null && assistants.getById(target.assistantId) != null
                    },
                    onSessionOpened = { navigated = true },
                    assistantRepository = assistants,
                )
            }
        }
        await(assistant("North"))
        await(assistant("South"))
        val secondTime = label(R.string.ux91_identity_updated_at, time(second.updatedAt))
        val secondRow = hasClickAction() and hasText(second.title) and hasText(secondTime)
        compose.onNode(secondRow and hasText(assistant("South"))).assertIsDisplayed()
        runBlocking { db.assistantDao().deleteById(second.assistantId) }
        val missingOwner = label(R.string.ux91_identity_assistant_unavailable)
        await(missingOwner)
        compose.onNode(secondRow and hasText(missingOwner)).performClick()
        await(label(R.string.archived_open_failed))
        compose.runOnIdle {
            assertFalse(navigated)
            assertEquals(listOf(second.id), openedIds)
            assertEquals(emptyList<Pair<String, Boolean>>(), archiveChanges)
        }
        compose.onAllNodesWithText(label(R.string.chat_list_unarchive))[0].performClick()
        compose.runOnIdle { assertEquals(listOf(second.id to false), archiveChanges) }
    }

    @Test
    fun archiveNavigationRejectsAnOrphanAndAnEntryThatIsNoLongerArchived() {
        val koin = GlobalContext.get()
        val db = koin.get<MuseDb>()
        val viewModel = koin.get<ChatViewModel>()
        val previous = effectiveChatSessionId(viewModel.snapshot)
        val now = System.currentTimeMillis()
        val owner = UUID.randomUUID().toString()
        val archived = session(UUID.randomUUID().toString(), owner, now).copy(archived = true)
        val orphan = session(UUID.randomUUID().toString(), UUID.randomUUID().toString(), now).copy(archived = true)
        try {
            runBlocking {
                db.assistantDao().upsert(AssistantEntity(owner, "Archive navigation fixture"))
                db.sessionDao().insert(archived)
                db.sessionDao().insert(orphan)
                assertTrue(viewModel.openArchivedConversation(archived.id))
                assertEquals(archived.id, effectiveChatSessionId(viewModel.snapshot))
                assertFalse(viewModel.openArchivedConversation(orphan.id))
                db.sessionDao().setArchived(orphan.id, false)
                assertFalse(viewModel.openArchivedConversation(orphan.id))
                assertEquals(archived.id, effectiveChatSessionId(viewModel.snapshot))
            }
        } finally {
            compose.runOnIdle {
                viewModel.consumePendingHomeTab()
                previous?.let(viewModel::switchSession)
            }
            runBlocking {
                db.sessionDao().deleteById(orphan.id)
                db.sessionDao().deleteById(archived.id)
                db.assistantDao().deleteById(owner)
            }
        }
    }

    private fun session(id: String, owner: String, time: Long) =
        SessionEntity(id, "Matching title", time, time, lastMessagePreview = "Matching preview", assistantId = owner)

    private fun label(id: Int, vararg args: String) = compose.activity.getString(id, *args)
    private fun assistant(name: String) = label(R.string.ux91_identity_assistant_name, name)
    private fun time(timestamp: Long): String {
        val locale = ConfigurationCompat.getLocales(compose.activity.resources.configuration)[0] ?: Locale.getDefault()
        return MuseDateFormats.format(MuseDateFormats.DATE_TIME_FULL_SEC, timestamp, locale)
    }

    private fun await(text: String) = compose.waitUntil(12_000) {
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun awaitDialog(text: String) = compose.waitUntil(12_000) {
        compose.onAllNodes(hasText(text) and hasAnyAncestor(isDialog())).fetchSemanticsNodes().isNotEmpty()
    }

    private fun withHistory(test: (MuseDb, SessionRepository, AssistantRepository) -> Unit) {
        val database = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java)
            .addCallback(object : RoomDatabase.Callback() {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(MessageFtsDdl.createSql(useFts5 = false))
                }
            })
            .build()
        val sessions = SessionRepository(
            sessionDao = database.sessionDao(),
            messageDao = database.messageDao(),
            database = database,
            context = context,
            messageImageStore = MessageImageStore(File(context.cacheDir, "history-identity-${UUID.randomUUID()}")),
        )
        val assistants = AssistantRepository(database.assistantDao(), context)
        try {
            runBlocking {
                database.assistantDao().upsert(AssistantEntity("first-assistant", "North"))
                database.assistantDao().upsert(AssistantEntity("second-assistant", "South"))
                database.assistantDao().upsert(AssistantEntity("default", "Default fixture"))
            }
            test(database, sessions, assistants)
        } finally {
            database.close()
            compose.runOnIdle { MuseToast.clear() }
        }
    }
}
