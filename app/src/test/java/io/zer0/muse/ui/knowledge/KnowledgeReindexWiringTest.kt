package io.zer0.muse.ui.knowledge

import io.zer0.muse.data.knowledge.KnowledgeBaseEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class KnowledgeReindexWiringTest {
    @Test
    fun rootSortUsesLibraryMetadataAndVisibleCount() {
        val a = KnowledgeBaseEntity("a", "Apple", updatedAt = 1, createdAt = 2, docCount = 3)
        val b = KnowledgeBaseEntity("b", "Banana", updatedAt = 3, createdAt = 1, docCount = 1)
        val c = KnowledgeBaseEntity("c", "Cherry", updatedAt = 2, createdAt = 3, docCount = 2)
        val rows = listOf(b, a, c)
        assertEquals(listOf(a, b, c), sortLibraries(rows, KnowledgeSortMode.TITLE))
        assertEquals(listOf(b, c, a), sortLibraries(rows, KnowledgeSortMode.UPDATED))
        assertEquals(listOf(c, a, b), sortLibraries(rows, KnowledgeSortMode.CREATED))
        assertEquals(listOf(a, c, b), sortLibraries(rows, KnowledgeSortMode.SIZE))
    }

    @Test
    fun abandonedPickerCannotAcquirePersistentAccessAndReplacementRechecksSavedTarget() {
        val source = File("src/main/java/io/zer0/muse/ui/knowledge/KnowledgeScreen.kt").readText()
        val picker = source.substringAfter("val importLauncher =").substringBefore("val replaceSource =")
        assertTrue(picker.contains("pendingImportUris = ArrayList(uris)"))
        assertFalse(picker.contains("persistKnowledgeUriReadPermission"))
        assertTrue(picker.contains("replacementId by rememberSaveable"))
        assertTrue(picker.contains("replacementVersion by rememberSaveable"))
        val replacement = source.substringAfter("val replaceSource =").substringBefore("fun launchImportPicker")
        val check = replacement.indexOf("target.updatedAt != version")
        assertTrue(check >= 0 && check < replacement.indexOf("persistKnowledgeUriReadPermission"))
        assertTrue(check < replacement.indexOf("imports.enqueue"))
    }

    @Test
    fun settingsAndSearchAndStudyReaderRoutesCarryTheirContext() {
        val navigation = File("src/main/java/io/zer0/muse/ui/navigation")
        val settings = navigation.resolve("SettingsNavGraph.kt").readText().substringAfter("composable<KnowledgeBaseManageRoute>")
            .substringBefore("composable<SettingsVisionRoute>")
        assertTrue(
            settings.contains("KnowledgeCoverPickerRoute(target.documentId, target.libraryId, target.previousFileName, target.generation)"),
        )
        val tools = navigation.resolve("ToolsNavGraph.kt").readText()
        assertTrue(tools.contains("KnowledgeDocumentRoute(route.documentId, query = route.query)"))
        val reader = tools.substringAfter("composable<KnowledgeDocumentRoute>", missingDelimiterValue = "")
            .substringBefore("composable<KnowledgeSearchMatchRoute>")
        assertTrue(reader.contains("val route = entry.toRoute<KnowledgeDocumentRoute>()"))
        assertTrue(reader.contains("initialDocumentId = route.documentId"))
        assertTrue(reader.contains("initialSearchQuery = route.query"))
        assertTrue(reader.contains("initialSearchPassageKey = route.searchPassageKey"))
        assertTrue(reader.contains("initialStudyTopicId = route.topicId"))
    }

    @Test
    fun `single document reindex does not pass the preview directly to indexDocument`() {
        val source = File("src/main/java/io/zer0/muse/ui/knowledge/KnowledgeScreen.kt").readText()

        assertFalse(
            "长文档的 doc.content 可能只是预览，单文档重索引必须走原始内容恢复链路",
            source.contains("ragService.indexDocument(doc.id, doc.content"),
        )
    }

    @Test
    fun `knowledge importers use persistable document access`() {
        // v2.4.6: 知识库管理页已与 KnowledgeScreen 合并为同一页,只查合并后的单页。
        val screen = File("src/main/java/io/zer0/muse/ui/knowledge/KnowledgeScreen.kt").readText()

        assertFalse(screen.contains("ActivityResultContracts.GetContent()"))
        assertTrue(screen.contains("persistKnowledgeUriReadPermission(context, uri)"))
    }
}
