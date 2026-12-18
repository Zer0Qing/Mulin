package io.zer0.muse.data.session

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.groupchat.GroupChatEntity
import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
 * 卡片收藏与源会话的隔离边界（用户反馈 32）。
 *
 * 收藏内容是以独立快照消息存放在一个 archived=1 的容器会话里。容器一旦泄漏进归档列表，
 * 用户会把它当普通归档删掉，messages 的 FK 级联随之清空整个收藏夹。这里钉住四件事：
 *  1. 容器不出现在归档列表；
 *  2. 任何删除入口都删不掉容器（收藏 survive）；
 *  3. 删源会话不影响已收藏的卡片快照；
 *  4. 删收藏快照不影响源会话消息。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SessionRepositoryCardFavoriteIsolationTest {

    private lateinit var context: Context
    private lateinit var database: MuseDb
    private lateinit var imageDir: File
    private lateinit var repository: SessionRepository
    private var previousFts5 = false

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        imageDir = Files.createTempDirectory("card-favorite-isolation").toFile()
        database = Room.databaseBuilder(context, MuseDb::class.java, File(imageDir, "muse.db").absolutePath)
            .allowMainThreadQueries()
            .build()
        repository = SessionRepository(
            sessionDao = database.sessionDao(),
            messageDao = database.messageDao(),
            database = database,
            context = context,
            messageImageStore = MessageImageStore(imageDir),
        )
        previousFts5 = MessageFtsRuntime.useFts5
        // Robolectric 的 FTS4 fallback 会中止外层事务；本用例只验主数据隔离边界。
        MessageFtsRuntime.useFts5 = true
    }

    @After
    fun tearDown() {
        database.close()
        imageDir.deleteRecursively()
        MessageFtsRuntime.useFts5 = previousFts5
    }

    @Test
    fun stableProjectionSkipsRealUuidAndRevalidatesEachOwnerBeforeWriting() = runBlocking {
        val session = "legacy-source"
        sourceSession(session, archived = true)
        val other = repository.ensureCardFavoriteSession()
        val raw = "old:private/42"
        val collision = java.util.UUID.nameUUIDFromBytes("saved:0:$raw".toByteArray()).toString()
        val dao = database.messageDao()
        val old = MessageEntity(raw, session, "ASSISTANT", "Old body", createdAt = 12, favorite = true, favoriteTag = "Old")
        val canonical = old.copy(id = collision, sessionId = other, content = "Valid UUID")
        dao.upsertAll(listOf(old, canonical))
        val first = repository.observeAllFavorites().first()
        val key = first.originalIds.entries.single { it.value.messageId == raw }.key
        val address = first.originalIds.getValue(key)
        assertTrue(key != collision)
        assertEquals(collision, first.originalIds.getValue(collision).messageId)
        assertEquals(session, address.sessionId)
        assertEquals(key, repository.getMessageAsUiMessage(raw)?.id.toString())
        assertEquals(key, repository.readChatMessageContext(session, raw)?.messages?.single()?.id.toString())
        val hit = io.zer0.muse.ui.screen.searchFavoriteEntries("Old body", first.messages).single()
        assertEquals(key, hit.id)
        assertEquals(FavoriteSourceLookup.Available(FavoriteMessageSource(session, raw, false)), repository.inspectDisplayedFavorite(key, address))
        val generation = ProcessWriteGate.generation
        val keys = setOf(key, collision)
        val tags = MessageFavoriteChange.SetTag("New")
        assertEquals(2, repository.changeMessageFavorites(keys, tags, generation, first.originalIds)?.changed)
        assertEquals("New", dao.getByMessageId(raw)?.favoriteTag)
        assertEquals("New", dao.getByMessageId(collision)?.favoriteTag)
        val remove = MessageFavoriteChange.SetFavorite(false)
        assertEquals(2, repository.changeMessageFavorites(keys, remove, generation, first.originalIds)?.changed)
        assertTrue(repository.observeAllFavorites().first().messages.isEmpty())
        assertEquals(1, repository.changeMessageFavorites(setOf(key), MessageFavoriteChange.SetFavorite(true), generation, activeSession = session)?.changed)
        assertEquals(key, repository.observeAllFavorites().first().messages.single().id.toString())
        assertEquals(false, dao.getByMessageId(collision)?.favorite)
        dao.upsert(old.copy(sessionId = other))
        assertEquals(FavoriteSourceLookup.Missing, repository.inspectDisplayedFavorite(key, address))
        assertNull(repository.changeMessageFavorites(keys, remove, generation, first.originalIds))
        assertEquals(true, dao.getByMessageId(raw)?.favorite)
        assertNull(dao.getByMessageId(key))
    }

    @Test
    fun readOnlyLegacyIdsRequireTheDefaultAssistantButCardOwnersMayDiffer() = runBlocking {
        val invalid = SessionEntity(
            id = LEGACY_MINI_FAVORITE_PREFIX + "wrong",
            title = "",
            createdAt = 0,
            updatedAt = 0,
            assistantId = "another",
            archived = true,
            folderId = CARD_FAVORITE_SESSION_MARKER,
            ignoreMemory = true,
        )
        assertTrue(!invalid.isFavoriteSnapshotContainer())
        assertTrue(!invalid.isLegacyMiniFavoriteContainer())
        val ordinary = invalid.copy(id = "cards")
        assertTrue(ordinary.isFavoriteSnapshotContainer())
        assertTrue(!ordinary.isLegacyMiniFavoriteContainer())
        database.sessionDao().insert(invalid)
        database.sessionDao().insert(ordinary)
        val id = java.util.UUID.randomUUID().toString()
        database.messageDao().upsert(MessageEntity(id, invalid.id, "USER", "Saved", createdAt = 1, superseded = true))
        val forged = RetainedFavorite(id, invalid.id, 1, "Saved")
        assertTrue(repository.observeRetainedFavorites().first().isEmpty())
        assertTrue(!repository.restoreRetainedFavorite(forged, ProcessWriteGate.generation))
        assertTrue(!repository.deleteRetainedFavorite(forged, ProcessWriteGate.generation))
        assertEquals(ordinary.id, repository.ensureCardFavoriteSession())
    }

    @Test
    fun legacyFavoriteRetainsItsRawKeyAcrossFreshReadsAndTagChanges() = runBlocking {
        val session = repository.ensureCardFavoriteSession()
        val raw = "legacy-saved-42"
        database.messageDao().upsert(MessageEntity(raw, session, "ASSISTANT", "Saved", createdAt = 1, favorite = true))
        val first = repository.observeAllFavorites().first()
        val key = first.messages.single().id.toString()
        assertEquals(raw, first.originalIds[key]?.messageId)
        repository.changeMessageFavorites(setOf(raw), MessageFavoriteChange.SetTag("Group"), ProcessWriteGate.generation)
        val reloaded = repository.observeAllFavorites().first()
        assertEquals(key, reloaded.messages.single().id.toString())
        assertEquals(raw, reloaded.originalIds[key]?.messageId)
        assertEquals("Group", database.messageDao().getByMessageId(raw)?.favoriteTag)
        assertNull(database.messageDao().getByMessageId(key))
    }

    @Test
    fun restoredContainersDoNotStealTheOriginalCardOrGroupSnapshot() = runBlocking {
        val group = GroupChatEntity("room", "Fixture", memberIdsJson = "[]")
        database.groupChatDao().insert(group)
        val message = GroupChatMessageEntity("public", group.id, "assistant", "a", "A", "Answer")
        database.groupChatMessageDao().insertAll(listOf(message))
        val texts = mapOf(message.id to "A: Answer")
        val generation = ProcessWriteGate.generation
        assertTrue(repository.favoriteCard("card", "html", "Saved"))
        assertTrue(repository.favoriteGroupText(group.id, texts, generation))
        val dao = database.messageDao()
        val snapshots = dao.observeAllFavorites().first().map { it.entity }
        assertEquals(2, snapshots.size)
        val owner = checkNotNull(database.sessionDao().getById(snapshots.first().sessionId))
        val second = owner.copy(id = "second", updatedAt = owner.updatedAt + 1)
        database.sessionDao().insert(second)
        val legacy = second.copy(
            id = LEGACY_MINI_FAVORITE_PREFIX + "old",
            title = "",
            lastMessagePreview = "",
            ignoreMemory = true,
            updatedAt = second.updatedAt + 1,
        )
        database.sessionDao().insert(legacy)
        assertEquals(second.id, repository.ensureCardFavoriteSession())
        val originals = snapshots.map { row ->
            row.copy(
                favorite = false,
                favoriteTag = "Keep",
                imageUrlsJson = """["file://saved"]""",
                imageBase64Json = """["AAAA"]""",
            )
        }
        dao.upsertAll(originals)
        repeat(2) {
            repository.favoriteCard("card", "html", "Saved")
            assertTrue(repository.favoriteGroupText(group.id, texts, generation))
        }
        assertEquals(originals.map { it.copy(favorite = true) }.toSet(), dao.observeAllFavorites().first().map { it.entity }.toSet())
        assertTrue(dao.getMessageIdsBySessionId(second.id).isEmpty())
        assertTrue(dao.getMessageIdsBySessionId(legacy.id).isEmpty())
    }

    @Test
    fun unrelatedAndLegacyOwnersAreNeverOverwrittenEvenWhenTextAndIdMatch() = runBlocking {
        sourceSession("archive", archived = true)
        val owner = SessionEntity(
            id = LEGACY_MINI_FAVORITE_PREFIX + "old",
            title = "",
            createdAt = 0,
            updatedAt = 0,
            archived = true,
            ignoreMemory = true,
            folderId = CARD_FAVORITE_SESSION_MARKER,
        )
        database.sessionDao().insert(owner)
        val dao = database.messageDao()
        val body = "```html\nExample\n```"
        for ((key, sessionId) in listOf("a" to "archive", "b" to owner.id)) {
            val id = java.util.UUID.nameUUIDFromBytes("muse-card-favorite:$key\u0000$body".toByteArray()).toString()
            val occupied = MessageEntity(
                id, sessionId, "ASSISTANT", body, createdAt = 1, favoriteTag = "Keep",
                superseded = sessionId == owner.id,
            )
            dao.upsert(occupied)
            assertTrue(repository.favoriteCard(key, "html", "Example"))
            assertEquals(false, repository.favoriteCard(key, "html", "Example"))
            assertEquals(occupied, dao.getByMessageId(id))
        }
        assertEquals(2, dao.observeAllFavorites().first().size)
        val retained = repository.observeRetainedFavorites().first().single()
        assertEquals(FavoriteSourceLookup.LegacySnapshot, repository.inspectFavoriteMessageSource(retained.id))
        repository.changeMessageFavorites(setOf(retained.id), MessageFavoriteChange.SetFavorite(true), ProcessWriteGate.generation)
        assertEquals("Keep", dao.getByMessageId(retained.id)?.favoriteTag)
        assertTrue(!repository.deleteRetainedFavorite(retained, ProcessWriteGate.generation))
        repository.changeMessageFavorites(setOf(retained.id), MessageFavoriteChange.SetFavorite(false), ProcessWriteGate.generation)
        assertTrue(repository.deleteRetainedFavorite(retained, ProcessWriteGate.generation))
        assertNull(database.sessionDao().getById(owner.id))
        assertEquals(2, dao.observeAllFavorites().first().size)
    }

    @Test
    fun groupFavoritesAreIdempotentAndRejectPrivateDeletedAndForeignSources() = runBlocking {
        val group = GroupChatEntity("room", "Fixture", memberIdsJson = "[]")
        database.groupChatDao().insert(group)
        val message = GroupChatMessageEntity("public", group.id, "assistant", "a", "A", "Answer")
        val whisper = message.copy(id = "private", whisperTargetId = "local_user")
        database.groupChatMessageDao().insertAll(listOf(message, whisper))
        val generation = ProcessWriteGate.generation
        val texts = mapOf(message.id to "A: Answer")
        assertTrue(!repository.favoriteGroupText(group.id, texts + (whisper.id to "Private"), generation))
        assertTrue(!repository.favoriteGroupText(group.id, texts, generation - 1))
        assertTrue(!repository.favoriteGroupText("other", texts, generation))
        assertTrue(database.messageDao().observeAllFavorites().first().isEmpty())
        repeat(2) {
            assertTrue(repository.favoriteGroupText(group.id, texts, generation))
            assertTrue(repository.favoriteGroupText(group.id, mapOf(message.id to "Card"), generation, "card-1"))
        }
        database.groupChatMessageDao().deleteById(message.id)
        assertTrue(!repository.favoriteGroupText(group.id, texts, generation))
        assertEquals(listOf("A: Answer", "Card"), database.messageDao().observeAllFavorites().first().map { it.entity.content }.sorted())
    }

    private suspend fun sourceSession(id: String = "source", archived: Boolean = false, isAgent: Boolean = false) {
        database.sessionDao().insert(
            SessionEntity(id = id, title = id, createdAt = 1_000L, updatedAt = 1_000L, archived = archived, isAgentSession = isAgent),
        )
        database.messageDao().upsert(
            MessageEntity(
                id = "$id-msg",
                sessionId = id,
                role = "ASSISTANT",
                content = "<html>card</html>",
                createdAt = 1_000L,
            ),
        )
    }

    @Test
    fun `source lookup distinguishes archives from snapshots and deleted messages`() = runBlocking {
        sourceSession(archived = true, isAgent = true)
        assertEquals(
            FavoriteSourceLookup.Available(FavoriteMessageSource("source", "source-msg", true)),
            repository.inspectFavoriteMessageSource("source-msg"),
        )
        repository.favoriteCard(cardId = "source-msg", language = "html", content = "<html>Card body</html>")
        val snapshot = database.messageDao().observeAllFavorites().first().single().entity.id
        assertEquals(FavoriteSourceLookup.CardSnapshot, repository.inspectFavoriteMessageSource(snapshot))
        database.messageDao().deleteById("source-msg")
        assertEquals(FavoriteSourceLookup.Missing, repository.inspectFavoriteMessageSource("source-msg"))
        assertEquals(FavoriteSourceLookup.CardSnapshot, repository.inspectFavoriteMessageSource(snapshot))
    }

    @Test
    fun `card favorite container is hidden from the archived list`() = runBlocking {
        val containerId = repository.ensureCardFavoriteSession()
        database.sessionDao().insert(
            SessionEntity(
                id = "real-archived",
                title = "real",
                createdAt = 1_000L,
                updatedAt = 1_000L,
                archived = true,
            ),
        )

        val archived = repository.observeArchived().first()

        assertEquals(listOf("real-archived"), archived.map { it.id })
        assertTrue("容器本身必须是归档态", database.sessionDao().getByIds(listOf(containerId)).single().archived)
    }

    @Test
    fun bulkDeleteRetainsOnlyIndependentFavoritesAndCanRetryIncompleteArtifacts() = runBlocking {
        sourceSession()
        sourceSession("archive", archived = true)
        sourceSession("trash")
        database.sessionDao().softDelete("trash", System.currentTimeMillis())
        repository.favoriteCard("source-msg", "html", "<html>saved snapshot</html>")
        val favorite = database.messageDao().observeAllFavorites().first().single().entity
        database.messageDao().setFavorite("source-msg", true)
        assertEquals(2, repository.getSessionCount())
        assertEquals(2, repository.getTotalMessageCount())
        val first = repository.clearConversations { 1 }
        assertEquals(setOf("source", "archive", "trash"), first.sessionIds.toSet())
        assertEquals(1, first.failures)
        assertEquals(0, repository.getSessionCount())
        assertEquals(0, repository.getTotalMessageCount())
        assertEquals(favorite.id, database.messageDao().observeAllFavorites().first().single().entity.id)
        assertEquals(listOf(favorite.sessionId), database.sessionDao().listAllIds())
        val retried = repository.clearConversations { 0 }
        assertEquals(first.sessionIds, retried.sessionIds)
        assertEquals(0, retried.failures)
        assertTrue(repository.hardDeleteAllSessions().isEmpty())
    }

    @Test
    fun bulkDeleteRollsBackBeforeRemovingExternalDataWhenOneRowIsProtected() = runBlocking {
        sourceSession("first")
        sourceSession("protected")
        database.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER protect_chat BEFORE DELETE ON sessions WHEN OLD.id = 'protected' BEGIN SELECT RAISE(IGNORE); END",
        )
        var purged = false
        val result = runCatching {
            repository.clearConversations {
                purged = true
                0
            }
        }
        assertTrue(result.isFailure)
        assertEquals(false, purged)
        assertEquals(2, repository.getSessionCount())
        assertEquals(2, repository.getTotalMessageCount())
    }

    @Test
    fun sharedVisionDescriptionsSurviveUntilLastOwnerIsDeleted() = runBlocking {
        val cache = io.zer0.muse.vision.VisionCache(context)
        val key = io.zer0.muse.vision.VisionCache.CacheKey("", "model", "request", 1)
        cache.put("a", "image", key, "description")
        cache.put("b", "image", key, "description")
        cache.clearSessions(setOf("a"))
        val reopened = io.zer0.muse.vision.VisionCache(context)
        assertEquals("description", reopened.get("b", "image", key))
        reopened.clearSessions(setOf("b"))
        assertEquals(null, io.zer0.muse.vision.VisionCache(context).get("b", "image", key))
    }

    @Test
    fun singleExportRechecksSelectedChatAndOnlyIncludesVisibleRows() = runBlocking {
        sourceSession(archived = true)
        sourceSession("trash")
        database.sessionDao().softDelete("trash", System.currentTimeMillis())
        val container = repository.ensureCardFavoriteSession()
        val visible = requireNotNull(database.messageDao().getByMessageId("source-msg"))
        database.messageDao().upsert(visible.copy(id = "hidden", content = "hidden", deletedAt = 100L))
        assertEquals(listOf("source"), repository.observeExportableSessions().first().map { it.id })
        assertEquals(1, repository.getTotalMessageCount())
        val export = requireNotNull(repository.readSessionForExport("source", 1_000L))
        assertEquals(listOf(visible.content), export.second.map { it.content })
        assertEquals(null, repository.readSessionForExport("source", 2_000L))
        val createdAt = requireNotNull(database.sessionDao().getById(container)).createdAt
        assertEquals(null, repository.readSessionForExport(container, createdAt))
        database.sessionDao().softDelete("source", System.currentTimeMillis())
        assertEquals(null, repository.readSessionForExport("source", 1_000L))
    }

    @Test
    fun `deleting the container is refused and favorites survive`() = runBlocking {
        sourceSession()
        repository.favoriteCard(cardId = "source-msg", language = "html", content = "<html>card</html>")
        val containerId = repository.ensureCardFavoriteSession()
        val favoriteId = database.messageDao().observeAllFavorites().first().single().entity.id

        repository.deleteSession(containerId)
        repository.softDeleteSession(containerId)

        val favorites = database.messageDao().observeAllFavorites().first()
        assertEquals(listOf(favoriteId), favorites.map { it.entity.id })
        assertNotNull("容器行必须还在", database.sessionDao().getByIds(listOf(containerId)).singleOrNull())
    }

    @Test
    fun `deleting the source session keeps the card favorite snapshot`() = runBlocking {
        sourceSession()
        repository.favoriteCard(cardId = "source-msg", language = "html", content = "<html>card</html>")

        repository.deleteSession("source")

        val favorites = database.messageDao().observeAllFavorites().first()
        assertEquals(1, favorites.size)
        assertTrue(favorites.single().entity.content.contains("<html>card</html>"))
        assertTrue("源会话消息应已删除", database.messageDao().getByMessageId("source-msg") == null)
    }

    @Test
    fun `deleting a favorite snapshot keeps the source message`() = runBlocking {
        sourceSession()
        repository.favoriteCard(cardId = "source-msg", language = "html", content = "<html>card</html>")
        val favoriteId = database.messageDao().observeAllFavorites().first().single().entity.id
        assertTrue("快照 id 必须与源消息 id 不同", favoriteId != "source-msg")

        repository.deleteMessage(favoriteId)

        assertNotNull("源会话消息必须还在", database.messageDao().getByMessageId("source-msg"))
        assertTrue(database.messageDao().observeAllFavorites().first().isEmpty())
    }

    @Test
    fun `a database error in a favorite batch rolls back earlier writes`() = runBlocking {
        sourceSession("first")
        sourceSession("second")
        database.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER reject_second_favorite BEFORE UPDATE OF favorite ON messages " +
                "WHEN NEW.favorite = 1 AND (SELECT COUNT(*) FROM messages WHERE favorite = 1) = 1 " +
                "BEGIN SELECT RAISE(ABORT, 'fixture rejected the second update'); END",
        )
        val ids = setOf("first-msg", "second-msg")
        val change = MessageFavoriteChange.SetFavorite(true)

        val failed = runCatching { repository.changeMessageFavorites(ids, change, ProcessWriteGate.generation) }
        assertTrue(failed.isFailure)
        assertTrue(database.messageDao().observeAllFavorites().first().isEmpty())
        database.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_second_favorite")

        val saved = requireNotNull(repository.changeMessageFavorites(ids + "missing", change, ProcessWriteGate.generation))
        assertEquals(ids, saved.messages.map { it.id }.toSet())
        assertEquals(2, saved.changed)
        assertEquals(0, repository.changeMessageFavorites(ids, change, ProcessWriteGate.generation)?.changed)
    }

    @Test
    fun `rewriting a streamed message keeps its committed favorite and group`() = runBlocking {
        sourceSession()
        val message = UIMessage(role = MessageRole.ASSISTANT, content = "First partial text")
        repository.upsertMessage("source", message)
        val ids = setOf(message.id.toString())
        val generation = ProcessWriteGate.generation
        repository.changeMessageFavorites(ids, MessageFavoriteChange.SetFavorite(true), generation)
        repository.changeMessageFavorites(ids, MessageFavoriteChange.SetTag("Research"), generation)

        repository.upsertMessage("source", message.copy(content = "Final text"))

        val saved = requireNotNull(repository.getMessageAsUiMessage(message.id.toString()))
        assertEquals("Final text", saved.content)
        assertTrue(saved.favorite)
        assertEquals("Research", saved.favoriteTag)
    }

    @Test
    fun distinctCardsKeepTheirTagsAndSurviveClearingChats() = runBlocking {
        sourceSession()
        sourceSession("archive", archived = true)
        sourceSession("trash")
        database.sessionDao().softDelete("trash", 1000L)
        val dao = database.messageDao()
        val id = "source-msg"
        val first = "<p>A</p>"
        assertTrue(repository.favoriteCard(id, "html", first))
        val snapshot = dao.observeAllFavorites().first().single().entity
        dao.setMessageFavoriteTag(snapshot.id, "work")
        assertTrue(repository.favoriteCard(id, "html", "<p>B</p>"))
        assertTrue(repository.favoriteCard(id, "svg", "<svg/>"))
        assertEquals(false, repository.favoriteCard(id, "HTML", first))
        assertEquals(setOf("source", "archive", "trash"), repository.hardDeleteAllSessions().toSet())
        val saved = dao.observeAllFavorites().first().map { it.entity }
        assertEquals(3, saved.size)
        assertEquals("work", saved.single { it.id == snapshot.id }.favoriteTag)
        assertTrue(saved.single { it.id == snapshot.id }.content.contains(first))
        assertEquals(listOf(snapshot.sessionId), database.sessionDao().listAllIds())
    }

    @Test
    fun groupAndWorkbenchActionsStoreIndependentSnapshots() = runBlocking {
        val artifacts = io.zer0.muse.data.artifact.ArtifactRepository(database.artifactDao())
        val library = io.zer0.muse.ui.markdown.CardLibrary(context, repository, artifacts)
        for (source in listOf("group-message", "space-id")) {
            val html = "<p>$source</p>"
            repeat(2) {
                library.store(source, io.zer0.muse.ui.markdown.CardAction.Save("html", html))
                library.store(source, io.zer0.muse.ui.markdown.CardAction.Favorite("html", html, "HTML", source))
            }
            assertEquals(html, artifacts.getByMessage(source).single().content)
        }
        assertEquals(2, database.messageDao().observeAllFavorites().first().size)
    }

    @Test
    fun legacyCardAndItsTagAreNotReplacedByASibling() = runBlocking {
        val sessionId = repository.ensureCardFavoriteSession()
        val legacy = java.util.UUID.nameUUIDFromBytes("muse-card-favorite:reply".toByteArray()).toString()
        val dao = database.messageDao()
        dao.upsert(
            MessageEntity(
                id = legacy,
                sessionId = sessionId,
                role = "ASSISTANT",
                content = "```html\n<p>old</p>\n```",
                favorite = true,
                favoriteTag = "previous",
                createdAt = 1L,
            ),
        )
        assertTrue(repository.favoriteCard("reply", "html", "<p>new</p>"))
        assertEquals(false, repository.favoriteCard("reply", "html", "<p>old</p>"))
        assertEquals("previous", dao.getById(sessionId, legacy)?.favoriteTag)
        assertEquals(2, dao.observeAllFavorites().first().size)
    }
}
