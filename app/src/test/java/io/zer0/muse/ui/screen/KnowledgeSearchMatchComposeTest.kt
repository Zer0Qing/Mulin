package io.zer0.muse.ui.screen

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.R
import io.zer0.muse.data.knowledge.KnowledgeDocDao
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.ui.theme.MuseTheme
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "zh-rCN-w390dp-h720dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KnowledgeSearchMatchComposeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val existing = KnowledgeDocEntity(id = "document", title = "Trail notes", content = "A forest path")
    private val document = MutableStateFlow<KnowledgeDocEntity?>(existing)
    private val failOnce = AtomicBoolean()
    private val dao = mockk<KnowledgeDocDao> {
        every { observeLibraryDocument("document") } returns flow {
            if (failOnce.getAndSet(false)) throw IOException("read fixture")
            emitAll(document)
        }
        every { observeKnowledgeBodyIndex("document") } returns flowOf(emptyList())
        every { observeKnowledgeBodyLibraryName("document") } returns flowOf("Field notes")
    }
    private var backCount = 0
    private var documentOpened = false
    private var openedPassage: KnowledgeSearchPassage? = null

    @Test
    fun existingDocumentWithoutATermAndMissingDocumentUseTheSameNeutralResult() {
        showPage()
        val missing = label(R.string.search_knowledge_match_missing)
        assertEquals("找不到这条匹配", missing)
        await(missing)
        compose.onNodeWithText(label(R.string.common_load_failed)).assertDoesNotExist()
        click(R.string.action_back)
        compose.runOnIdle { assertEquals(1, backCount) }

        compose.runOnIdle { document.value = existing.copy(content = "A forest path with a marker") }
        await(label(R.string.ui106_reader_view_passage))
        compose.runOnIdle { document.value = null }
        await(missing)
        compose.onNodeWithText(label(R.string.search_knowledge_open_document)).assertDoesNotExist()
        compose.onNodeWithContentDescription(label(R.string.action_back)).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(2, backCount) }
    }

    @Test
    fun readFailureRetriesAndRestoresDocumentAndPassageActions() {
        document.value = existing.copy(content = "A forest path with a marker")
        failOnce.set(true)
        showPage()
        await(label(R.string.common_load_failed))
        compose.onNodeWithText(label(R.string.search_knowledge_match_missing)).assertDoesNotExist()
        click(R.string.common_retry)
        await(label(R.string.ui106_reader_view_passage))
        click(R.string.search_knowledge_open_document)
        click(R.string.ui106_reader_view_passage)
        compose.runOnIdle {
            assertTrue(documentOpened)
            assertNotNull(openedPassage)
            assertEquals("text:22", openedPassage?.locator)
            assertEquals(21, openedPassage?.bodyOffset)
            assertFalse(openedPassage?.jumpKey.isNullOrBlank())
        }
    }

    private fun showPage() {
        compose.setContent {
            MuseTheme {
                KnowledgeSearchMatchScreen(
                    documentId = "document",
                    query = "marker",
                    onBack = { backCount++ },
                    onOpenDocument = { documentOpened = true },
                    documents = dao,
                    onOpenPassage = { openedPassage = it },
                )
            }
        }
    }

    private fun label(res: Int) = compose.activity.getString(res)
    private fun click(res: Int) = compose.onNode(hasText(label(res)) and hasClickAction()).performClick()
    private fun await(text: String) = compose.waitUntil(5_000) {
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    }
}
