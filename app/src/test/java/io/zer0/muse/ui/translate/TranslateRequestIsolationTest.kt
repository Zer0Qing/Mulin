package io.zer0.muse.ui.translate

import android.content.Context
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.zer0.ai.ChatService
import io.zer0.ai.core.ChatCompletion
import io.zer0.ai.core.ChatRequestMode
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.ReasoningLevel
import io.zer0.muse.R
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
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
        coEvery { chat.completeText(any(), reasoningLevel = ReasoningLevel.OFF, mode = ChatRequestMode.UTILITY, utilityPurpose = io.zer0.ai.core.UtilityPurpose.TRANSLATE) } throws UnsupportedOperationException()
        coEvery { chat.streamChat(any(), reasoningLevel = ReasoningLevel.OFF, mode = ChatRequestMode.UTILITY, utilityPurpose = io.zer0.ai.core.UtilityPurpose.TRANSLATE, utilityTrigger = io.zer0.ai.core.UtilityTrigger.STREAM_FALLBACK) } returns flow {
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
    fun `batch streaming and mismatched batch errors leave single translation intact`() = withModel { model, chat, dao ->
        coEvery { chat.completeText(any(), reasoningLevel = ReasoningLevel.OFF, mode = ChatRequestMode.UTILITY, utilityPurpose = io.zer0.ai.core.UtilityPurpose.TRANSLATE) } throws UnsupportedOperationException()
        coEvery { chat.streamChat(any(), reasoningLevel = ReasoningLevel.OFF, mode = ChatRequestMode.UTILITY, utilityPurpose = io.zer0.ai.core.UtilityPurpose.TRANSLATE, utilityTrigger = io.zer0.ai.core.UtilityTrigger.STREAM_FALLBACK) } returnsMany listOf(
            flowOf(ChatStreamEvent.ContentDelta("[\"One\",\"Two\"]")),
            flowOf(ChatStreamEvent.ContentDelta("[\"Incomplete\"]")),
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
        coEvery { chat.completeText(any(), reasoningLevel = ReasoningLevel.OFF, mode = ChatRequestMode.UTILITY, utilityPurpose = io.zer0.ai.core.UtilityPurpose.TRANSLATE) } returnsMany listOf(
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
        coVerify(exactly = 2) { chat.completeText(any(), reasoningLevel = ReasoningLevel.OFF, mode = ChatRequestMode.UTILITY, utilityPurpose = io.zer0.ai.core.UtilityPurpose.TRANSLATE) }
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

    private fun withModel(test: suspend TestScope.(TranslateViewModel, ChatService, TranslateHistoryDao) -> Unit) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val dao = mockk<TranslateHistoryDao>(relaxUnitFun = true)
        val chat = mockk<ChatService>()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val glossary = GlossaryStore(context).apply { clear() }
        every { dao.observeRecent(any()) } returns flowOf(emptyList())
        every { dao.observeFavorites() } returns flowOf(emptyList())
        val model = TranslateViewModel(chat, mockk(relaxed = true), context, dao, glossary)
        try {
            test(model, chat, dao)
        } finally {
            model.viewModelScope.cancel()
            glossary.clear()
            Dispatchers.resetMain()
        }
    }
}
