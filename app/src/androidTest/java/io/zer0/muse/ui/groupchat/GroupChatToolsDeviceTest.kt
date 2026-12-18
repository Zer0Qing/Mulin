package io.zer0.muse.ui.groupchat

import android.content.Context
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.groupchat.GroupChatRepository
import io.zer0.muse.data.groupchat.decodeGroupAttachments
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.data.prompttemplate.PromptTemplate
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.rag.SessionAttachment
import io.zer0.muse.ui.chat.ChatReplyTestServer
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class GroupChatToolsDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val groups get() = GlobalContext.get().get<GroupChatRepository>()
    private val settings get() = GlobalContext.get().get<SettingsRepository>()

    @Before
    fun applyChatWindowInsets() {
        compose.runOnUiThread {
            compose.activity.enableEdgeToEdge()
            compose.activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
    }

    @Test
    fun choosingAKnowledgeDocumentKeepsTheDraftAndSendsAndOpensOnlyThePickedDocument() {
        val suffix = UUID.randomUUID().toString()
        val dao = GlobalContext.get().get<MuseDb>().knowledgeDocDao()
        val assistants = GlobalContext.get().get<AssistantRepository>()
        val model = Model("knowledge-group-fixture", providerId = "knowledge-group-$suffix")
        val assistant = AssistantEntity("member-$suffix", "Document reviewer", providerId = model.providerId, modelId = model.id)
        val excluded = listOf(
            assistant.copy(id = "denied-$suffix", name = "Cannot join", allowGroupChat = false),
            assistant.copy(id = "disabled-$suffix", name = "Disabled assistant", enabled = false),
        )
        val title = "Same title $suffix"
        val chosen = KnowledgeDocEntity("picked-$suffix", title, "Selected draft context marker")
        val sameTitle = KnowledgeDocEntity("other-$suffix", title, "Unselected document marker")
        val privateAttachment =
            KnowledgeDocEntity("${SessionAttachment.DOC_ID_PREFIX}$suffix", "Private fixture $suffix", "Private doc marker")
        val internal = KnowledgeDocEntity("intern-$suffix", "Internal fixture $suffix", "Internal doc marker", isInternal = true)
        val documents = listOf(chosen, sameTitle, privateAttachment, internal)
        val chatId = runBlocking { groups.createChat("Knowledge picker fixture", excluded.map { it.id } + assistant.id) }
        val previousRag = runBlocking { settings.getRagConfig() }
        val opened = AtomicReference<String>()
        try {
            ChatReplyTestServer(listOf("I used the selected text.")).use { server ->
                runBlocking {
                    settings.saveRagConfig(previousRag.copy(enabled = false))
                    settings.upsertProvider(
                        ProviderConfig(
                            model.providerId,
                            "Group knowledge fixture",
                            type = ProviderType.OPENAI,
                            apiKey = "fixture",
                            baseUrl = server.baseUrl,
                            models = listOf(model),
                        ),
                    )
                    assistants.upsert(assistant)
                    excluded.forEach { assistants.upsert(it) }
                    documents.forEach { dao.upsert(it) }
                }
                compose.setContent {
                    MuseTheme { GroupChatDetailScreen(chatId, onBack = {}, onOpenKnowledgeDocument = opened::set) }
                }
                waitForComposer("Knowledge picker fixture")
                val draft = compose.onNode(hasSetTextAction() and !hasAnyAncestor(isDialog()))
                draft.performTextReplacement("My existing draft")
                pickTool(R.string.home_drawer_hub_knowledge)
                waitForText(label(R.string.chat_knowledge_dialog_title))
                compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(suffix)
                val selectedRow = hasText(chosen.content, substring = true) and hasAnyAncestor(isDialog())
                compose.waitUntil(10_000) { compose.onAllNodes(selectedRow).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText(privateAttachment.title).assertDoesNotExist()
                compose.onNodeWithText(internal.title).assertDoesNotExist()
                compose.onNode(selectedRow).performScrollTo().performClick()
                compose.waitUntil(10_000) {
                    compose.onAllNodes(hasText(label(R.string.chat_knowledge_dialog_title))).fetchSemanticsNodes().isEmpty()
                }
                draft.assertTextContains("My existing draft")
                waitForText(title)
                compose.onNodeWithContentDescription(label(R.string.action_send)).performClick()
                waitForText("I used the selected text.")
                server.awaitResponses()
                val request = server.requests.single()
                assertTrue(chosen.content in request)
                assertFalse(sameTitle.content in request)
                assertFalse(privateAttachment.content in request)
                assertFalse(internal.content in request)

                val sent = runBlocking { groups.getRecentPublicMessages(chatId, 6).single { it.senderType == "user" } }
                assertEquals("My existing draft", sent.body)
                assertEquals(chosen.id, decodeGroupAttachments(sent.fileAttachmentsJson).single().knowledgeDocumentId)
                val reply = runBlocking { groups.getRecentPublicMessages(chatId, 6).single { it.senderType == "assistant" } }
                assertEquals(assistant.id, reply.senderId)
                compose.onNodeWithText(title).performClick()
                compose.waitUntil(8_000) { opened.get() != null }
                assertEquals(chosen.id, opened.get())
            }
        } finally {
            runBlocking {
                groups.deleteChat(chatId)
                assistants.delete(assistant.id)
                excluded.forEach { assistants.delete(it.id) }
                settings.deleteProvider(model.providerId)
                settings.saveRagConfig(previousRag)
                documents.forEach { dao.delete(it.id) }
            }
        }
    }

    @Test
    fun templateFieldsSurviveUiRestorationAndAppendToTheExistingDraft() {
        val initial = runBlocking { settings.promptTemplatesFlow.first() }
        val template = PromptTemplate(UUID.randomUUID().toString(), "Group template fixture", "", "Review {?topic}")
        val chatId = runBlocking { groups.createChat("Template draft fixture", listOf("member")) }
        try {
            runBlocking { settings.savePromptTemplates(listOf(template) + initial) }
            val restoration = StateRestorationTester(compose)
            restoration.setContent { MuseTheme { GroupChatDetailScreen(chatId, onBack = {}) } }
            waitForComposer("Template draft fixture")
            val draft = compose.onNode(hasSetTextAction() and !hasAnyAncestor(isDialog()))
            draft.performTextReplacement("Unsent draft")
            pickTool(R.string.native_chat_prompts)
            compose.onNodeWithText(template.name).performScrollTo().performClick()
            compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("release checklist")
            waitForText("Review release checklist")
            restoration.emulateSavedInstanceStateRestore()
            waitForText("Review release checklist")
            compose.onNodeWithText(label(R.string.prompt_template_draft_append)).performClick()
            draft.assertTextContains("Unsent draft\n\nReview release checklist")
            assertEquals(0, runBlocking { groups.countMessages(chatId) })
        } finally {
            runBlocking {
                groups.deleteChat(chatId)
                settings.savePromptTemplates(initial)
            }
        }
    }

    private fun waitForComposer(title: String) {
        val editor = compose.onNode(hasSetTextAction() and isEnabled() and !hasAnyAncestor(isDialog()))
        compose.waitUntil(10_000) { compose.onNodeWithText(title).isDisplayed() && editor.isDisplayed() }
    }

    private fun pickTool(resource: Int) {
        compose.onNodeWithContentDescription(label(R.string.chat_tools_cd)).performClick()
        compose.onNode(hasText(label(resource)) and hasClickAction() and hasAnyAncestor(isDialog()))
            .performScrollTo().assertIsDisplayed().performClick()
    }

    private fun waitForText(text: String) {
        val node = compose.onNodeWithText(text)
        compose.waitUntil(10_000) { node.isDisplayed() }
    }

    private fun label(resource: Int) = context.getString(resource)
}
