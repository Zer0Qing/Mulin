package io.zer0.muse.ui.chat

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.StoredMessageKey
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.chat.ConversationTree
import io.zer0.muse.data.session.FavoriteAddress
import io.zer0.muse.data.session.FavoriteMessageSource
import io.zer0.muse.data.session.FavoriteSourceLookup
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MessageFtsRuntime
import io.zer0.muse.data.session.MessageImageStore
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.perf.ChatMessageWindow
import java.io.File
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class FavoriteReturnAnchorTest {
    private val session = "fixture-chat"
    private val raw = "qa-1651-product-original-non-uuid"
    private val target = UIMessage(
        role = MessageRole.USER, content = "Same body", createdAt = 1, storedKey = StoredMessageKey(raw, session),
    )
    private val address = FavoriteAddress(raw, session, 1, 3)
    private val request = ChatMessageLocation(session, 2, 3, raw, null, target.id.toString(), address)
    private val anchor = FavoriteReturnAnchor(request, 0)

    private fun rows(messages: List<UIMessage>) = messages.flatMapIndexed { index, message ->
        ChatMessageRenderRows.project(message, isStreaming = false, hasRichContent = false, messageIndex = index)
    }

    @Test
    fun rawUserKeyIsInBothTheContextAndTheActiveFirstPage() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val previous = MessageFtsRuntime.useFts5
        MessageFtsRuntime.useFts5 = true
        val db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        try {
            val repository = SessionRepository(
                db.sessionDao(), db.messageDao(), db, context, MessageImageStore(File(context.cacheDir, "fixture-anchor")),
            )
            db.sessionDao().insert(SessionEntity(session, "Synthetic", 1, 1))
            val first = MessageEntity(raw, session, "USER", "Product QA favorite legacy key", createdAt = 1, seq = 1, favorite = true)
            val newer = (1..31).map { i ->
                first.copy(id = "qa-1651-filler-$i", content = "Synthetic newer favorite $i", createdAt = i + 1L, seq = i + 1L)
            }
            val tail = listOf("ASSISTANT", "TOOL", "TOOL", "ASSISTANT").mapIndexed { i, role ->
                first.copy(id = "qa-roles-$i", role = role, content = "Tail $i", createdAt = 60L + i, seq = 60L + i, favorite = false)
            }
            db.messageDao().upsertAll(
                listOf(first) + newer + listOf(
                    first.copy(id = "qa-real-hidden-system", role = "SYSTEM", createdAt = 41, seq = 41, parentMessageId = raw),
                    first.copy(id = "qa-real-hidden-tool", role = "TOOL", createdAt = 42, seq = 42),
                ) + tail,
            )
            val (display, stored) = repository.observeAllFavorites().first().originalIds.entries.single { it.value.messageId == raw }
            val page = repository.readChatHistoryPage(session, pageSize = 50)
            assertNull(page.older)
            assertEquals(38, page.messages.size)
            val active = ConversationTree.build(page.messages).displayMessages
            val messages = ChatMessageWindow.project(active, 50, { isRenderableChatMessage(it) }).visible
            val actual = messages.single { it.storedKey?.id == raw }
            assertEquals(MessageRole.USER, actual.role)
            assertEquals(first.content, actual.content)
            assertEquals(display, actual.id.toString())
            assertNotEquals(raw, display)
            val contextTarget = requireNotNull(repository.readChatMessageContext(session, raw)).messages.single()
            assertEquals(actual.storedKey, contextTarget.storedKey)
            val location = request.copy(generation = stored.generation, displayId = display, favoriteAddress = stored)
            val rendered = rows(messages)
            val landing = requireNotNull(FavoriteReturnAnchor(location, 0).row(rendered, 0, emptySet()))
            println("history=${page.messages.size} active=${active.size} renderable=${messages.size} row=${landing.index} display=$display")
            assertEquals(0, landing.index)
            assertNotEquals(rendered.last().key, landing.key)
            assertEquals(raw, rendered[landing.index].message?.storedKey?.id)

            db.messageDao().upsertAll(
                (1..74).map { i ->
                    first.copy(id = "long-$i", createdAt = 64L + i, seq = 64L + i, favorite = false)
                },
            )
            val latest = repository.readChatHistoryPage(session, pageSize = 50)
            val previousPage = repository.readChatHistoryPage(session, requireNotNull(latest.older), 50)
            val beginning = repository.readChatHistoryPage(session, requireNotNull(previousPage.older), 50)
            assertEquals(listOf(50, 50, 12), listOf(latest, previousPage, beginning).map { it.messages.size })
            assertNull(beginning.older)
            val combined = beginning.messages + previousPage.messages + latest.messages
            val expanded = ConversationTree.build(combined).displayMessages
            assertEquals(112, expanded.size)
            assertEquals(1, expanded.count { it.storedKey?.id == raw })
            assertEquals(display, expanded.first().id.toString())
            assertEquals(0, FavoriteReturnAnchor(location, 0).row(rows(expanded), 0, emptySet())?.index)
        } finally {
            db.close()
            MessageFtsRuntime.useFts5 = previous
        }
    }

    @Test
    fun neverUsesTheParentSameTextAnotherSessionOrHiddenRow() {
        val parent = target.copy(id = Uuid.random(), storedKey = StoredMessageKey("parent", session))
        val projected = rows(listOf(parent, target, parent.copy(id = Uuid.random())))
        val exact = requireNotNull(anchor.row(projected, 3, emptySet()))
        assertEquals(4, exact.index)
        assertEquals(projected[1].key, exact.key)
        assertNull(anchor.row(projected, 3, setOf(request.displayId)))
        for (other in listOf(
            parent,
            target.copy(storedKey = StoredMessageKey(raw, "different")),
            target.copy(storedKey = StoredMessageKey("replaced", session)),
            target.copy(storedKey = null),
            target.copy(createdAt = 2),
            target.copy(role = MessageRole.SYSTEM),
            target.copy(role = MessageRole.TOOL),
        )) assertNull(anchor.row(rows(listOf(other)), 0, emptySet()))
        assertNull(FavoriteReturnAnchor(request.copy(favoriteAddress = null), 0).row(projected, 0, emptySet()))
    }

    @Test
    fun pagesUntilTheExactTargetAndYieldsToManualScroll() = runBlocking {
        val vm = mockk<ChatViewModel>()
        val state = MutableStateFlow(
            ChatUiState(hasMoreHistory = true, favoriteStorageIds = mapOf(request.displayId to address)),
        )
        val newer = List(110) { target.copy(id = Uuid.random(), storedKey = StoredMessageKey("next-$it", session)) }
        val messages = MutableStateFlow(newer.takeLast(50))
        every { vm.snapshot } answers { state.value }
        every { vm.state } returns state
        every { vm.messages } returns messages
        val source = FavoriteMessageSource(session, raw, false)
        coEvery { vm.inspectFavoriteSource(request.displayId) } returns FavoriteSourceLookup.Available(source)
        every { vm.loadMoreHistory(true) } answers {
            messages.value = if (messages.value.size == 50) newer.takeLast(100) else listOf(target) + newer
        }
        assertTrue(anchor.load(vm) { true })
        verify(exactly = 2) { vm.loadMoreHistory(true) }
        assertNull(anchor.row(rows(messages.value.takeLast(50)), 0, emptySet()))
        assertEquals(0, anchor.row(rows(messages.value), 0, emptySet())?.index)
        val demand = ChatHistoryPagingDemand()
        messages.value = newer.takeLast(50)
        every { vm.loadMoreHistory(true) } answers {
            demand.userScroll(towardsEarlier = true)
            messages.value = listOf(target) + newer
        }
        assertFalse(anchor.load(vm) { demand.mayRestore(anchor.revision) })
        coEvery { vm.inspectFavoriteSource(request.displayId) } returns FavoriteSourceLookup.Available(source.copy(superseded = true))
        assertFalse(anchor.load(vm) { true })
        coEvery { vm.inspectFavoriteSource(request.displayId) } returns FavoriteSourceLookup.Missing
        assertFalse(anchor.load(vm) { true })
        coEvery { vm.inspectFavoriteSource(request.displayId) } returns FavoriteSourceLookup.ReadFailed
        assertFalse(anchor.load(vm) { true })
        verify(exactly = 3) { vm.loadMoreHistory(true) }
    }
}
