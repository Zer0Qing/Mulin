package io.zer0.muse.ui.chat

import android.content.Context
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.zer0.ai.ChatService
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.ai.core.UtilityPurpose
import io.zer0.muse.data.session.SessionRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatTranslationCoordinatorTest {
    private class Fixture(
        override val scope: CoroutineScope,
        translations: Map<String, String> = emptyMap(),
    ) : ChatTranslationCoordinator.Host {
        val source = UIMessage(role = MessageRole.USER, content = "fixture question", translations = translations)
        val record = mockk<SessionRepository.TranslationSource>()
        override val state = MutableStateFlow(ChatUiState())
        override val messages = MutableStateFlow(listOf(source))
        override val appContext = mockk<Context> {
            every { getString(any()) } returns "fixture status"
        }
        override val chatService = mockk<ChatService>()
        override val sessionRepository = mockk<SessionRepository> {
            coEvery { resolveTranslationSource("fixture-session", source, any()) } returns record
        }
        val coordinator = ChatTranslationCoordinator(this)
        val invalidated = mutableListOf<String>()

        override fun displayedSessionId() = "fixture-session"
        override fun updateMessages(transform: (List<UIMessage>) -> List<UIMessage>) = messages.update(transform)
        override fun classifyErrorType(message: String, throwable: Throwable?) = ChatErrorType.NETWORK
        override fun invalidateSessionCache(sessionId: String) {
            invalidated += sessionId
        }

        fun useFlows(vararg responses: Flow<ChatStreamEvent>) {
            coEvery {
                chatService.streamChat(
                    messages = any(),
                    reasoningLevel = any(),
                    mode = any(),
                    utilityPurpose = UtilityPurpose.TRANSLATE,
                )
            } returnsMany responses.toList()
        }

        fun translate(): Job {
            val parent = scope.coroutineContext.job
            val childrenBefore = parent.children.toSet()
            coordinator.translate(source.id, "en", "general")
            return parent.children.single { it !in childrenBefore }
        }

        fun assertNoWrite() {
            coVerify(exactly = 0) { sessionRepository.saveMessageTranslation(any(), any(), any()) }
            coVerify(exactly = 0) { sessionRepository.upsertMessage(any(), any(), any(), any(), any(), any()) }
            assertTrue(invalidated.isEmpty())
        }
    }

    @Test
    fun stoppingBeforeFirstDeltaKeepsTheOriginalTranslationMap() = runBlocking {
        for (previous in listOf(emptyMap(), mapOf("en" to "previous", "ja" to "another language"))) {
            val fixture = Fixture(this, previous)
            val streaming = CompletableDeferred<Unit>()
            val cancelled = CompletableDeferred<Unit>()
            fixture.useFlows(flow {
                try {
                    streaming.complete(Unit)
                    awaitCancellation()
                } finally {
                    cancelled.complete(Unit)
                }
            })
            val job = fixture.translate()
            withTimeout(5_000) { streaming.await() }
            assertEquals(previous, fixture.messages.value.single().translations)
            fixture.coordinator.cancel()
            withTimeout(5_000) { job.join() }

            assertTrue(cancelled.isCompleted)
            assertFalse(fixture.state.value.isTranslating)
            assertEquals(previous, fixture.messages.value.single().translations)
            fixture.assertNoWrite()
        }
    }

    @Test
    fun failureAndEmptyResponsesKeepExistingTextAndLeaveNoPlaceholder() = runBlocking {
        val empty = flowOf(
            ChatStreamEvent.ContentDelta("<thi"),
            ChatStreamEvent.ContentDelta("nk>fixture reasoning</think>"),
            ChatStreamEvent.Done(),
        )
        val failure = flowOf(ChatStreamEvent.StreamInterrupted("fixture failure", null))
        for (response in listOf(empty, failure)) {
            for (previous in listOf(emptyMap(), mapOf("en" to "previous", "ja" to "another language"))) {
                val fixture = Fixture(this, previous)
                fixture.useFlows(response)
                withTimeout(5_000) { fixture.translate().join() }

                assertEquals(previous, fixture.messages.value.single().translations)
                assertFalse(fixture.state.value.isTranslating)
                assertTrue(fixture.state.value.errors.isNotEmpty())
                fixture.assertNoWrite()
            }
        }
    }

    @Test
    fun aSameIdEditRejectsLateDeltasAndCompletion() = runBlocking {
        val fixture = Fixture(this, mapOf("en" to "previous"))
        val streaming = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        fixture.useFlows(flow {
            streaming.complete(Unit)
            release.await()
            emit(ChatStreamEvent.ContentDelta("translation of the old body"))
            emit(ChatStreamEvent.Done())
        })
        val job = fixture.translate()
        try {
            withTimeout(5_000) { streaming.await() }
            val edit = fixture.source.copy(content = "edited", translations = mapOf("en" to "translation of the edit"))
            fixture.messages.value = listOf(edit)
            release.complete(Unit)
            withTimeout(5_000) { job.join() }
            assertEquals(listOf(edit), fixture.messages.value)
            fixture.assertNoWrite()
        } finally {
            release.complete(Unit)
        }
    }

    @Test
    fun rejectingTheSourceRestoresOnlyTheAttemptedLanguage() = runBlocking {
        val fixture = Fixture(this, mapOf("en" to "previous", "ja" to "old"))
        val committing = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        fixture.useFlows(flowOf(ChatStreamEvent.ContentDelta("new"), ChatStreamEvent.Done()))
        coEvery { fixture.sessionRepository.saveMessageTranslation(fixture.record, "en", "new") } coAnswers {
            committing.complete(Unit)
            release.await()
            false
        }
        val job = fixture.translate()
        try {
            withTimeout(5_000) { committing.await() }
            fixture.messages.update { rows ->
                rows.map { it.copy(translations = it.translations + ("ja" to "changed elsewhere")) }
            }
            release.complete(Unit)
            withTimeout(5_000) { job.join() }
            assertEquals(mapOf("en" to "previous", "ja" to "changed elsewhere"), fixture.messages.value.single().translations)
            assertTrue(fixture.invalidated.isEmpty())
            assertTrue(fixture.state.value.errors.isNotEmpty())
            coVerify(exactly = 1) { fixture.sessionRepository.saveMessageTranslation(fixture.record, "en", "new") }
        } finally {
            release.complete(Unit)
        }
    }

    @Test
    fun delayedCancellationOfTheSameLanguageKeepsTheNewAttempt() = runBlocking {
        val fixture = Fixture(this, mapOf("en" to "previous"))
        val cancelling = CompletableDeferred<Unit>()
        val releaseOld = CompletableDeferred<Unit>()
        fixture.useFlows(
            flow {
                try {
                    emit(ChatStreamEvent.ContentDelta("old partial"))
                    awaitCancellation()
                } finally {
                    cancelling.complete(Unit)
                    withContext(NonCancellable) { releaseOld.await() }
                }
            },
            flow {
                emit(ChatStreamEvent.ContentDelta("new partial"))
                awaitCancellation()
            },
        )
        val old = fixture.translate()
        try {
            withTimeout(5_000) { fixture.messages.first { it.single().translations["en"] == "old partial" } }
            fixture.coordinator.cancel()
            withTimeout(5_000) { cancelling.await() }
            assertEquals("old partial", fixture.messages.value.single().translations["en"])

            val newSource = fixture.messages.value.single()
            coEvery { fixture.sessionRepository.resolveTranslationSource("fixture-session", newSource, any()) } returns fixture.record
            val new = fixture.translate()
            withTimeout(5_000) { fixture.messages.first { it.single().translations["en"] == "new partial" } }
            releaseOld.complete(Unit)
            withTimeout(5_000) { old.join() }
            assertTrue(fixture.state.value.isTranslating)
            assertEquals("new partial", fixture.messages.value.single().translations["en"])
            fixture.coordinator.cancel()
            withTimeout(5_000) { new.join() }
            fixture.assertNoWrite()
        } finally {
            fixture.coordinator.cancel()
            releaseOld.complete(Unit)
        }
    }
}
