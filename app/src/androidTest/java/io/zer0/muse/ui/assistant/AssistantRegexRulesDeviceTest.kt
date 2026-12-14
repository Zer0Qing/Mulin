package io.zer0.muse.ui.assistant

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.MessageRole
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRegex
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.transformer.RegexTransformer
import io.zer0.muse.ui.chat.ChatScreen
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.chat.effectiveChatSessionId
import io.zer0.muse.ui.settings.SETTINGS_SCROLL_CONTAINER_TAG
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
class AssistantRegexRulesDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val repo get() = GlobalContext.get().get<AssistantRepository>()

    @Before
    fun setUp() = compose.runOnUiThread { compose.activity.enableEdgeToEdge() }

    @Test
    fun previewsValidGroupsAndWaitsForExplicitSaveAndDelete() {
        val assistant = AssistantEntity(UUID.randomUUID().toString(), "Regex editor fixture")
        runBlocking { repo.upsert(assistant) }
        try {
            compose.setContent { MuseTheme { AssistantAdvancedPage(assistant.id, onBack = {}) } }
            awaitLabel(label(R.string.assistant_detail_custom_headers_label))
            val add = label(R.string.assistant_detail_regex_add)
            compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToNode(hasText(add))
            compose.onNodeWithText(add).performClick()
            val name = "Rule for preview"
            field(0).performTextReplacement(name)
            field(1).performTextReplacement("(foo)")
            field(2).performTextReplacement("\$2")
            dialog(R.string.common_save).assertIsNotEnabled()
            field(2).performTextReplacement("[\$1]")

            dialog(R.string.assistant_regex_open_preview).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
            awaitLabel(label(R.string.assistant_regex_sample))
            field(0).performTextReplacement("foo then foo")
            dialog(R.string.assistant_regex_run_preview).performClick()
            awaitLabel("[foo] then [foo]")
            assertTrue(readRules(assistant.id).isEmpty())
            dialog(R.string.action_back).performClick()
            awaitLabel(label(R.string.assistant_detail_regex_replace_label))
            dialog(R.string.common_save).performClick()
            awaitLabel(name)
            assertEquals("[\$1]", readRules(assistant.id).single().replaceString)

            val toggle = compose.onNodeWithContentDescription(context.getString(R.string.assistant_regex_toggle, name))
            toggle.performScrollTo().assertIsOn().performClick()
            compose.waitUntil(10_000) { readRules(assistant.id).singleOrNull()?.enabled == false }
            toggle.assertIsOff()
            val more = compose.onNodeWithContentDescription(context.getString(R.string.assistant_regex_more, name))
            fun askForDeletion() {
                more.performClick()
                compose.onNodeWithText(label(R.string.common_delete)).performClick()
                awaitLabel(label(R.string.assistant_regex_delete_title))
            }
            askForDeletion()
            dialog(R.string.common_cancel).performClick()
            assertEquals(name, readRules(assistant.id).single().name)
            askForDeletion()
            dialog(R.string.common_delete).performClick()
            compose.waitUntil(10_000) { readRules(assistant.id).isEmpty() }
        } finally {
            runBlocking { repo.delete(assistant.id) }
        }
    }

    @Test
    fun actualChatShowsOnlyItsOwnAssistantRuleAndKeepsStoredText() {
        val koin = GlobalContext.get()
        val db = koin.get<MuseDb>()
        val viewModel = koin.get<ChatViewModel>()
        val previous = viewModel.snapshot.currentSessionId
        val visual = AssistantRegex(findRegex = "raw regex fixture", replaceString = "visible regex fixture", visualOnly = true)
        val active =
            AssistantEntity(
                UUID.randomUUID().toString(),
                "Regex active fixture",
                regexRulesJson = RegexTransformer.serializeRules(listOf(visual)),
            )
        val plain = AssistantEntity(UUID.randomUUID().toString(), "Regex plain fixture")
        val first = SessionEntity(UUID.randomUUID().toString(), "Regex display chat", 1, 1, assistantId = active.id)
        val second = SessionEntity(UUID.randomUUID().toString(), "Regex plain chat", 1, 1, assistantId = plain.id)
        val raw = "raw regex fixture"
        val firstMessage = MessageEntity(UUID.randomUUID().toString(), first.id, MessageRole.ASSISTANT.name, raw, createdAt = 2, seq = 2)
        val secondMessage = MessageEntity(UUID.randomUUID().toString(), second.id, MessageRole.ASSISTANT.name, raw, createdAt = 2, seq = 2)
        runBlocking {
            repo.upsert(active)
            repo.upsert(plain)
            db.sessionDao().insert(first)
            db.sessionDao().insert(second)
            listOf(first, second).forEach { session ->
                db.messageDao().upsert(
                    MessageEntity(
                        UUID.randomUUID().toString(),
                        session.id,
                        MessageRole.USER.name,
                        "Regex fixture question",
                        createdAt = 1,
                        seq = 1,
                    ),
                )
            }
            db.messageDao().upsert(firstMessage)
            db.messageDao().upsert(secondMessage)
        }
        fun open(session: SessionEntity) {
            compose.runOnIdle { viewModel.switchSession(session.id) }
            compose.waitUntil(10_000) {
                effectiveChatSessionId(viewModel.snapshot) == session.id && viewModel.snapshot.currentAssistant?.id == session.assistantId
            }
        }
        try {
            compose.setContent { MuseTheme { ChatScreen(onOpenProviderSettings = {}, viewModel = viewModel) } }
            open(first)
            awaitLabel(visual.replaceString)
            compose.onNodeWithText(visual.replaceString, useUnmergedTree = true).assertIsDisplayed()
            assertEquals(raw, runBlocking { db.messageDao().getById(first.id, firstMessage.id)?.content })
            open(second)
            awaitLabel(raw)
            compose.onNodeWithText(raw, useUnmergedTree = true).assertIsDisplayed()
            compose.onNodeWithText(visual.replaceString, useUnmergedTree = true).assertDoesNotExist()
            open(first)
            awaitLabel(visual.replaceString)
        } finally {
            compose.runOnIdle { previous?.let(viewModel::switchSession) }
            runBlocking {
                listOf(first, second).forEach {
                    db.messageDao().deleteBySession(it.id)
                    db.sessionDao().deleteById(it.id)
                }
                repo.delete(active.id)
                repo.delete(plain.id)
            }
        }
    }

    private fun awaitLabel(text: String) =
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }

    private fun dialog(id: Int) = compose.onNode(hasText(label(id)) and hasAnyAncestor(isDialog()))

    private fun field(index: Int) = compose.onAllNodes(hasSetTextAction() and hasAnyAncestor(isDialog()))[index]

    private fun label(id: Int) = context.getString(id)

    private fun readRules(assistantId: String) = runBlocking { RegexTransformer.parseRules(requireNotNull(repo.getById(assistantId))) }
}
