package io.zer0.muse.miniphone.ui.chat

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import io.zer0.muse.miniphone.api.MiniPhoneHost
import io.zer0.muse.miniphone.api.MpCharacter
import io.zer0.muse.miniphone.api.MpChatTurn
import io.zer0.muse.miniphone.api.MpProfile
import io.zer0.muse.miniphone.api.MpReplyEvent
import io.zer0.muse.miniphone.data.chat.MpChatModel
import io.zer0.muse.miniphone.data.db.MpActorType
import io.zer0.muse.miniphone.data.db.MpMessageStatus
import io.zer0.muse.miniphone.data.db.MpMessageType
import io.zer0.muse.miniphone.data.db.dao.MpMessageDao
import io.zer0.muse.miniphone.data.db.entity.MpMessageEntity
import io.zer0.muse.miniphone.data.settings.DataStoreMpMomentAutoStore
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatSegmentTest {
    private val prefs = MemoryPreferences()
    private val rows = TextRows()
    private val host = SegmentHost()

    @Test
    fun persistedOverridesDoNotResetReminder() = runBlocking {
        val first = DataStoreMpMomentAutoStore(prefs)
        first.setChatProactiveEnabled(true)
        first.setChatEntry("a", false)
        first.setChatEntry("b", true)
        val second = DataStoreMpMomentAutoStore(prefs)
        assertEquals(mapOf("a" to false, "b" to true), second.chatEntries.first())
        assertTrue(second.isChatProactiveEnabled())
        second.setChatEntry("a", true)
        assertEquals(mapOf("a" to true, "b" to true), first.chatEntries.first())
    }

    @Test
    fun interruptedTurnWaitsForManualRetryAndKeepsBinding() = runBlocking {
        val a = host.selection
        rows.append(0)
        ChatSegment(rows, prefs).reply(host, "t", "a", "0", retry = false)
        assertTrue(host.calls.isEmpty())
        host.selection = MpChatModel("new", "b", "new-route")
        ChatSegment(rows, prefs).reply(host, "t", "a", "0", retry = true).first()
        rows.append(54)
        ChatSegment(rows, prefs).reply(host, "t", "a", "54", retry = false).first()
        rows.append(110)
        ChatSegment(rows, prefs).reply(host, "t", "a", "110", retry = false).first()
        assertEquals(listOf(a, a, host.selection), host.calls)
        assertEquals(3, rows.data.size)
        assertFalse(prefs.data.value.asMap().values.any { it.toString().contains("fixture") })
    }

    @Test
    fun wrongOwnerOrThreadNeverDispatches() = runBlocking {
        rows.append(0)
        val segment = ChatSegment(rows, prefs)
        assertTrue(runCatching { segment.reply(host, "t", "b", "0", retry = false).first() }.isFailure)
        assertTrue(runCatching { segment.reply(host, "wrong", "a", "0", retry = false).first() }.isFailure)
        assertTrue(host.calls.isEmpty())
        assertTrue(prefs.data.value.asMap().isEmpty())
    }

    @Test
    fun retryOfEarlierFailureDoesNotFollowChangedModel() = runBlocking {
        val original = host.selection
        rows.append(0)
        ChatSegment(rows, prefs).reply(host, "t", "a", "0", retry = false).first()
        rows.append(20)
        ChatSegment(rows, prefs).reply(host, "t", "a", "20", retry = false).first()
        host.selection = MpChatModel("other", "y", "route-y")
        rows.append(80)
        ChatSegment(rows, prefs).reply(host, "t", "a", "80", retry = false).first()
        ChatSegment(rows, prefs).reply(host, "t", "a", "0", retry = true).first()
        assertEquals(listOf(original, original, host.selection, original), host.calls)
    }

    private suspend fun attempt(id: String, retry: Boolean) =
        ChatSegment(rows, prefs).reply(host, "t", "a", id, retry).first()

    @Test
    fun unboundHistoryOrLostRouteCannotChooseNewSelection() = runBlocking {
        rows.append(0)
        assertTrue(runCatching { attempt("0", true) }.isFailure)
        assertEquals(0, host.selections)
        attempt("0", false)
        prefs.data.value = emptyPreferences()
        assertTrue(runCatching { attempt("0", true) }.isFailure)
        assertEquals(1, host.selections)
        assertEquals(1, host.calls.size)
    }

    @Test
    fun replacedRowAndCorruptReceiptAreRejected() = runBlocking {
        rows.append(0)
        attempt("0", false)
        val row = rows.data.single()
        rows.data[0] = row.copy(content = "replacement")
        assertTrue(runCatching { attempt("0", true) }.isFailure)
        rows.data[0] = row
        val key = prefs.data.value.asMap().keys.single { it.name.contains(".row.") }
        prefs.data.value = prefs.data.value.toMutablePreferences().apply {
            this[androidx.datastore.preferences.core.stringPreferencesKey(key.name)] = "corrupt"
        }
        assertTrue(runCatching { attempt("0", true) }.isFailure)
        assertEquals(1, host.calls.size)
    }

    @Test
    fun sameTimestampReceiptsAreIndependentAndDeletionIsScoped() = runBlocking {
        rows.append(0)
        attempt("0", false)
        rows.data.add(rows.data.first().copy(id = "1"))
        attempt("1", false)
        assertEquals(2, prefs.data.value.asMap().keys.count { it.name.contains(".row.") })
        ChatSegment.erase(prefs, "t", "0") { rows.data.removeAt(0) }
        assertEquals(1, prefs.data.value.asMap().keys.count { it.name.contains(".row.") })
        attempt("1", true)
        ChatSegment.erase(prefs, "unrelated") { }
        assertTrue(prefs.data.value.asMap().isNotEmpty())
        ChatSegment.erase(prefs, "t") { rows.data.clear() }
        assertTrue(prefs.data.value.asMap().isEmpty())
    }

    @Test
    fun reCollectingTheSameRoundDoesNotSendTwice() = runBlocking {
        rows.append(0)
        val round = ChatSegment(rows, prefs).reply(host, "t", "a", "0", retry = false)
        round.first()
        assertTrue(runCatching { round.first() }.isFailure)
        assertEquals(1, host.calls.size)
    }

    @Test
    fun deletedHistoryDoesNotStayInPendingRequest() = runBlocking {
        rows.append(0)
        rows.append(1)
        val round = ChatSegment(rows, prefs).reply(host, "t", "a", "1", retry = false)
        rows.data.removeAt(0)
        assertTrue(runCatching { round.first() }.isFailure)
        assertTrue(host.calls.isEmpty())
    }

    @Test
    fun concurrentCreationAllowsOneDisclosure() = runBlocking {
        rows.append(0)
        val attempts = List(2) {
            async(kotlinx.coroutines.Dispatchers.Default) { runCatching { attempt("0", false) }.isSuccess }
        }
        assertEquals(1, attempts.count { it.await() })
        assertEquals(1, host.calls.size)
        assertEquals(1, host.selections)
    }

    @Test
    fun blockedDispatchChecksRevocationAndDeletionAgain() = runBlocking {
        rows.append(0)
        val segment = ChatSegment(rows, prefs)
        val prepared = segment.reply(host, "t", "a", "0", retry = false)
        host.revoked = true
        assertTrue(runCatching { prepared.first() }.isFailure)
        host.revoked = false
        val pending = kotlinx.coroutines.CompletableDeferred<Unit>()
        host.pending = pending
        val retry = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { runCatching { attempt("0", true) } }
        assertTrue(runCatching { attempt("0", true) }.isFailure)
        ChatSegment.erase(prefs) { rows.data.clear() }
        pending.complete(Unit)
        assertTrue(retry.await().isFailure)
        assertTrue(host.calls.isEmpty())
    }

    @Test
    fun unreadableSettingsEmitFailureAndRetryCanRecover() = runBlocking {
        var broken = true
        val store = DataStoreMpMomentAutoStore(object : DataStore<Preferences> by prefs {
            override val data = flow {
                if (broken) throw java.io.IOException("fixture")
                emit(prefs.data.value)
            }
        })
        assertEquals(null, store.chatEntries.first())
        broken = false
        assertEquals(emptyMap<String, Boolean>(), store.chatEntries.first())
    }

    private suspend fun sendAndSettle(minute: Int) {
        rows.append(minute)
        attempt(minute.toString(), false)
        rows.data[rows.data.lastIndex] = rows.data.last().copy(status = MpMessageStatus.SENT)
    }

    @Test
    fun deletedHeadStillUsesSurvivingRouteAfterRestart() = runBlocking {
        val x = host.selection
        sendAndSettle(0)
        sendAndSettle(1)
        ChatSegment.erase(prefs, "t", "1") { rows.data.removeAt(1) }
        host.selection = MpChatModel("other", "y", "route-y")
        sendAndSettle(2)
        assertEquals(listOf(x, x, x), host.calls)
        assertEquals(1, host.selections)
    }

    @Test
    fun missingReceiptAfterHeadRemovalCannotRerouteText() = runBlocking {
        sendAndSettle(0)
        prefs.data.value = emptyPreferences()
        host.selection = MpChatModel("other", "y", "route-y")
        assertTrue(runCatching { sendAndSettle(1) }.isFailure)
        assertEquals(1, host.calls.size)
        assertEquals(1, host.selections)
    }

    @Test
    fun conflictingSameSegmentReceiptsAreRejected() = runBlocking {
        sendAndSettle(0)
        val first = rows.data.removeAt(0)
        val old = prefs.data.value
        prefs.data.value = emptyPreferences()
        host.selection = MpChatModel("other", "y", "route-y")
        sendAndSettle(1)
        val combined = prefs.data.value.toMutablePreferences()
        old.asMap().filterKeys { it.name.contains(".row.") }.forEach { (key, value) ->
            combined[androidx.datastore.preferences.core.stringPreferencesKey(key.name)] = value.toString()
        }
        prefs.data.value = combined
        rows.data.add(0, first)
        assertTrue(runCatching { sendAndSettle(2) }.isFailure)
        assertEquals(2, host.calls.size)
    }

    @Test
    fun revokedSurvivingRouteDoesNotUseNewSelection() = runBlocking {
        sendAndSettle(0)
        sendAndSettle(1)
        ChatSegment.erase(prefs, "t", "1") { rows.data.removeAt(1) }
        host.selection = MpChatModel("other", "y", "route-y")
        host.revoked = true
        assertTrue(runCatching { sendAndSettle(2) }.isFailure)
        assertEquals(1, host.selections)
        assertEquals(2, host.calls.size)
    }

    @Test
    fun diskBindingSurvivesHeadDeletionAndStoreRestart() = runBlocking {
        val dir = java.nio.file.Files.createTempDirectory("mp-route").toFile()
        val file = dir.resolve("chat.preferences_pb")
        suspend fun withStore(block: suspend (DataStore<Preferences>) -> Unit) {
            val job = kotlinx.coroutines.SupervisorJob()
            val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO + job)
            try {
                block(androidx.datastore.preferences.core.PreferenceDataStoreFactory.create(scope = scope) { file })
            } finally {
                job.cancel()
                job.join()
            }
        }
        val x = host.selection
        try {
            withStore { store ->
                for (minute in 0..1) {
                    rows.append(minute)
                    ChatSegment(rows, store).reply(host, "t", "a", minute.toString(), false).first()
                    rows.data[minute] = rows.data[minute].copy(status = MpMessageStatus.SENT)
                }
                ChatSegment.erase(store, "t", "1") { rows.data.removeAt(1) }
            }
            assertTrue(file.isFile)
            host.selection = MpChatModel("other", "y", "route-y")
            withStore { reopened ->
                rows.append(2)
                ChatSegment(rows, reopened).reply(host, "t", "a", "2", false).first()
            }
            assertEquals(listOf(x, x, x), host.calls)
        } finally {
            file.delete()
            dir.delete()
        }
    }

    private class MemoryPreferences : DataStore<Preferences> {
        override val data = MutableStateFlow(emptyPreferences())
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            transform(data.value).also { data.value = it }
    }

    private class SegmentHost : MiniPhoneHost {
        var selection = MpChatModel("p", "m", "route-x")
        val calls = mutableListOf<MpChatModel>()
        var selections = 0
        var revoked = false
        var pending: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        override suspend fun selectedChatModel(): MpChatModel {
            selections += 1
            return selection
        }
        override fun respondInSegment(
            characterId: String,
            history: List<MpChatTurn>,
            model: MpChatModel,
            retry: Boolean,
            verify: suspend () -> Unit,
        ) = flow {
            pending?.await()
            verify()
            check(!revoked)
            calls.add(model)
            emit(MpReplyEvent.Failed)
        }
        override fun observeCharacters() = flowOf(emptyList<MpCharacter>())
        override fun observeProfile() = flowOf(MpProfile(""))
        override fun respond(characterId: String, history: List<MpChatTurn>) = error("Unexpected unbound request")
        override suspend fun composeMoment(characterId: String, hint: String?) = error("Unexpected moment")
        override suspend fun composeProactiveMessage(characterId: String, hint: String?) = error("Unexpected proactive request")
        override suspend fun synthesizeVoice(text: String, emotion: String?) = error("Unexpected voice")
        override suspend fun transcribeVoice(wavBytes: ByteArray) = error("Unexpected transcription")
        override suspend fun supportsVoiceTranscription() = false
    }

    private class TextRows : MpMessageDao {
        val data = mutableListOf<MpMessageEntity>()
        fun append(minute: Int) {
            data.add(MpMessageEntity("$minute", "t", "a", MpActorType.USER, MpMessageType.TEXT, "fixture", createdAt = minute * 60_000L, status = MpMessageStatus.SENDING))
        }
        override suspend fun getMessage(messageId: String) = data.first { it.id == messageId }
        override suspend fun dialogue(threadId: String, owner: String, target: String, time: Long) = data.filter { it.createdAt < time || (it.createdAt == time && it.id <= target) }.asReversed()
        override fun observeMessages(threadId: String) = error("Unexpected observer")
        override suspend fun pageMessages(threadId: String, limit: Int, offset: Int) = error("Unexpected page")
        override fun findableImages(threadId: String, owner: String, marker: String) = error("Unexpected lookup")
        override suspend fun insert(message: MpMessageEntity) = error("Unexpected write")
        override suspend fun updateStatus(messageId: String, status: MpMessageStatus) = error("Unexpected status")
        override suspend fun deleteMessage(messageId: String) = error("Unexpected deletion")
        override suspend fun countInThread(threadId: String) = error("Unexpected count")
        override suspend fun lastMessageAt(threadId: String, sender: String) = error("Unexpected timestamp")
        override suspend fun deleteInThread(threadId: String) = error("Unexpected deletion")
        override suspend fun deleteAll() = error("Unexpected deletion")
    }
}
