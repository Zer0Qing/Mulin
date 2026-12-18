package io.zer0.muse.channel

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.zer0.common.AppJson
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.jsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
@OptIn(ExperimentalCoroutinesApi::class)
class TelegramIdentityRecoveryTest {
    @get:Rule val storage = TemporaryFolder()
    private val legacy = AppJson.decodeFromString(
        ChannelConfig.serializer(),
        """{"id":"legacy","platform":"TELEGRAM","assistantId":"fixture","appSecret":"synthetic","replyRouteId":"old","groupTriggerMode":"mention"}""",
    )

    @Test
    fun oldBindingWaitsForIdentityBeforeRecordingTheGroupMentionOrOffset() = runTest {
        assertTrue(legacy.hasActiveBinding)
        val context = context()
        var identityAttempts = 0
        var pollAttempts = 0
        val receiver = TelegramReceiver(
            manager(MutableStateFlow(listOf(legacy))),
            context,
            backgroundScope,
            getIdentity = {
                when (++identityAttempts) {
                    1 -> Result.failure(IOException("fixture disconnected"))
                    2 -> Result.success("Bot")
                    else -> Result.success("@fixture_bot")
                }
            },
            getUpdates = { _, offset, handle ->
                pollAttempts++
                if (pollAttempts > 1) assertEquals(8L, offset)
                Result.success(taggedBatch(handle))
            },
        )
        val offsetFile = telegramOffsetFile(context, legacy.replyScope)
        try {
            receiver.restart()
            runCurrent()
            assertEquals(1, identityAttempts)
            assertEquals(0, pollAttempts)
            assertFalse(offsetFile.exists())
            advanceTimeBy(5_000)
            runCurrent()
            assertEquals(2, identityAttempts)
            assertEquals(0, pollAttempts)
            assertFalse(offsetFile.exists())
            advanceTimeBy(10_000)
            runCurrent()
            assertEquals(1, pollAttempts)
            val messages = ChannelInbox.messages.value.filter { it.sourceChannelId == legacy.id }
            val mentioned = messages.single { it.anchor?.messageId == "51" }
            assertEquals("-10#topic:29", mentioned.from)
            assertTrue(mentioned.isMentioned)
            assertFalse(messages.single { it.anchor?.messageId == "52" }.isMentioned)
            assertEquals(
                ChannelReplyDecision.REPLY,
                ChannelReplyGate.decide(legacy, mentioned, mentioned.summary, aiPaused = false, currentHour = 12),
            )
            assertEquals("8", offsetFile.readText())
            advanceTimeBy(5_000)
            runCurrent()
            assertEquals(2, pollAttempts)
            assertEquals(2, ChannelInbox.messages.value.count { it.sourceChannelId == legacy.id })
        } finally {
            receiver.stop()
        }
    }

    @Test
    fun oldPollReturningAfterRebindDoesNotAdvanceEitherCursorOrDeliver() = runTest {
        val context = context()
        val old = legacy.copy(botDisplayName = "@fixture_bot")
        val replacement = old.copy(replyRouteId = "new", appSecret = "new-synthetic", botDisplayName = "@next_bot")
        val channels = MutableStateFlow(listOf(old))
        val finishOld = CompletableDeferred<Unit>()
        var knownIdentityPolls = 0
        val receiver = TelegramReceiver(
            manager(channels),
            context,
            backgroundScope,
            getIdentity = { error("A known handle needs no identity request") },
            getUpdates = { secret, _, handle ->
                knownIdentityPolls++
                if (secret == old.appSecret) {
                    withContext(NonCancellable) { finishOld.await() }
                    Result.success(taggedBatch(handle))
                } else {
                    Result.success(TelegramClient.Updates(emptyList(), null))
                }
            },
        )
        try {
            receiver.restart()
            runCurrent()
            assertEquals(1, knownIdentityPolls)
            channels.value = listOf(replacement)
            runCurrent()
            assertEquals(2, knownIdentityPolls)
            finishOld.complete(Unit)
            runCurrent()
            assertFalse(telegramOffsetFile(context, old.replyScope).exists())
            assertFalse(telegramOffsetFile(context, replacement.replyScope).exists())
            assertTrue(ChannelInbox.messages.value.none { it.sourceChannelId == old.id })
        } finally {
            finishOld.complete(Unit)
            receiver.stop()
        }
    }

    @Test
    fun unauthorizedWaitsForAnExplicitRetryEvenWhenAnotherBindingChanges() = rejectedIdentity(401)

    @Test
    fun forbiddenWaitsForAnExplicitRetryEvenWhenAnotherBindingChanges() = rejectedIdentity(403)

    private fun rejectedIdentity(status: Int) = runTest {
        val refusing = legacy.copy(id = "refusing-$status")
        val other = legacy.copy(id = "other-$status", appSecret = "other-fixture", botDisplayName = "@other_bot")
        val channels = MutableStateFlow(listOf(refusing, other))
        val context = context()
        var identityAttempts = 0
        var accepted = false
        var primaryPolls = 0
        var otherPolls = 0
        val receiver = TelegramReceiver(
            manager(channels),
            context,
            backgroundScope,
            getIdentity = {
                assertEquals(refusing.appSecret, it)
                identityAttempts++
                if (accepted) {
                    Result.success("@fixture_bot")
                } else {
                    Result.failure(ChannelHttpFailure(status, 1, body = "sensitive-fixture-marker"))
                }
            },
            getUpdates = { secret, offset, _ ->
                if (secret == refusing.appSecret) primaryPolls++ else otherPolls++
                Result.success(TelegramClient.Updates(emptyList(), offset))
            },
        )
        try {
            receiver.restart()
            runCurrent()
            assertEquals("HTTP $status", ChannelRuntimeRegistry.statuses.value[refusing.id]?.lastError)
            assertEquals(1, identityAttempts)
            assertEquals(0, primaryPolls)
            advanceTimeBy(65_000)
            channels.value = listOf(refusing, other.copy(name = "renamed"))
            receiver.ensureStarted()
            runCurrent()
            assertEquals(1, identityAttempts)
            assertEquals(0, primaryPolls)
            assertFalse(telegramOffsetFile(context, refusing.replyScope).exists())
            assertEquals(ChannelConnectionState.AUTH_ERROR, ChannelRuntimeRegistry.statuses.value[refusing.id]?.state)
            assertTrue(otherPolls > 1)
            val otherBefore = otherPolls
            accepted = true
            receiver.retry(refusing)
            runCurrent()
            assertEquals(2, identityAttempts)
            assertEquals(1, primaryPolls)
            assertEquals(otherBefore, otherPolls)
            assertEquals(ChannelConnectionState.CONNECTED, ChannelRuntimeRegistry.statuses.value[refusing.id]?.state)
        } finally {
            receiver.stop()
        }
    }

    @Test
    fun cachedIdentityStopsPollingAfterRejectionAndNewPairingStartsFresh() = runTest {
        val old = legacy.copy(id = "reconfigured", botDisplayName = "@old_bot")
        val replacement = old.copy(replyRouteId = "replacement", appSecret = "replacement-fixture", botDisplayName = "")
        val channels = MutableStateFlow(listOf(old))
        val context = context()
        var oldPolls = 0
        var newChecks = 0
        var newPolls = 0
        val receiver = TelegramReceiver(
            manager(channels),
            context,
            backgroundScope,
            getIdentity = {
                assertEquals(replacement.appSecret, it)
                newChecks++
                Result.success("@fixture_bot")
            },
            getUpdates = { secret, offset, _ ->
                if (secret == old.appSecret) {
                    oldPolls++
                    Result.failure(ChannelHttpFailure(403, null))
                } else {
                    newPolls++
                    Result.success(TelegramClient.Updates(emptyList(), offset))
                }
            },
        )
        try {
            receiver.restart()
            runCurrent()
            advanceTimeBy(30_000)
            runCurrent()
            assertEquals(1, oldPolls)
            assertEquals(0, newChecks)
            assertEquals(ChannelConnectionState.AUTH_ERROR, ChannelRuntimeRegistry.statuses.value[old.id]?.state)
            channels.value = listOf(replacement)
            runCurrent()
            assertEquals(1, oldPolls)
            assertEquals(1, newChecks)
            assertEquals(1, newPolls)
            assertFalse(telegramOffsetFile(context, old.replyScope).exists())
            assertEquals(ChannelConnectionState.CONNECTED, ChannelRuntimeRegistry.statuses.value[old.id]?.state)
        } finally {
            receiver.stop()
        }
    }

    @Test
    fun limitsDelayIdentityChecksAndBodyCodesUseSafeStructuredErrors() = runTest {
        for (status in listOf(401, 403, 429)) {
            val failure = assertThrows(ChannelHttpFailure::class.java) {
                telegramIdentityHandle(
                    """{"ok":false,"error_code":$status,"description":"sensitive-fixture-marker","parameters":{"retry_after":12}}""",
                )
            }
            assertEquals(status, failure.status)
            assertEquals("HTTP $status", failure.message)
            assertEquals(if (status == 429) 12_000L else null, failure.retryAfterMillis)
        }
        var attempts = 0
        var polls = 0
        val context = context()
        val receiver = TelegramReceiver(
            manager(MutableStateFlow(listOf(legacy))),
            context,
            backgroundScope,
            getIdentity = {
                if (++attempts == 1) Result.failure(ChannelHttpFailure(429, 12_000L)) else Result.success("@fixture_bot")
            },
            getUpdates = { _, offset, _ ->
                polls++
                Result.success(TelegramClient.Updates(emptyList(), offset))
            },
        )
        try {
            receiver.restart()
            runCurrent()
            advanceTimeBy(11_999)
            runCurrent()
            assertEquals(1, attempts)
            assertEquals(0, polls)
            advanceTimeBy(1)
            runCurrent()
            assertEquals(2, attempts)
            assertEquals(1, polls)
        } finally {
            receiver.stop()
        }
    }

    private fun taggedBatch(handle: String): TelegramClient.Updates {
        val text = "😀 @fixture_bot 请看看"
        val entities = AppJson.parseToJsonElement("""[{"type":"mention","offset":3,"length":12}]""").jsonArray
        val tagged = telegramBotMentioned(text, entities, handle, "fixture")
        return TelegramClient.Updates(
            listOf(
                TelegramClient.InboundMsg(
                    -10,
                    text,
                    "supergroup",
                    updateId = 6,
                    isMentioned = tagged,
                    messageId = 51,
                    threadId = 29,
                ),
                TelegramClient.InboundMsg(
                    -10,
                    "@another_bot 请看看",
                    "supergroup",
                    updateId = 7,
                    isMentioned = false,
                    messageId = 52,
                    threadId = 29,
                ),
            ),
            nextOffset = 8,
        )
    }

    private fun manager(channels: MutableStateFlow<List<ChannelConfig>>): ChannelManager = mockk<ChannelManager>().also {
        every { it.channels } returns channels
        coEvery { it.refresh() } returns Unit
    }

    private fun context(): Context {
        val dir = storage.newFolder()
        return object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = dir
        }
    }
}
