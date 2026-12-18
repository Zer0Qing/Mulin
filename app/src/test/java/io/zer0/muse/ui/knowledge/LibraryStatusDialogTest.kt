package io.zer0.muse.ui.knowledge

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import io.zer0.muse.R
import io.zer0.muse.data.knowledge.KnowledgeBaseEntity
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "zh-rCN-w320dp-h720dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LibraryStatusDialogTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var previousFontScale = 1f

    @Before
    fun setLargeFontScale() {
        previousFontScale = RuntimeEnvironment.getFontScale()
        RuntimeEnvironment.setFontScale(1.6f)
    }

    @After
    fun restoreFontScale() {
        RuntimeEnvironment.setFontScale(previousFontScale)
    }

    @Test
    fun overviewShowsOnlyNonzeroProblemsAndPanelKeepsAllCounts() {
        val healthy = LibraryStatusCounts(1234, 5678, 0, 0, 0)
        val attention = healthy.copy(unrecognized = 1975, importsNeedingRecognition = 2468, failedImports = 9012)
        var counts by mutableStateOf(healthy)
        compose.setContent {
            MuseTheme {
                var showStatus by remember { mutableStateOf(false) }
                if (showStatus) {
                    LibraryStatusDialog(
                        documents = emptyList(),
                        libraries = emptyMap(),
                        counts = counts,
                        onOpenDocument = {},
                        onOpenImports = {},
                        onDismiss = { showStatus = false },
                    )
                } else {
                    LibraryStatusOverview(counts) { showStatus = true }
                }
            }
        }

        val labels = listOf(
            R.string.library_status_libraries_count to 0,
            R.string.library_status_searchable_documents_count to attention.searchable,
            R.string.library_status_readable_documents_count to attention.readable,
            R.string.library_status_unrecognized_documents_count to attention.unrecognized,
            R.string.library_status_import_sources_need_recognition_count to attention.importsNeedingRecognition,
            R.string.library_status_failed_import_sources_count to attention.failedImports,
        ).map { (res, number) -> compose.activity.getString(res, number) }
        val title = compose.activity.getString(R.string.ui107_library_document_status)
        val row = compose.onNode(hasText(title) and hasClickAction())
        row.assertIsDisplayed().assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        labels.take(3).forEach { compose.onNodeWithText(it, substring = true).assertDoesNotExist() }
        listOf(
            R.string.library_status_unrecognized_documents_count,
            R.string.library_status_import_sources_need_recognition_count,
            R.string.library_status_failed_import_sources_count,
        ).forEach { res -> compose.onNodeWithText(compose.activity.getString(res, 0), substring = true).assertDoesNotExist() }

        compose.runOnIdle { counts = attention }
        val summary = compose.onNodeWithText(labels[3], substring = true, useUnmergedTree = true).assertIsDisplayed()
        val summaryLayout = mutableListOf<TextLayoutResult>()
        summary.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { read ->
            assertTrue(read(summaryLayout))
        }
        val layout = summaryLayout.single()
        val bounds = summary.fetchSemanticsNode().boundsInRoot
        val expectedSummary = labels.drop(3).joinToString("\n")
        assertEquals(1.6f, layout.layoutInput.density.fontScale, 0.01f)
        assertEquals(expectedSummary, layout.layoutInput.text.text)
        assertTrue(layout.lineCount >= 3)
        assertEquals(expectedSummary.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))
        // The semantics paragraph uses the available column width, while the Text node wraps its ink.
        // Compare each rendered line with the visible node bounds to detect clipping.
        for (line in 0 until layout.lineCount) {
            assertFalse(layout.isLineEllipsized(line))
            assertTrue(layout.getLineLeft(line) >= 0f && layout.getLineRight(line) <= bounds.width)
            assertTrue(layout.getLineTop(line) >= 0f && layout.getLineBottom(line) <= bounds.height)
        }
        labels.drop(3).forEach { compose.onNodeWithText(it, substring = true).assertIsDisplayed() }
        labels.take(3).forEach { compose.onNodeWithText(it, substring = true).assertDoesNotExist() }
        row.performClick()
        val list = compose.onNodeWithTag("library_status_list")
        labels.forEach { label ->
            list.performScrollToNode(hasText(label))
            compose.onNodeWithText(label).assertIsDisplayed()
        }
    }

    @Test
    fun statusStaysWholeAndDocumentAndImportRowsKeepTheirActions() {
        val library = KnowledgeBaseEntity(id = "library", name = "用于窄屏和大字测试的很长很长的资料库名称")
        val document = KnowledgeDocEntity(
            id = "document",
            title = "需要在窄屏上自然换行的示例文件标题.md",
            content = "测试正文",
            chunkCount = 1,
            kbId = library.id,
        )
        var openedDocument: KnowledgeDocEntity? = null
        var openedImports = false
        compose.setContent {
            MuseTheme {
                LibraryStatusDialog(
                    documents = listOf(document),
                    libraries = mapOf(library.id to library),
                    counts = libraryStatusCounts(listOf(document), emptyList(), setOf(library.id)),
                    onOpenDocument = { openedDocument = it },
                    onOpenImports = { openedImports = true },
                    onDismiss = {},
                )
            }
        }

        val imports = compose.activity.getString(R.string.knowledge_import_tasks)
        compose.onNode(hasText(imports) and hasClickAction()).performClick()
        compose.onNodeWithTag("library_status_list").performScrollToNode(hasText(document.title))

        val status = compose.activity.getString(R.string.knowledge_import_status_available)
        val statusNode = compose.onNodeWithText(status, useUnmergedTree = true).assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        statusNode.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { read ->
            assertTrue(read(layouts))
        }
        val layout = layouts.single()
        assertEquals(1.6f, layout.layoutInput.density.fontScale, 0.01f)
        assertEquals(1, layout.lineCount)
        assertFalse(layout.isLineEllipsized(0))
        assertEquals(status.length, layout.getLineEnd(0, visibleEnd = true))
        // Plain Text semantics reconstructs the paragraph at the parent's max width.
        // The line bounds describe the content inside the measured label.
        assertTrue(layout.getLineLeft(0) >= 0f)
        assertTrue(layout.getLineRight(0) <= layout.size.width)
        assertTrue(layout.getLineTop(0) >= 0f)
        assertTrue(layout.getLineBottom(0) <= layout.size.height)
        val libraryBounds = compose.onNodeWithText(library.name, useUnmergedTree = true)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(libraryBounds.bottom <= statusNode.fetchSemanticsNode().boundsInRoot.top)

        compose.onNode(hasText(document.title) and hasClickAction()).performClick()
        compose.runOnIdle {
            assertEquals(document, openedDocument)
            assertTrue(openedImports)
        }
    }
}
