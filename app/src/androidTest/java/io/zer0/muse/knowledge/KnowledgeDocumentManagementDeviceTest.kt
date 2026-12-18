package io.zer0.muse.knowledge

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.core.app.ActivityOptionsCompat
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.RagCitation
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.cover.CoverLibraryRepository
import io.zer0.muse.data.knowledge.IndexGenerationState
import io.zer0.muse.data.knowledge.KnowledgeActiveGenerationEntity
import io.zer0.muse.data.knowledge.KnowledgeBaseEntity
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.data.knowledge.KnowledgeFolderEntity
import io.zer0.muse.data.knowledge.KnowledgeGenChunkEntity
import io.zer0.muse.data.knowledge.KnowledgeGenerationEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.knowledge.integration.EvidenceSourceResolver
import io.zer0.muse.knowledge.retrieval.allowsAssistantLookup
import io.zer0.muse.knowledge.storage.KnowledgeCoverTarget
import io.zer0.muse.knowledge.storage.KnowledgeDocumentCover
import io.zer0.muse.knowledge.storage.KnowledgeDocumentMetadataEditor
import io.zer0.muse.knowledge.storage.KnowledgeDocumentMetadataEditor.Outcome
import io.zer0.muse.rag.KnowledgeFolderBrowser
import io.zer0.muse.rag.RagService
import io.zer0.muse.rag.SessionAttachment
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.chat.CitationPreview
import io.zer0.muse.ui.chat.RagCitationSourceDialog
import io.zer0.muse.ui.common.animation.MuseFluidSharedHost
import io.zer0.muse.ui.knowledge.KnowledgeCoverPickerScreen
import io.zer0.muse.ui.knowledge.KnowledgeScreen
import io.zer0.muse.ui.knowledge.OriginalFileResult
import io.zer0.muse.ui.knowledge.openKnowledgeOriginal
import io.zer0.muse.ui.navigation.KnowledgeSearchMatchRoute
import io.zer0.muse.ui.navigation.SearchRoute
import io.zer0.muse.ui.screen.KnowledgeSearchMatchScreen
import io.zer0.muse.ui.screen.SearchScreen
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class KnowledgeDocumentManagementDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val database get() = GlobalContext.get().get<MuseDb>()
    private val docs get() = database.knowledgeDocDao()
    private val folders get() = database.knowledgeFolderDao()

    @Before
    @Suppress("DEPRECATION")
    fun setWindowInsets() {
        compose.runOnUiThread {
            compose.activity.enableEdgeToEdge()
            compose.activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
    }

    @Test
    fun browsingAndSearchingExcludeBothAttachmentMarkersAndInternalDocuments() = withLibrary { library ->
        runBlocking {
            val term = "50%_done-${library.id}"
            val visible = document(library.id, term)
            val internal = document(library.id, term).copy(isInternal = true)
            val typed = document(library.id, term).copy(fileType = SessionAttachment.FILE_TYPE)
            val prefixed = document(library.id, term).copy(id = SessionAttachment.DOC_ID_PREFIX + library.id)
            val wildcardOnly = document(library.id, "50xy_done-${library.id}")
            listOf(visible, internal, typed, prefixed, wildcardOnly).forEach { docs.upsert(it) }

            val showing = docs.observeLibraryDocuments().first().filter { it.kbId == library.id }
            assertEquals(setOf(visible.id, wildcardOnly.id), showing.map { it.id }.toSet())
            assertEquals(
                listOf(visible.id),
                docs.observeLibraryDocuments(term.replace("%", "\\%").replace("_", "\\_")).first().map { it.id },
            )
            assertEquals(2, database.knowledgeBaseDao().observeAll().first().single { it.id == library.id }.docCount)
            for (privateDoc in listOf(internal, typed, prefixed)) {
                assertNull(docs.observeLibraryDocument(privateDoc.id).first())
                assertEquals(Outcome.UNAVAILABLE, editor().rename(privateDoc, "Quarantined", ProcessWriteGate.generation))
            }
        }
    }

    @Test
    fun staleMetadataEditsPreserveContentAndNeverRecreateDeletedDocuments() = withLibrary { library ->
        runBlocking {
            val original = document(library.id, "Original")
            docs.upsert(original)
            val editor = editor()
            val generation = ProcessWriteGate.generation
            val changed = original.copy(content = "Latest revision", chunkCount = 5, metadataJson = """{"coverage":"complete"}""")
            docs.upsert(changed)

            assertEquals(Outcome.SAVED, editor.rename(original, "Renamed", generation))
            assertEquals(Outcome.SAVED, editor.move(original, "Project/Notes", generation))
            val saved = requireNotNull(docs.getById(original.id))
            assertEquals("Renamed", saved.title)
            assertEquals("Project/Notes", KnowledgeFolderBrowser.folderPath(saved))
            assertEquals(changed.content, saved.content)
            assertEquals(changed.chunkCount, saved.chunkCount)
            assertTrue(saved.metadataJson.contains("coverage"))
            assertEquals(Outcome.CHANGED, editor.rename(original, "Stale", generation))
            assertEquals(Outcome.CHANGED, editor.move(original, "Different", generation))

            assertTrue(ProcessWriteGate.begin())
            try {
                assertEquals(Outcome.RESTORING, editor.rename(saved, "During restore", generation))
            } finally {
                ProcessWriteGate.end()
            }
            assertEquals(Outcome.CHANGED, editor.rename(saved, "After restore", generation))
            docs.delete(original.id)
            assertEquals(Outcome.UNAVAILABLE, editor.move(saved, "Elsewhere", ProcessWriteGate.generation))
            assertNull(docs.getById(original.id))
        }
    }

    @Test
    fun emptyFolderCanCreateAChildFromTheNormalBrowser() = withLibrary { library ->
        runBlocking { folders.upsert(KnowledgeFolderEntity("empty-${library.id}", library.id, "Empty parent", "Empty parent")) }
        compose.setContent { MuseTheme { KnowledgeScreen(onBack = {}) } }
        textOnPage(library.name).performClick()
        textOnPage("Empty parent").performClick()
        textOnPage(label(R.string.knowledge_folder_new)).performClick()
        compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("Child folder")
        textInDialog(label(R.string.common_save)).performClick()

        textOnPage("Child folder").assertIsDisplayed()
        assertEquals("Child folder", runBlocking { folders.getByPath(library.id, "Empty parent/Child folder") }?.name)
    }

    @Test
    fun studyTopicsRequestsAnExplicitLibraryFromOverviewAndUsesTheOpenLibrary() = withLibrary { first ->
        withLibrary { second ->
            val opened = AtomicReference<String>()
            compose.setContent {
                MuseTheme { KnowledgeScreen(onBack = {}, onOpenStudyTopics = { opened.set(it) }) }
            }
            textOnPage(second.name).assertIsDisplayed()
            val study = compose.onNodeWithContentDescription(label(R.string.study_topics_title))
            study.performClick()
            textInDialog(label(R.string.knowledge_choose_study_library)).assertIsDisplayed()
            assertNull(opened.get())
            textInDialog(second.name).performClick()
            compose.waitUntil(12_000) { opened.get() == second.id }

            textOnPage(first.name).performClick()
            study.performClick()
            compose.waitUntil(12_000) { opened.get() == first.id }
            compose.onNode(hasText(label(R.string.knowledge_choose_study_library))).assertDoesNotExist()
        }
    }

    @Test
    fun canceledLibraryImportCannotSetTheDestinationOfTheNextOverviewImport() = withLibrary { library ->
        val picker = ImportPickerRecorder()
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                MuseTheme { KnowledgeScreen(onBack = {}) }
            }
        }
        textOnPage(library.name).assertIsDisplayed()
        textOnPage(library.name).performClick()
        textOnPage(label(R.string.ui110_library_add_material)).performClick()
        compose.waitUntil(12_000) { picker.requestCode.get() != 0 }
        compose.runOnIdle { picker.deliver(emptyList()) }
        compose.onNodeWithContentDescription(label(R.string.action_back)).performClick()

        compose.onNodeWithContentDescription(label(R.string.knowledge_import)).performClick()
        compose.waitUntil(12_000) { picker.requestCode.get() != 0 }
        compose.runOnIdle { picker.deliver(listOf(Uri.parse("content://muse.fixture/pending.txt"))) }
        textInDialog(label(R.string.knowledge_import_target_title)).assertIsDisplayed()
        textInDialog(library.name).assertIsDisplayed()
        textInDialog(label(R.string.common_cancel)).performClick()
    }

    @Test
    fun folderConflictKeepsTheNameAndDeletionReturnsDocumentsToLibraryTop() = withLibrary { library ->
        val original = "Draft_%"
        val sibling = "Draft_A"
        val doc = KnowledgeFolderBrowser.withFolderPath(document(library.id, "Inside folder"), "$original/Subfolder")
        runBlocking {
            folders.upsert(KnowledgeFolderEntity("source-${library.id}", library.id, original, original))
            folders.upsert(KnowledgeFolderEntity("sibling-${library.id}", library.id, sibling, sibling))
            docs.upsert(doc)
        }
        compose.setContent { MuseTheme { KnowledgeScreen(onBack = {}) } }
        textOnPage(library.name).performClick()
        textOnPage(original).assertIsDisplayed()
        actionInRow(original, R.string.knowledge_folder_rename).performClick()
        val field = compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
        field.performTextReplacement("../Outside")
        textInDialog(label(R.string.knowledge_folder_invalid_name)).assertIsDisplayed()
        textInDialog(label(R.string.common_save)).assertIsNotEnabled()
        field.performTextReplacement(sibling)
        textInDialog(label(R.string.common_save)).performClick()
        textInDialog(context.getString(R.string.knowledge_folder_name_duplicate, sibling)).assertIsDisplayed()
        compose.onNode(hasText(sibling) and hasSetTextAction()).assertIsDisplayed()

        field.performTextReplacement("Reviewed")
        textInDialog(label(R.string.common_save)).performClick()
        textOnPage("Reviewed").assertIsDisplayed()
        assertEquals("Reviewed/Subfolder", runBlocking { docs.getById(doc.id)?.let(KnowledgeFolderBrowser::folderPath) })

        actionInRow("Reviewed", R.string.knowledge_folder_delete).performClick()
        textInDialog(context.getString(R.string.knowledge_folder_delete_confirm, "Reviewed")).assertIsDisplayed()
        textInDialog(label(R.string.common_delete)).performClick()
        textOnPage(doc.title).assertIsDisplayed()
        textOnPage(sibling).assertIsDisplayed()
        assertEquals("", runBlocking { docs.getById(doc.id)?.let(KnowledgeFolderBrowser::folderPath) })
    }

    @Test
    fun newLibraryKeepsItsDraftDuringRestoreAndSavesOnceWhenRetried() {
        val name = "New documents ${UUID.randomUUID()}"
        val description = "Keep this description"
        val restoration = StateRestorationTester(compose)
        val kbDao = database.knowledgeBaseDao()
        restoration.setContent { MuseTheme { KnowledgeScreen(onBack = {}) } }
        assertTrue(ProcessWriteGate.begin())
        try {
            textOnPage(label(R.string.kb_manage_create)).performClick()
            textInDialog(label(R.string.common_save)).assertIsNotEnabled()
            libraryField(0).performTextReplacement(name)
            libraryField(1).performTextReplacement(description)
            restoration.emulateSavedInstanceStateRestore()
            textInDialog(label(R.string.common_save)).performClick()
            textInDialog(label(R.string.knowledge_document_restore_busy)).assertIsDisplayed()
            assertEquals(0, runBlocking { kbDao.getAll().count { it.name == name } })
            compose.onNode(hasText(name) and hasSetTextAction(), useUnmergedTree = true).assertIsDisplayed()
        } finally {
            ProcessWriteGate.end()
        }
        try {
            textInDialog(label(R.string.common_save)).performClick()
            textOnPage(name).assertIsDisplayed()
            val saved = runBlocking { kbDao.getAll().filter { it.name == name }.single() }
            assertEquals(description, saved.description)
        } finally {
            runBlocking { kbDao.getAll().filter { it.name == name }.forEach { kbDao.delete(it.id) } }
        }
    }

    @Test
    fun editingLibraryChecksCurrentNameAndDoesNotRecreateADeletedLibrary() = withLibrary { library ->
        val kbDao = database.knowledgeBaseDao()
        compose.setContent { MuseTheme { KnowledgeScreen(onBack = {}) } }
        libraryMenu(library.name).performClick()
        textOnPage(label(R.string.kb_manage_edit)).performClick()
        libraryField(0).performTextReplacement("New name")
        runBlocking { kbDao.upsert(library.copy(name = "Updated elsewhere", topKOverride = 17)) }
        textInDialog(label(R.string.common_save)).performClick()
        textInDialog(label(R.string.kb_manage_changed)).assertIsDisplayed()
        textInDialog(label(R.string.common_save)).assertIsNotEnabled()
        compose.onNode(hasText("New name") and hasSetTextAction(), useUnmergedTree = true).assertIsDisplayed()
        textInDialog(label(R.string.common_cancel)).performClick()

        libraryMenu("Updated elsewhere").performClick()
        textOnPage(label(R.string.kb_manage_edit)).performClick()
        libraryField(0).performTextReplacement("Saved name")
        textInDialog(label(R.string.common_save)).performClick()
        textOnPage("Saved name").assertIsDisplayed()
        assertEquals(17, runBlocking { kbDao.getById(library.id)?.topKOverride })

        libraryMenu("Saved name").performClick()
        textOnPage(label(R.string.kb_manage_edit)).performClick()
        libraryField(0).performTextReplacement("Stale edit")
        runBlocking { kbDao.delete(library.id) }
        textInDialog(label(R.string.common_save)).performClick()
        textInDialog(label(R.string.kb_manage_unavailable)).assertIsDisplayed()
        assertNull(runBlocking { kbDao.getById(library.id) })
    }

    @Test
    fun deletionShowsTheScopeAndRejectsAChangedLibraryBeforeRemovingAnything() = withLibrary { library ->
        val kbDao = database.knowledgeBaseDao()
        val folder = KnowledgeFolderEntity("folder-${library.id}", library.id, "Keep until confirmed", "Keep until confirmed")
        runBlocking { folders.upsert(folder) }
        compose.setContent { MuseTheme { KnowledgeScreen(onBack = {}) } }
        libraryMenu(library.name).performClick()
        textOnPage(label(R.string.common_delete)).performClick()
        textInDialog(label(R.string.kb_manage_delete_consequence)).assertIsDisplayed()
        runBlocking { kbDao.upsert(library.copy(name = "Renamed library")) }
        textInDialog(label(R.string.common_delete)).performClick()
        textInDialog(label(R.string.kb_manage_changed)).assertIsDisplayed()
        assertEquals(folder.id, runBlocking { folders.getByPath(library.id, folder.path)?.id })
        textInDialog(label(R.string.common_cancel)).performClick()

        libraryMenu("Renamed library").performClick()
        textOnPage(label(R.string.common_delete)).performClick()
        textInDialog(label(R.string.common_delete)).performClick()
        compose.waitUntil(12_000) { runBlocking { kbDao.getById(library.id) == null } }
        assertNull(runBlocking { folders.getByPath(library.id, folder.path) })
    }

    @Test
    fun chatCitationShowsVerifiedContextAndKeepsOnlyTheSavedExcerptWhenItGoesStale() {
        val citation = RagCitation(1, "source", "Cited handbook", "chunk-1", 0, "orange release", 1f, "knowledge_v2")
        val source = "The orange release requires approval on Friday."
        fun resolution(available: Boolean) = EvidenceSourceResolver.resolve(
            docId = citation.docId,
            docTitle = citation.docTitle,
            revisionId = "original",
            locator = "p3s2",
            snapshotText = citation.snippet,
            docExists = true,
            revisionExists = available,
            hasRevisionInfo = true,
            sourceText = source,
        )
        val current = mutableStateOf(resolution(true))
        val opens = AtomicInteger()
        compose.setContent {
            MuseTheme {
                RagCitationSourceDialog(
                    CitationPreview(citation, current.value, "fixture-session"),
                    onDismiss = {},
                    onOpenDocument = { opens.incrementAndGet() },
                )
            }
        }
        textInDialog(context.getString(R.string.study_topic_source_page_section, 3, 2)).assertIsDisplayed()
        textInDialog(source).assertIsDisplayed()
        textInDialog(label(R.string.knowledge_open_cited_document)).performClick()
        assertEquals(1, opens.get())

        compose.runOnIdle { current.value = resolution(false) }
        textInDialog(label(R.string.chat_citation_source_snapshot_only)).assertIsDisplayed()
        textInDialog(citation.snippet).assertIsDisplayed()
        compose.onNode(hasText(label(R.string.knowledge_open_cited_document))).assertDoesNotExist()
        compose.onNode(hasText(source)).assertDoesNotExist()
    }

    @Test
    fun globalSearchTellsSameTitleApartAndReturnsWithoutRefocusingAfterTheMatchDisappears() = withLibrary { library ->
        val term = "budget%_${library.id.take(6)}"
        val original = document(library.id, "Planning notes").copy(
            content = "Quarterly planning summary",
            metadataJson = """{"folderPath":"Work/Quarterly"}""",
        )
        val other = document(library.id, "Planning notes").copy(
            content = "Review $term next month.",
            metadataJson = """{"folderPath":"Archive"}""",
        )
        val viewModel = GlobalContext.get().get<ChatViewModel>()
        val jobs = database.knowledgeJobDao()
        val generation = "global-search-${original.id}"
        val openedDocument = AtomicReference<String>()
        runBlocking {
            database.withTransaction {
                docs.upsert(original)
                docs.upsert(other)
                jobs.insertGeneration(KnowledgeGenerationEntity(generation, original.id, 1, IndexGenerationState.ACTIVE.name))
                jobs.insertGenChunks(
                    listOf(
                        KnowledgeGenChunkEntity(
                            "$generation#0",
                            generation,
                            0,
                            "Review the total $term this Friday.",
                            locator = "p12s2",
                        ),
                    ),
                )
                jobs.upsertActiveGeneration(KnowledgeActiveGenerationEntity(original.id, generation))
            }
        }
        try {
            compose.runOnUiThread {
                viewModel.clearSearch()
                viewModel.switchSearchTab(2)
            }
            compose.setContent {
                MuseTheme {
                    val nav = rememberNavController()
                    NavHost(nav, startDestination = SearchRoute) {
                        composable<SearchRoute> {
                            SearchScreen(
                                onBack = {},
                                onOpenSession = { false },
                                onOpenMessage = { _, _, _ -> false },
                                onConversationOpened = {},
                                onOpenKnowledge = { id, query -> nav.navigate(KnowledgeSearchMatchRoute(id, query)) },
                                onOpenPlugin = {},
                                onOpenTask = {},
                                viewModel = viewModel,
                            )
                        }
                        composable<KnowledgeSearchMatchRoute> { entry ->
                            val route = entry.toRoute<KnowledgeSearchMatchRoute>()
                            KnowledgeSearchMatchScreen(
                                documentId = route.documentId,
                                query = route.query,
                                onBack = { nav.popBackStack() },
                                onOpenDocument = { openedDocument.set(route.documentId) },
                            )
                        }
                    }
                }
            }
            val search = compose.onNode(hasSetTextAction())
            search.performTextReplacement("review $term")
            val currentPath = "${library.name} / Work/Quarterly"
            val otherPath = "${library.name} / Archive"
            val originalCard = hasText(currentPath) and hasClickAction()
            compose.waitUntil(10_000) { compose.onAllNodes(originalCard).fetchSemanticsNodes().isNotEmpty() }
            textOnPage(otherPath).assertIsDisplayed()
            compose.onNode(originalCard).performClick()
            textOnPage(label(R.string.search_knowledge_match_title)).assertIsDisplayed()
            compose.onNode(hasText("this Friday.", substring = true)).assertIsDisplayed()
            textOnPage(context.getString(R.string.study_topic_source_page_section, 12, 2)).assertIsDisplayed()
            textOnPage(label(R.string.search_knowledge_open_document)).performClick()
            assertEquals(original.id, openedDocument.get())

            runBlocking { docs.delete(original.id) }
            val missing = hasText(label(R.string.search_knowledge_match_missing))
            compose.waitUntil(10_000) { compose.onAllNodes(missing).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasText("this Friday.", substring = true)).assertDoesNotExist()
            compose.onNode(hasText(label(R.string.search_knowledge_open_document))).assertDoesNotExist()

            compose.onNodeWithContentDescription(label(R.string.action_back)).performClick()
            val otherCard = hasText(otherPath) and hasClickAction()
            compose.waitUntil(10_000) { compose.onAllNodes(otherCard).fetchSemanticsNodes().isNotEmpty() }
            search.assertIsNotFocused()
            compose.onNode(hasSetTextAction() and hasText("review $term")).assertIsDisplayed()
            compose.onNode(originalCard).assertDoesNotExist()
        } finally {
            runBlocking {
                database.withTransaction {
                    jobs.clearActiveGeneration(original.id)
                    jobs.deleteGenChunks(generation)
                    jobs.deleteGenerationsByDoc(original.id)
                }
            }
            compose.runOnUiThread {
                viewModel.clearSearch()
                viewModel.switchSearchTab(0)
            }
        }
    }

    @Test
    fun selectingAndRemovingACoverKeepsTheDocumentAndItsIndexMetadata() = withLibrary { library ->
        val repo = GlobalContext.get().get<CoverLibraryRepository>()
        val raw = File.createTempFile("cover-test-", ".png", context.cacheDir)
        val cover = try {
            val bitmap = Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888)
            try {
                raw.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                bitmap.recycle()
            }
            runBlocking { repo.registerGenerated(raw).getOrThrow() }
        } finally {
            raw.delete()
        }
        try {
            val doc = document(library.id, "Cover fixture")
                .copy(contentHash = RagService.computeContentHash("Original body"), chunkCount = 3, metadataJson = """{"locator":"p2"}""")
            runBlocking { docs.upsert(doc) }
            assertEquals(40, cover.width)
            assertEquals(20, cover.height)
            assertEquals(listOf(255, 216), repo.getCoverFile(cover)?.inputStream()?.use { listOf(it.read(), it.read()) })
            val pickerTarget = mutableStateOf<KnowledgeCoverTarget?>(null)
            compose.setContent {
                MuseTheme {
                    val target = pickerTarget.value
                    if (target == null) {
                        KnowledgeScreen(onBack = {}, initialDocumentId = doc.id, onOpenCoverManager = { pickerTarget.value = it })
                    } else {
                        KnowledgeCoverPickerScreen(target) { pickerTarget.value = null }
                    }
                }
            }
            compose.onNodeWithContentDescription(label(R.string.action_more)).performClick()
            textOnPage(label(R.string.knowledge_cover_choose)).performClick()
            val coverTile = compose.onNodeWithContentDescription(cover.fileName)
            compose.waitUntil(12_000) { coverTile.isDisplayed() }
            coverTile.performClick()
            textOnPage(label(R.string.cover_pick)).performClick()
            compose.waitUntil(12_000) {
                runBlocking { docs.getById(doc.id)?.let(KnowledgeDocumentCover::fileName) == cover.fileName }
            }
            val saved = requireNotNull(runBlocking { docs.getById(doc.id) })
            assertEquals(cover.fileName, KnowledgeDocumentCover.fileName(saved))
            assertEquals(doc.content, saved.content)
            assertEquals(doc.contentHash, saved.contentHash)
            assertEquals(doc.chunkCount, saved.chunkCount)
            assertTrue(saved.metadataJson.contains("locator"))
            compose.onNodeWithContentDescription(label(R.string.action_more)).performClick()
            textOnPage(label(R.string.knowledge_cover_remove)).performClick()
            compose.waitUntil(12_000) { runBlocking { docs.getById(doc.id)?.let(KnowledgeDocumentCover::fileName) == null } }
            assertTrue(repo.getCoverFile(cover)?.isFile == true)
        } finally {
            runBlocking { repo.deleteCover(cover.id) }
        }
    }

    @Test
    fun delayedCoverApplicationDoesNotOverwriteEditedOrDeletedDocuments() = withLibrary { library ->
        runBlocking {
            val doc = document(library.id, "Cover race")
            docs.upsert(doc)
            val target = KnowledgeCoverTarget(doc)
            val edited = doc.copy(content = "Replacement", contentHash = RagService.computeContentHash("Replacement"), chunkCount = 4)
            docs.upsert(edited)
            assertEquals(Outcome.CHANGED, editor().applyCover(target, "late.jpg", generatedFrom = doc))
            assertEquals(edited, docs.getById(doc.id))
            assertEquals(Outcome.SAVED, editor().applyCover(target, "selected.jpg"))
            assertEquals(Outcome.CHANGED, editor().applyCover(target, "late.jpg"))
            docs.delete(doc.id)
            assertEquals(Outcome.UNAVAILABLE, editor().applyCover(target, "late.jpg"))
            assertNull(docs.getById(doc.id))
        }
    }

    @Test
    fun readerUpdatesAssistantLookupAndKeepsTheSamePersonalSearchStatus() = withLibrary { library ->
        val doc = document(library.id, "Lookup permission").copy(chunkCount = 1)
        runBlocking { docs.upsert(doc) }
        compose.setContent { MuseTheme { KnowledgeScreen(onBack = {}, initialDocumentId = doc.id) } }

        fun toggleLookup() {
            compose.onNodeWithContentDescription(label(R.string.action_more)).performClick()
            textOnPage(label(R.string.ui107_allow_assistant_lookup)).performClick()
            textInDialog(label(R.string.ui107_allow_assistant_lookup)).performClick()
            textInDialog(label(R.string.common_save)).performClick()
        }

        textOnPage(label(R.string.ui110_reader_lookup_on)).assertIsDisplayed()
        toggleLookup()
        textOnPage(label(R.string.ui110_reader_lookup_off)).assertIsDisplayed()
        textOnPage(label(R.string.ui110_reader_personal_search_available)).assertIsDisplayed()
        textOnPage(doc.content).assertIsDisplayed()
        val saved = runBlocking { docs.getLibraryDocument(doc.id) }
        assertEquals(false, saved?.allowsAssistantLookup())
        assertEquals(doc.updatedAt, saved?.updatedAt)

        toggleLookup()
        textOnPage(label(R.string.ui110_reader_lookup_on)).assertIsDisplayed()
        assertEquals(true, runBlocking { docs.getLibraryDocument(doc.id) }?.allowsAssistantLookup())
    }

    @Test
    fun originalFileActionInReaderMenuExplainsAnUnavailableGrant() = withLibrary { library ->
        val doc = document(library.id, "Missing original").copy(filePath = "content://muse.fixture.unavailable/file.txt")
        runBlocking { docs.upsert(doc) }
        compose.setContent { MuseTheme { KnowledgeScreen(onBack = {}, initialDocumentId = doc.id) } }
        textOnPage("Original body").assertIsDisplayed()
        compose.onNodeWithContentDescription(label(R.string.action_more)).performClick()
        textOnPage(label(R.string.knowledge_open_original)).performClick()
        readerControl(label(R.string.knowledge_reindex_source_missing)).assertIsDisplayed()
        textOnPage(doc.title).assertExists()
    }

    @Test
    fun originalFileLaunchPreservesTheMimeTypeAndGrantsReadAccessOnly() = withLibrary { library ->
        runBlocking {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "muse-original-${library.id}.txt")
                put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            }
            val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
            try {
                requireNotNull(resolver.openOutputStream(uri)).use { it.write("fixture".toByteArray()) }
                val doc = document(library.id, "Original fixture").copy(filePath = uri.toString())
                var intent: Intent? = null
                val outcome = openKnowledgeOriginal(context, doc, isCurrent = { true }, launch = { intent = it })
                assertEquals(OriginalFileResult.Opened, outcome)
                assertEquals(Intent.ACTION_VIEW, intent?.action)
                assertEquals(uri, intent?.data)
                assertEquals("text/plain", intent?.type)
                assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, intent?.flags)
                assertEquals(
                    OriginalFileResult.Dismissed,
                    openKnowledgeOriginal(context, doc, { false }) {
                        error("A dismissed document must not start an activity")
                    },
                )
            } finally {
                resolver.delete(uri, null, null)
            }
        }
    }

    @Test
    fun emptyLibraryReindexHasAnOutcomeAfterReturningToKnowledge() = withLibrary { library ->
        val showKnowledge = mutableStateOf(true)
        compose.setContent {
            if (showKnowledge.value) MuseTheme { KnowledgeScreen(onBack = {}) }
        }
        libraryMenu(library.name).performClick()
        textOnPage(label(R.string.kb_reindex_all)).performClick()
        compose.onNode(
            hasText(label(R.string.kb_reindex_all)) and hasAnyAncestor(isDialog()) and
                SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button),
        ).performClick()
        textInDialog(label(R.string.kb_reindex_nothing)).assertIsDisplayed()

        compose.runOnIdle { showKnowledge.value = false }
        compose.waitForIdle()
        compose.runOnIdle { showKnowledge.value = true }
        textOnPage(label(R.string.knowledge_index_result)).performClick()
        textInDialog(label(R.string.kb_reindex_nothing)).assertIsDisplayed()
        textInDialog(label(R.string.common_close)).performClick()
        compose.onNode(hasText(label(R.string.knowledge_index_result))).assertDoesNotExist()
    }

    @Test
    fun documentDetailReflectsRenamingAndKeepsDraftOnConflict() = withLibrary { library ->
        val original = document(library.id, "Document title")
        runBlocking { docs.upsert(original) }
        compose.setContent { MuseTheme { KnowledgeScreen(onBack = {}, initialDocumentId = original.id) } }
        readerControl(label(R.string.knowledge_rename_doc)).performClick()
        textInDialog(label(R.string.common_save)).assertIsNotEnabled()
        val field = compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
        field.performTextReplacement("My draft title")
        runBlocking { docs.upsert(original.copy(title = "Synced title", content = "Synced body")) }
        textInDialog(label(R.string.common_save)).performClick()
        textInDialog(label(R.string.knowledge_document_changed)).assertIsDisplayed()
        field.assertIsDisplayed()
        compose.onNode(hasText("My draft title") and hasSetTextAction()).assertIsDisplayed()

        textInDialog(label(R.string.common_cancel)).performClick()
        textOnPage("Synced title").assertIsDisplayed()
        readerControl(label(R.string.knowledge_rename_doc)).performClick()
        field.performTextReplacement("New document title")
        textInDialog(label(R.string.common_save)).performClick()
        textOnPage("New document title").assertIsDisplayed()
        assertEquals("Synced body", runBlocking { docs.getById(original.id) }?.content)

        readerControl(label(R.string.knowledge_move_to_folder)).performClick()
        field.performTextReplacement("Projects/Review")
        textInDialog(label(R.string.common_save)).performClick()
        textOnPage("${library.name} / Projects/Review").assertIsDisplayed()
        textOnPage("New document title").assertIsDisplayed()
    }

    @Test
    fun previewIsMarkedAndDoesNotOfferBodyReplacement() = withLibrary { library ->
        val preview = document(library.id, "Imported long text")
            .copy(contentHash = RagService.computeContentHash("Original body beyond this preview"))
        runBlocking { docs.upsert(preview) }
        compose.setContent { MuseTheme { KnowledgeScreen(onBack = {}, initialDocumentId = preview.id) } }
        readerControl(label(R.string.knowledge_edit_preview_only)).assertIsDisplayed()
        compose.onNode(hasText(label(R.string.knowledge_edit_content))).assertDoesNotExist()
        assertEquals(preview, runBlocking { docs.getById(preview.id) })
    }

    @Test
    fun emptyBodyCannotBeSavedAndBackupConflictKeepsTheDraft() = withLibrary { library ->
        val original = document(library.id, "Editable body")
        runBlocking { docs.upsert(original) }
        compose.setContent { MuseTheme { KnowledgeScreen(onBack = {}, initialDocumentId = original.id) } }
        readerControl(label(R.string.knowledge_edit_content)).performClick()
        val field = compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
        field.performTextReplacement("  ")
        val save = textInDialog(label(R.string.knowledge_edit_save_reindex))
        save.assertIsNotEnabled()
        field.performTextReplacement("Edited draft")
        assertTrue(ProcessWriteGate.begin())
        try {
            save.performClick()
            textInDialog(label(R.string.knowledge_document_restore_busy)).assertIsDisplayed()
            compose.onNode(hasText("Edited draft") and hasSetTextAction()).assertIsDisplayed()
            assertEquals(original, runBlocking { docs.getById(original.id) })
        } finally {
            ProcessWriteGate.end()
        }
    }

    @Test
    fun readerCollapsesTheHeadingAndReturnsToTheSameScrolledRow() = withLibrary { library ->
        val target = document(library.id, "Reading target")
            .copy(content = List(70) { "A paragraph from the reading fixture." }.joinToString("\n"))
        runBlocking {
            docs.upsert(target)
            repeat(24) { index -> docs.upsert(document(library.id, "Document $index").copy(updatedAt = target.updatedAt + index + 1)) }
        }
        compose.setContent {
            MuseTheme {
                MuseFluidSharedHost {
                    KnowledgeScreen(onBack = {})
                }
            }
        }
        textOnPage(library.name).performClick()
        val lookup = hasText(target.title) and hasClickAction()
        compose.onNode(hasScrollAction()).performScrollToNode(lookup)
        val row = compose.onNode(lookup)
        val originalTop = row.getUnclippedBoundsInRoot().top
        row.performClick()

        val heading = textOnPage(target.title)
        val headingTop = heading.getUnclippedBoundsInRoot().top
        compose.onNode(hasScrollAction()).performTouchInput { swipeUp() }
        assertTrue(heading.getUnclippedBoundsInRoot().top < headingTop)
        heading.assertIsDisplayed()
        compose.onNodeWithContentDescription(label(R.string.action_back)).performClick()
        row.assertIsDisplayed()
        assertEquals(originalTop, row.getUnclippedBoundsInRoot().top)
    }

    private fun readerControl(value: String) = compose.onNode(hasText(value) and !hasAnyAncestor(isDialog())).also { node ->
        compose.waitUntil(12_000) {
            compose.onAllNodes(hasText(value) and !hasAnyAncestor(isDialog())).fetchSemanticsNodes().isNotEmpty()
        }
        node.performScrollTo()
    }

    private fun editor() = KnowledgeDocumentMetadataEditor(database, docs)

    private fun label(id: Int): String = context.getString(id)

    private fun textOnPage(value: String) = compose.onNode(hasText(value) and !hasAnyAncestor(isDialog())).also { node ->
        compose.waitUntil(12_000) { node.isDisplayed() }
    }

    private fun textInDialog(value: String) = compose.onNode(hasText(value) and hasAnyAncestor(isDialog())).also { node ->
        compose.waitUntil(12_000) { node.isDisplayed() }
    }

    private fun actionInRow(title: String, action: Int) = compose.onNode(
        hasContentDescription(label(action)) and hasAnyAncestor(hasClickAction() and hasAnyDescendant(hasText(title))),
        useUnmergedTree = true,
    ).also { node -> compose.waitUntil(12_000) { node.isDisplayed() } }

    private fun libraryMenu(name: String) =
        compose.onNodeWithContentDescription(context.getString(R.string.kb_manage_more_actions, name)).also { node ->
            compose.waitUntil(12_000) { node.isDisplayed() }
        }

    private fun libraryField(position: Int) = compose.onAllNodes(hasSetTextAction() and hasAnyAncestor(isDialog()))[position]

    private fun document(libraryId: String, title: String) = KnowledgeDocEntity(
        id = UUID.randomUUID().toString(),
        title = title,
        content = "Original body",
        fileType = "txt",
        kbId = libraryId,
    )

    private inline fun withLibrary(test: (KnowledgeBaseEntity) -> Unit) {
        val id = UUID.randomUUID().toString()
        val library = KnowledgeBaseEntity(id, "Document library ${id.take(6)}")
        runBlocking { database.knowledgeBaseDao().upsert(library) }
        try {
            test(library)
        } finally {
            runBlocking {
                docs.deleteByKb(id)
                folders.deleteByKb(id)
                database.knowledgeBaseDao().delete(id)
            }
        }
    }

    private class ImportPickerRecorder : ActivityResultRegistryOwner {
        val requestCode = AtomicInteger()

        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?,
            ) {
                this@ImportPickerRecorder.requestCode.set(requestCode)
            }
        }

        fun deliver(uris: List<Uri>) {
            check(activityResultRegistry.dispatchResult(requestCode.getAndSet(0), uris))
        }
    }
}
