package io.zer0.muse.knowledge

import android.content.Context
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.common.Hashing
import io.zer0.muse.R
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.knowledge.study.StudyTopicStore
import io.zer0.muse.ui.knowledge.StudyTopicsScreen
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class StudyTopicsDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var database: MuseDb
    private lateinit var store: StudyTopicStore

    @Before
    @Suppress("DEPRECATION")
    fun setup() {
        database = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        store = StudyTopicStore(database)
        compose.runOnUiThread {
            compose.activity.enableEdgeToEdge()
            compose.activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
    }

    @After
    fun close() = database.close()

    @Test
    fun emptyLibraryGivesAnActionToGoBackAndImport() {
        val back = AtomicInteger()
        compose.setContent { MuseTheme { StudyTopicsScreen("default", { back.incrementAndGet() }, {}, database) } }
        pageText(label(R.string.study_topics_need_import)).assertIsDisplayed()
        pageText(label(R.string.study_topic_back_to_library)).performClick()
        assertEquals(1, back.get())
    }

    @Test
    fun creationRestoresNameFilterAndSelectedSources() {
        val a = addSource("a", "Safety handbook")
        val b = addSource("b", "Release checklist")
        val restoration = StateRestorationTester(compose)
        restoration.setContent { MuseTheme { StudyTopicsScreen("default", {}, {}, database) } }
        pageText(label(R.string.study_topic_create)).performClick()
        scrollToPageText(a.title).performClick().assertIsOn()
        scrollToPageText(label(R.string.study_topic_name))
        val fields = compose.onAllNodes(hasSetTextAction() and !hasAnyAncestor(isDialog()))
        fields[0].performClick().performTextReplacement("Launch review")
        fields[0].performImeAction()
        fields[1].performScrollTo().performClick().performTextReplacement("Release")
        fields[1].performImeAction()
        val filteredSource = scrollToPageText(b.title)
        var bounds = filteredSource.fetchSemanticsNode().boundsInWindow
        var lastMove = SystemClock.uptimeMillis()
        compose.waitUntil(8_000) {
            val latest = filteredSource.fetchSemanticsNode().boundsInWindow
            if (latest != bounds) {
                bounds = latest
                lastMove = SystemClock.uptimeMillis()
            }
            filteredSource.isDisplayed() && SystemClock.uptimeMillis() - lastMove >= 400
        }
        filteredSource.performClick().assertIsOn()

        restoration.emulateSavedInstanceStateRestore()
        scrollToPageText(label(R.string.study_topic_name))
        compose.onNode(hasSetTextAction() and hasText("Launch review")).assertIsDisplayed()
        compose.onNode(hasSetTextAction() and hasText("Release")).assertIsDisplayed()
        scrollToPageText(a.title).assertIsOn()
        scrollToPageText(b.title).assertIsOn()
        pageText(label(R.string.common_save)).performClick()

        pageText("Launch review").assertIsDisplayed()
        val topic = runBlocking { database.knowledgeStudyTopicDao().getAll().single() }
        assertEquals(listOf(a.id, b.id), runBlocking { store.observeTopic(topic.id).first() }?.sourceIds)
    }

    @Test
    fun staleEditingAndDeletionDoNotOverwriteAChangedTopicOrLeaveALoadingPage() {
        val source = addSource("manual", "Manual")
        val id = runBlocking { store.create("default", "Original topic", listOf(source.id)) }
        compose.setContent { MuseTheme { StudyTopicsScreen("default", {}, {}, database) } }
        pageText("Original topic").performClick()
        pageText(label(R.string.study_topic_generate)).assertIsDisplayed()
        compose.onNodeWithContentDescription(label(R.string.common_edit)).performClick()
        compose.onAllNodes(hasSetTextAction() and !hasAnyAncestor(isDialog()))[0].performTextReplacement("My draft")
        runBlocking {
            val original = checkNotNull(database.knowledgeStudyTopicDao().get(id))
            assertTrue(store.edit(original, "Other editor", listOf(source.id)))
        }
        pageText(label(R.string.common_save)).performClick()
        pageText(label(R.string.study_topic_edit_conflict)).assertIsDisplayed()
        compose.onNode(hasSetTextAction() and hasText("My draft")).assertIsDisplayed()
        compose.onNodeWithContentDescription(label(R.string.action_back)).performClick()

        compose.onNodeWithContentDescription(label(R.string.common_delete)).performClick()
        dialogText(label(R.string.study_topic_delete_detail)).assertIsDisplayed()
        runBlocking {
            val current = checkNotNull(database.knowledgeStudyTopicDao().get(id))
            assertTrue(store.edit(current, "Updated again", listOf(source.id)))
        }
        dialogText(label(R.string.study_topic_edit_conflict)).assertIsDisplayed()
        dialogText(label(R.string.common_delete)).assertIsNotEnabled()
        dialogText(label(R.string.common_cancel)).performClick()
        runBlocking {
            val current = checkNotNull(database.knowledgeStudyTopicDao().get(id))
            assertTrue(store.delete(current))
        }
        pageText(label(R.string.study_topic_unavailable)).assertIsDisplayed()
        pageText(label(R.string.study_topic_back_to_list)).performClick()
        pageText(label(R.string.study_topic_create)).assertIsDisplayed()
        assertEquals(source, runBlocking { database.knowledgeDocDao().getById(source.id) })
    }

    @Test
    fun citationShowsItsCurrentLocationAndRechecksBeforeOpening() {
        val source = addSource("release", "Release source")
        seedReadyTopic(source)
        val opened = AtomicReference<String>()
        compose.setContent { MuseTheme { StudyTopicsScreen("default", {}, { opened.set(it) }, database) } }
        pageText("Ready topic").performClick()
        pageText(source.title).performClick()
        dialogText(context.getString(R.string.study_topic_source_character, 1)).assertIsDisplayed()
        dialogText(source.content).assertIsDisplayed()
        val action = label(R.string.knowledge_citation_open_full)
        dialogText(action).performClick()
        compose.waitUntil(12_000) { opened.get() == source.id }
        opened.set(null)

        pageText(source.title).performClick()
        dialogText(action).assertIsDisplayed()
        runBlocking { database.knowledgeDocDao().delete(source.id) }
        pageText(label(R.string.study_topic_missing_sources)).assertIsDisplayed()
        compose.onNode(hasText(source.content) and hasAnyAncestor(isDialog())).assertDoesNotExist()
        assertNull(opened.get())
    }

    @Test
    fun cancellationKeepsThePreviousBriefAndReviewCanResume() {
        val source = addSource("study", "Study source")
        val id = seedReadyTopic(source)
        val requests = AtomicInteger()
        compose.setContent {
            MuseTheme {
                StudyTopicsScreen("default", {}, {}, database, requestDraft = { _, _ ->
                    if (requests.incrementAndGet() == 1) awaitCancellation() else draft("Brief after retry")
                })
            }
        }
        pageText("Ready topic").performClick()
        pageText(label(R.string.study_topic_regenerate)).performClick()
        dialogText(label(R.string.study_topic_generate)).performClick()
        pageText(label(R.string.study_topic_generating)).assertIsDisplayed()
        compose.waitUntil(12_000) { requests.get() == 1 }
        pageText(label(R.string.common_cancel)).performClick()
        pageText(label(R.string.study_topic_generation_cancelled)).assertIsDisplayed()
        assertEquals("Saved brief", runBlocking { store.observeTopic(id).first() }?.material?.brief?.single()?.text)

        pageText(label(R.string.study_topic_regenerate)).performClick()
        dialogText(label(R.string.study_topic_generate)).performClick()
        compose.waitUntil(12_000) {
            runBlocking { store.observeTopic(id).first() }?.material?.brief?.single()?.text == "Brief after retry"
        }
        compose.waitForIdle()
        scrollToPageText("Brief after retry").assertIsDisplayed()
        scrollToPageText(label(R.string.ui107_study_start_review)).performClick()
        val showAnswer = label(R.string.study_topic_reveal)
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(showAnswer))
        pageText(showAnswer).performClick()
        val remembered = label(R.string.study_topic_remembered)
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(remembered))
        pageText(remembered).performClick()
        pageText(label(R.string.ui107_study_review_complete)).assertIsDisplayed()
        pageText(label(R.string.ui107_study_back_to_topic)).performClick()
        scrollToPageText(context.getString(R.string.ui107_study_progress_count, 1, 1)).assertIsDisplayed()
        compose.waitUntil(12_000) { pageHasTextPrefix(context.getString(R.string.study_topic_next_review, "").trim()) }
        assertEquals(1, runBlocking { store.observeTopic(id).first() }?.material?.cards?.single()?.intervalDays)
    }

    private fun pageHasTextPrefix(prefix: String): Boolean = compose.onNode(hasText(prefix, substring = true)).isDisplayed()

    private fun pageText(text: String) = compose.onNode(hasText(text) and !hasAnyAncestor(isDialog())).also { node ->
        compose.waitUntil(12_000) { node.isDisplayed() }
    }

    private fun dialogText(text: String) = compose.onNode(hasText(text) and hasAnyAncestor(isDialog())).also { node ->
        compose.waitUntil(12_000) { node.isDisplayed() }
    }

    private fun scrollToPageText(text: String) = (hasText(text) and !hasAnyAncestor(isDialog())).let { matcher ->
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(matcher)
        compose.onNode(matcher)
    }

    private fun label(id: Int): String = context.getString(id)

    private fun addSource(id: String, title: String): KnowledgeDocEntity = runBlocking {
        val content = "Read the checklist before release. Bring the printed copy."
        KnowledgeDocEntity(id, title, content, contentHash = Hashing.sha256Hex(content)).also { database.knowledgeDocDao().upsert(it) }
    }

    private fun seedReadyTopic(source: KnowledgeDocEntity): String = runBlocking {
        val id = store.create("default", "Ready topic", listOf(source.id))
        val prepared = checkNotNull(store.prepare(id))
        assertTrue(store.publish(prepared, draft("Saved brief")))
        id
    }

    private fun draft(brief: String) = """
        {"brief":[{"text":"$brief","citations":[{"source":1,"quote":"Read the checklist before release."}]}],
        "cards":[{"question":"What should I read?","answer":"Read the checklist.","citations":[{"source":1,"quote":"Read the checklist before release."}]}]}
    """.trimIndent()
}
