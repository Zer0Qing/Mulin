package io.zer0.muse.ui.markdown

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.data.artifact.ArtifactRepository
import io.zer0.muse.data.session.MessageFtsRuntime
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.data.session.MessageImageStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

/**
 * H55/H56 卡片库行为：打开最近卡真正出内容、保存当前快照、恢复收藏成功后才移除回收记录。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CardLibraryBehaviorTest {

    private lateinit var context: Context
    private lateinit var database: MuseDb
    private lateinit var imageDir: File
    private lateinit var sessions: SessionRepository
    private lateinit var library: CardLibrary
    private var previousFts5 = false

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        imageDir = Files.createTempDirectory("card-library-behavior").toFile()
        database = Room.databaseBuilder(context, MuseDb::class.java, File(imageDir, "muse.db").absolutePath)
            .allowMainThreadQueries()
            .build()
        sessions = SessionRepository(
            sessionDao = database.sessionDao(),
            messageDao = database.messageDao(),
            database = database,
            context = context,
            messageImageStore = MessageImageStore(imageDir),
        )
        library = CardLibrary(context, sessions, ArtifactRepository(database.artifactDao()))
        previousFts5 = MessageFtsRuntime.useFts5
        MessageFtsRuntime.useFts5 = true
    }

    @After
    fun tearDown() {
        database.close()
        imageDir.deleteRecursively()
        MessageFtsRuntime.useFts5 = previousFts5
    }

    private fun recentCard(state: String?) = RecentCard(
        sourceId = "msg-1",
        cardId = "msg-1",
        language = "html",
        content = "<div class=\"m-shell\"><button>加一</button></div>",
        title = "计数器",
        capturedState = state,
        savedAt = 1_000L,
    )

    @Test
    fun `continue opens the card content and live state`() = runBlocking {
        val result = library.openRecent(recentCard("""{"count":7}"""), CardResumeMode.CONTINUE_USING)

        val open = result as RecentOpenResult.Open
        assertEquals("计数器", open.title)
        assertEquals("html", open.language)
        assertTrue(open.content.contains("加一"))
    }

    @Test
    fun `save this copy stores a snapshot and returns the fixed state`() = runBlocking {
        val card = recentCard("""{"count":7}""")
        library.rememberRecent(card.sourceId, card.cardId, card.language, card.content, card.title, now = 1_000L)

        val result = library.openRecent(card, CardResumeMode.SAVE_THIS_COPY, now = 2_000L)

        val open = result as RecentOpenResult.Open
        assertEquals("""{"count":7}""", open.state)
        val saved = database.artifactDao().getByMessage(card.sourceId)
        assertEquals(1, saved.size)
        assertEquals("计数器", saved.single().title)
        assertEquals("""{"count":7}""", library.recentCards().single().capturedState)
    }

    @Test
    fun `save this copy without any state explains up front`() = runBlocking {
        val result = library.openRecent(recentCard(null), CardResumeMode.SAVE_THIS_COPY)

        assertTrue(result is RecentOpenResult.StateUnavailable)
    }

    @Test
    fun `restore removes the trash record only after the favorite is restored`() = runBlocking {
        val card = recentCard("""{"count":7}""")
        library.moveToTrash(card.cardId, card.sourceId, card.language, card.content, card.title, now = 3_000L)
        assertEquals(1, library.trashPage(now = 3_000L).size)

        val result = library.restoreFromTrashWith(card.cardId, revokedSites = emptySet(), now = 4_000L) { entry ->
            sessions.favoriteCard(entry.sourceId, entry.language, entry.content)
        }

        val restored = result as CardRestoreResult.Restored
        assertTrue(restored.recheckSites.isEmpty())
        assertTrue("回收记录在恢复成功后才移除", library.trashPage(now = 4_000L).isEmpty())
        val favorites = sessions.observeAllFavorites().first().messages
        assertEquals(1, favorites.size)
        assertTrue(favorites.single().content.contains(card.content))
    }

    @Test
    fun `restore keeps the trash record when the favorite cannot be restored`() = runBlocking {
        library.moveToTrash("msg-bad", "msg-bad", "html", "<div>坏卡</div>", now = 3_000L)

        val result = library.restoreFromTrashWith("msg-bad", revokedSites = emptySet(), now = 4_000L) { false }

        assertEquals(CardRestoreResult.RestoreFailed, result)
        assertEquals("恢复失败时回收记录必须保留", 1, library.trashPage(now = 4_000L).size)
    }

    @Test
    fun `revoked site restore drops old authorization state`() = runBlocking {
        val card = RecentCard(
            sourceId = "msg-site",
            cardId = "msg-site",
            language = "html",
            content = """<a href="https://api.example.com/x">fetch</a>""",
            title = "同步卡",
            savedAt = 1_000L,
        )
        library.moveToTrash(card.cardId, card.sourceId, card.language, card.content, card.title, now = 3_000L)

        val result = library.restoreFromTrash(card.cardId, revokedSites = setOf("api.example.com"), now = 4_000L)

        val restored = result as CardRestoreResult.Restored
        assertEquals(listOf("api.example.com"), restored.recheckSites)
        assertNull("撤权站点的旧授权状态不能随旧卡恢复", restored.card.state)
    }
}
