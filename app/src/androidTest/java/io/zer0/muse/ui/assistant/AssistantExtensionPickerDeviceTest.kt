package io.zer0.muse.ui.assistant

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.knowledge.KnowledgeBaseEntity
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.data.quickmsg.QuickMessageEntity
import io.zer0.muse.data.quickmsg.QuickMessageRepository
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class AssistantExtensionPickerDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val repo get() = GlobalContext.get().get<AssistantRepository>()

    @Before
    fun setInsets() {
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
    }

    @Test
    fun rapidSelectionAndFilteredBulkAddPreserveAnUnavailableShortcutUntilExplicitlyCleared() {
        val messages = GlobalContext.get().get<QuickMessageRepository>()
        val prefix = UUID.randomUUID().toString()
        val unavailable = "missing-shortcut-$prefix"
        val north = QuickMessageEntity("$prefix-north", "Extension test North", scope = "assistant", assistantId = prefix)
        val south = QuickMessageEntity("$prefix-south", "Extension test South", scope = "assistant", assistantId = prefix)
        val west = QuickMessageEntity("$prefix-west", "Extension test West", scope = "assistant", assistantId = prefix)
        val other = north.copy(id = "$prefix-other", name = "Extension test Other", assistantId = "$prefix-b")
        val global = QuickMessageEntity("$prefix-global", "Extension test Global")
        val assistant = AssistantEntity(
            prefix,
            "Extension test assistant",
            quickMessageIdsJson = repo.serializeStringList(listOf(unavailable)),
        )
        runBlocking {
            listOf(north, south, west, other, global).forEach { messages.upsert(it) }
            repo.upsert(assistant)
        }
        try {
            openExtensions(assistant.id, R.string.assistant_detail_ext_quick_message)
            val search = compose.onNode(hasSetTextAction())
            search.performTextReplacement("Extension test")
            compose.onNodeWithText(other.name).assertDoesNotExist()
            compose.onNodeWithText(global.name).assertDoesNotExist()
            compose.onNodeWithText(north.name).performClick()
            compose.onNodeWithText(south.name).performClick()
            search.performTextReplacement(west.name)
            compose.onNodeWithText(label(R.string.assistant_extension_select_results)).performClick()
            assertEquals(listOf(unavailable), repo.parseQuickMessageIds(current(assistant.id)))
            save()
            awaitText(context.getString(R.string.assistant_detail_selected_count, 4))
            assertEquals(setOf(unavailable, north.id, south.id, west.id), repo.parseQuickMessageIds(current(assistant.id)).toSet())

            compose.onNodeWithText(label(R.string.assistant_detail_ext_quick_message)).performClick()
            compose.onNodeWithText(label(R.string.assistant_extension_clear)).performClick()
            compose.onNodeWithContentDescription(label(R.string.action_back)).performClick()
            assertEquals(4, repo.parseQuickMessageIds(current(assistant.id)).size)
        } finally {
            runBlocking {
                repo.delete(assistant.id)
                listOf(north, south, west, other, global).forEach { messages.delete(it.id) }
            }
        }
    }

    @Test
    fun legacyWholeLibraryRemainsSelectedAndVirtualFolderCanNarrowItsScope() {
        val db = GlobalContext.get().get<MuseDb>()
        val prefix = UUID.randomUUID().toString()
        val kb = KnowledgeBaseEntity("$prefix-kb", "Extension test Library")
        val document = KnowledgeDocEntity(
            id = "$prefix-doc",
            title = "Extension test document",
            kbId = kb.id,
            metadataJson = """{"folderPath":"Reports/December"}""",
        )
        val assistant = AssistantEntity(prefix, "Scope fixture", knowledgeBaseIdsJson = repo.serializeStringList(listOf(kb.id)))
        runBlocking {
            db.knowledgeBaseDao().upsert(kb)
            db.knowledgeDocDao().upsert(document)
            repo.upsert(assistant)
        }
        try {
            openExtensions(assistant.id, R.string.assistant_detail_ext_knowledge_base)
            searchFor(kb.name)
            val whole = kb.name + label(R.string.assistant_kb_scope_whole)
            awaitText(whole)
            compose.onNodeWithText(whole).assertIsSelected()
            val folder = "${kb.name} / Reports"
            compose.onNodeWithText(folder).performClick()
            assertEquals(emptyList<Pair<String, String>>(), repo.parseKnowledgeFolderScopes(current(assistant.id)))
            save()
            awaitText(label(R.string.assistant_detail_extensions))
            assertEquals(listOf(kb.id to "Reports"), repo.parseKnowledgeFolderScopes(current(assistant.id)))
            assertEquals(listOf(kb.id), repo.parseKnowledgeBaseIds(current(assistant.id)))

            compose.onNodeWithText(label(R.string.assistant_detail_ext_knowledge_base)).performScrollTo().performClick()
            searchFor("Reports")
            compose.onNodeWithText(folder).assertIsSelected().performClick()
            compose.onNodeWithText(label(R.string.common_save)).assertIsNotEnabled()
            compose.onNodeWithText(label(R.string.assistant_extension_restore_default)).performClick()
            save()
            awaitText(label(R.string.assistant_extension_default_knowledge))
            assertTrue(repo.parseKnowledgeBaseIds(current(assistant.id)).isEmpty())
            assertTrue(repo.parseKnowledgeFolderScopes(current(assistant.id)).isEmpty())
        } finally {
            runBlocking {
                repo.delete(assistant.id)
                db.knowledgeDocDao().delete(document.id)
                db.knowledgeBaseDao().delete(kb.id)
            }
        }
    }

    private fun openExtensions(id: String, title: Int) {
        compose.setContent { MuseTheme { AssistantExtensionsPage(id, onBack = {}, onOpenTools = {}) } }
        awaitText(label(title))
        compose.onNodeWithText(label(title)).performScrollTo().performClick()
    }

    private fun save() = compose.onNodeWithText(label(R.string.common_save)).performClick()

    private fun searchFor(query: String) {
        val field = hasSetTextAction()
        compose.waitUntil(10_000) { compose.onAllNodes(field).fetchSemanticsNodes().size == 1 }
        compose.onNode(field).performTextReplacement(query)
    }

    private fun awaitText(value: String) =
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(value)).fetchSemanticsNodes().isNotEmpty() }

    private fun current(id: String) = runBlocking { requireNotNull(repo.getById(id)) }

    private fun label(id: Int) = context.getString(id)
}
