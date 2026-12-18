package io.zer0.muse.ui.translate

import android.content.Context
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.zer0.ai.ChatService
import io.zer0.ai.core.ChatCompletion
import io.zer0.ai.core.ChatRequestMode
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.ReasoningLevel
import io.zer0.muse.R
import io.zer0.muse.ui.speech.PlaybackState
import io.zer0.muse.ui.speech.PlaybackStatus
import io.zer0.muse.ui.speech.TtsManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [33])
class TranslateRequestIsolationTest {
    @Test
    fun `editing or pasting clears a history result and using it as input reverses known languages`() = withModel { model, _, _ ->
        model.loadHistoryItem(history())
        assertEquals("商务", model.state.value.translationStyle)
        model.updateInput("New source")
        assertEquals("", model.state.value.translatedText)
        model.loadHistoryItem(history())
        model.paste("Pasted source")
        assertEquals("", model.state.value.translatedText)

        model.loadHistoryItem(history())
        model.swapResultToInput()
        assertEquals("译文", model.state.value.inputText)
        assertEquals("中文", model.state.value.sourceLanguage)
        assertEquals("English", model.state.value.targetLanguage)
        assertEquals("", model.state.value.translatedText)
    }

    @Test
    fun `cancelling a streaming request clears its preview and preserves source`() = withModel { model, chat, dao ->
        coEvery {
            chat.completeText(any(), reasoningLevel = ReasoningLevel.OFF, mode = ChatRequestMode.UTILITY, utilityPurpose = io.zer0.ai.core.UtilityPurpose.TRANSLATE)
        } throws UnsupportedOperationException()
        coEvery {
            chat.streamChat(any(), reasoningLevel = ReasoningLevel.OFF, mode = ChatRequestMode.UTILITY, utilityPurpose = io.zer0.ai.core.UtilityPurpose.TRANSLATE, utilityTrigger = io.zer0.ai.core.UtilityTrigger.STREAM_FALLBACK)
        } returns flow {
            emit(ChatStreamEvent.ContentDelta("Partial text"))
            awaitCancellation()
        }

        model.updateInput("Keep original")
        model.translate()
        runCurrent()
        assertEquals("Partial text", model.state.value.translatedText)
        model.cancelTranslation()
        model.swapResultToInput()
        runCurrent()
        assertEquals("Keep original", model.state.value.inputText)
        assertEquals("", model.state.value.translatedText)
        assertFalse(model.state.value.translating)
        coVerify(exactly = 0) { dao.insert(any()) }
    }

    @Test
    fun `translation and speech stop independently and the same playback follows source changes`() {
        val tts = mockk<TtsManager>()
        val playback = MutableStateFlow(PlaybackState())
        every { tts.playbackState } returns playback
        every { tts.speak(any(), any(), true) } answers {
            playback.value = PlaybackState(status = PlaybackStatus.Preparing, utteranceId = secondArg())
            true
        }
        every { tts.stopUtterance(any()) } answers { playback.value = PlaybackState() }
        withModel(tts) { model, chat, _ ->
            coEvery {
                chat.completeText(any(), reasoningLevel = ReasoningLevel.OFF, mode = ChatRequestMode.UTILITY, utilityPurpose = io.zer0.ai.core.UtilityPurpose.TRANSLATE)
            } coAnswers { awaitCancellation() }
            model.loadHistoryItem(history())
            assertTrue(model.speakSource())
            assertEquals(TranslationSpeechSource.SOURCE, model.activeSpeech.first())
            playback.value = playback.value.copy(status = PlaybackStatus.Ended)
            assertNull(model.activeSpeech.first())

            assertTrue(model.speakSource())
            assertTrue(model.speakTranslated())
            assertEquals(TranslationSpeechSource.RESULT, model.activeSpeech.first())
            model.stopSpeaking(TranslationSpeechSource.SOURCE)
            assertEquals(TranslationSpeechSource.RESULT, model.activeSpeech.first())
            model.stopSpeaking(TranslationSpeechSource.RESULT)
            assertNull(model.activeSpeech.first())

            model.translate()
            runCurrent()
            assertTrue(model.state.value.translating)
            assertNull(model.activeSpeech.first())
            assertTrue(model.speakSource())
            model.stopSpeaking(TranslationSpeechSource.SOURCE)
            assertTrue(model.state.value.translating)
            assertNull(model.activeSpeech.first())
            assertTrue(model.speakSource())
            model.cancelTranslation()
            assertFalse(model.state.value.translating)
            assertEquals(TranslationSpeechSource.SOURCE, model.activeSpeech.first())
            playback.value = playback.value.copy(status = PlaybackStatus.Failed)
            assertNull(model.activeSpeech.first())

            every { tts.speak(any(), any(), true) } returns false
            assertFalse(model.speakSource())
            assertNull(model.activeSpeech.first())
            playback.value = PlaybackState(status = PlaybackStatus.Playing, utteranceId = "other-screen")
            model.stopSpeaking()
            assertEquals("other-screen", playback.value.utteranceId)
            every { tts.speak(any(), any(), true) } answers {
                playback.value = PlaybackState(status = PlaybackStatus.Preparing, utteranceId = secondArg())
                true
            }
            assertTrue(model.speakSource())
            model.stopSpeaking()
            assertNull(model.activeSpeech.first())
            verify(exactly = 3) { tts.stopUtterance(any()) }
        }
    }

    @Test
    fun `batch streaming and mismatched batch errors leave single translation intact`() = withModel { model, chat, dao ->
        coEvery {
            chat.completeText(any(), reasoningLevel = ReasoningLevel.OFF, mode = ChatRequestMode.UTILITY, utilityPurpose = io.zer0.ai.core.UtilityPurpose.TRANSLATE)
        } throws UnsupportedOperationException()
        coEvery {
            chat.streamChat(any(), reasoningLevel = ReasoningLevel.OFF, mode = ChatRequestMode.UTILITY, utilityPurpose = io.zer0.ai.core.UtilityPurpose.TRANSLATE, utilityTrigger = io.zer0.ai.core.UtilityTrigger.STREAM_FALLBACK)
        } returnsMany listOf(
            flowOf(ChatStreamEvent.ContentDelta("[\"One\",\"Two\"]"), ChatStreamEvent.Done("stop")),
            flowOf(ChatStreamEvent.ContentDelta("[\"Incomplete\"]"), ChatStreamEvent.Done("stop")),
        )
        model.loadHistoryItem(history())
        model.translateBatch(listOf("一", "二"), "English")
        runCurrent()
        assertEquals(listOf("One", "Two"), model.state.value.batchResults.map { it.translated })
        assertEquals("译文", model.state.value.translatedText)
        model.translateBatch(listOf("一", "二"), "English")
        runCurrent()
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals(context.getString(R.string.translation_batch_invalid_result), model.state.value.batchErrorMessage)
        assertNull(model.state.value.errorMessage)
        assertEquals("译文", model.state.value.translatedText)
        coVerify(exactly = 1) { dao.insertAll(match { it.map(TranslateHistoryEntity::sourceText) == listOf("一", "二") }) }
    }

    @Test
    fun `updating a term bypasses cached translation and write failure retains the new result`() = withModel { model, chat, dao ->
        coEvery {
            chat.completeText(any(), reasoningLevel = ReasoningLevel.OFF, mode = ChatRequestMode.UTILITY, utilityPurpose = io.zer0.ai.core.UtilityPurpose.TRANSLATE)
        } returnsMany listOf(
            ChatCompletion("Initial translation"), ChatCompletion("New translation"),
        )
        coEvery { dao.insert(match { it.translatedText == "New translation" }) } throws IllegalStateException("test write failure")
        model.updateInput("Muse")
        model.translate()
        runCurrent()
        model.translate()
        runCurrent()
        assertEquals("Initial translation", model.state.value.translatedText)
        model.addGlossaryEntry("Muse", "新译法")
        model.translate()
        runCurrent()
        assertEquals("New translation", model.state.value.translatedText)
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals(context.getString(R.string.translation_history_save_failed), model.state.value.errorMessage)
        coVerify(exactly = 2) {
            chat.completeText(
                any(),
                reasoningLevel = ReasoningLevel.OFF,
                mode = ChatRequestMode.UTILITY,
                utilityPurpose = io.zer0.ai.core.UtilityPurpose.TRANSLATE,
            )
        }
    }

    @Test
    fun `legacy batch objects must match the accompanying source`() {
        val input = listOf("one", "two")
        val valid = """[{"original":"one","translated":"一"},{"original":"two","translated":"二"}]"""
        val swapped = """[{"original":"two","translated":"二"},{"original":"one","translated":"一"}]"""
        assertEquals(listOf("一", "二"), TranslateViewModel.parseBatchResponse(valid, input).map { it.translated })
        assertEquals(emptyList<TranslateViewModel.BatchResult>(), TranslateViewModel.parseBatchResponse(swapped, input))
    }

    private fun history() = TranslateViewModel.TranslateHistoryItem("old", "Original", "译文", "English", "中文", "商务")

    private fun withModel(
        tts: TtsManager = mockk(relaxed = true),
        test: suspend TestScope.(TranslateViewModel, ChatService, TranslateHistoryDao) -> Unit,
    ) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val dao = mockk<TranslateHistoryDao>(relaxUnitFun = true)
        val chat = mockk<ChatService>()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val glossary = GlossaryStore(context).apply { clear() }
        every { dao.observeRecent(any()) } returns flowOf(emptyList())
        every { dao.observeFavorites() } returns flowOf(emptyList())
        val model = TranslateViewModel(chat, tts, context, dao, glossary)
        try {
            test(model, chat, dao)
        } finally {
            model.viewModelScope.cancel()
            glossary.clear()
            Dispatchers.resetMain()
        }
    }
}
