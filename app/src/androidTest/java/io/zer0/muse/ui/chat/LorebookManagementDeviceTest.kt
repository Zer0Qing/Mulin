package io.zer0.muse.ui.chat

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.lorebook.LorebookDao
import io.zer0.muse.data.lorebook.LorebookEntity
import io.zer0.muse.data.lorebook.LorebookRepository
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.ui.screen.LorebookScreen
import io.zer0.muse.ui.theme.MuseTheme
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class LorebookManagementDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun listAndWritesCanBeRetriedWithoutDiscardingChanges() {
        val database = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        try {
            val dao = database.lorebookDao()
            val failRead = AtomicBoolean(true)
            val failSave = AtomicBoolean(true)
            val failDelete = AtomicBoolean(true)
            val repository = LorebookRepository(object : LorebookDao by dao {
                override fun observeAll() = flow {
                    if (failRead.getAndSet(false)) throw IOException("Fixture load failure")
                    emitAll(dao.observeAll())
                }

                override suspend fun saveIfCurrent(original: LorebookEntity?, entry: LorebookEntity, generation: Long): Boolean {
                    if (failSave.getAndSet(false)) throw IOException("Fixture write failure")
                    return dao.saveIfCurrent(original, entry, generation)
                }

                override suspend fun deleteIfCurrent(original: LorebookEntity, generation: Long): Boolean {
                    if (failDelete.getAndSet(false)) throw IOException("Fixture delete failure")
                    return dao.deleteIfCurrent(original, generation)
                }
            })
            val restoration = StateRestorationTester(compose)
            restoration.setContent { MuseTheme { LorebookScreen({}, repository) } }
            await(R.string.lorebook_load_failed)
            click(R.string.common_retry)
            await(R.string.lorebook_empty_title)
            click(R.string.lorebook_new_cd)
            click(R.string.common_save)
            await(R.string.lorebook_content_required)
            field(0).performTextReplacement("Harbor fixture")
            field(1).performTextReplacement("harbor，wharf\npier")
            field(2).performTextReplacement("Quiet water")
            click(R.string.common_save)
            await(R.string.lorebook_save_failed)
            assertTrue(runBlocking { dao.getAll().isEmpty() })
            restoration.emulateSavedInstanceStateRestore()
            compose.onNode(hasSetTextAction() and hasText("Quiet water")).assertIsDisplayed()
            click(R.string.common_save)
            compose.waitUntil(10_000) { runBlocking { dao.getAll().size == 1 } }
            val entry = runBlocking { dao.getAll().single() }
            assertEquals(listOf("harbor", "wharf", "pier"), LorebookRepository.parseKeywords(entry.keywordsJson))
            val toggle = context.getString(R.string.lorebook_entry_switch, entry.name)
            val more = context.getString(R.string.lorebook_entry_actions, entry.name)
            compose.onNodeWithContentDescription(toggle).performClick()
            compose.waitUntil(10_000) { runBlocking { !dao.getAll().single().enabled } }
            compose.onNodeWithContentDescription(more).performClick()
            click(R.string.common_delete)
            click(R.string.common_delete)
            await(R.string.lorebook_delete_failed)
            assertEquals(1, runBlocking { dao.getAll().size })
            click(R.string.common_delete)
            await(R.string.lorebook_empty_title)
            assertTrue(runBlocking { dao.getAll().isEmpty() })
        } finally {
            database.close()
        }
    }

    @Test
    fun bindingFromTheLibraryChangesOnlyTheSelectedAssistantsMatchingRequests() {
        val koin = GlobalContext.get()
        val db = koin.get<MuseDb>()
        val dao = db.lorebookDao()
        val assistants = koin.get<AssistantRepository>()
        val settings = koin.get<SettingsRepository>()
        val viewModel = koin.get<ChatViewModel>()
        val previous = viewModel.snapshot.currentSessionId
        val prefix = UUID.randomUUID().toString()
        val bound = "$prefix-bound"
        val unbound = "$prefix-unbound"
        val boundChat = "$prefix-bound-chat"
        val unboundChat = "$prefix-unbound-chat"
        val providerId = "$prefix-provider"
        val model = Model(id = "lorebook-fixture", providerId = providerId)
        val assistantName = "AA Lorebook fixture " + prefix.take(8)
        val entry = LorebookEntity(
            "$prefix-entry", "AA Lorebook entry " + prefix.take(8),
            keywordsJson = LorebookRepository.encodeKeywords(listOf("C++")),
            content = "The fixture library is painted bright orange.",
            priority = Int.MAX_VALUE,
            wholeWord = true,
        )
        val showChat = mutableStateOf(false)

        try {
            ChatReplyTestServer(List(8) { "Fixture answer" }).use { server ->
                runBlocking {
                    settings.upsertProvider(ProviderConfig(
                        id = providerId,
                        displayName = "Lorebook fixture",
                        type = ProviderType.OPENAI,
                        baseUrl = server.baseUrl,
                        apiKey = "fixture",
                        models = listOf(model),
                    ))
                    dao.upsert(entry)
                    assistants.upsert(AssistantEntity(bound, assistantName))
                    assistants.upsert(AssistantEntity(unbound, "Other lorebook fixture"))
                    listOf(boundChat to bound, unboundChat to unbound).forEach { (id, assistantId) ->
                        settings.saveSessionProviderOverride(id, providerId)
                        settings.saveSessionModelOverride(id, model.id)
                        db.sessionDao().insert(SessionEntity(id, "Lorebook fixture chat", 1, 1, assistantId = assistantId))
                    }
                }
                compose.setContent {
                    MuseTheme {
                        if (showChat.value) ChatScreen(onOpenProviderSettings = {}, viewModel = viewModel)
                        else LorebookScreen(onBack = {})
                    }
                }
                await(R.string.lorebook_activation_help)
                click(R.string.lorebook_bind_assistant)
                awaitText(assistantName)
                clickText(assistantName)
                awaitText(entry.name)
                clickText(entry.name)
                click(R.string.common_save)
                compose.waitUntil(10_000) {
                    runBlocking { assistants.getById(bound)?.let(assistants::parseLorebookIds) } == listOf(entry.id)
                }
                assertTrue(runBlocking { assistants.getById(unbound)?.let(assistants::parseLorebookIds).orEmpty().isEmpty() })
                compose.runOnIdle { showChat.value = true }

                fun send(session: String, question: String): String {
                    compose.runOnIdle { viewModel.switchSession(session) }
                    compose.waitUntil(15_000) {
                        effectiveChatSessionId(viewModel.snapshot) == session && !viewModel.snapshot.isSwitchingSession
                    }
                    compose.runOnIdle { viewModel.updateInput(question) }
                    compose.onNodeWithContentDescription(label(R.string.action_send)).performClick()
                    compose.waitUntil(15_000) { server.requests.any { it.contains(question) } && !viewModel.snapshot.isStreaming }
                    return server.requests.first { it.contains(question) }
                }
                assertFalse(send(unboundChat, "Unbound assistant asks about C++!").contains(entry.content))
                assertTrue(send(boundChat, "Bound assistant asks about C++!").contains(entry.content))
                assertFalse(send(boundChat, "A later question only mentions XC++.").contains(entry.content))
            }
        } finally {
            compose.runOnIdle { previous?.let(viewModel::switchSession) }
            runBlocking {
                listOf(boundChat, unboundChat).forEach { id ->
                    settings.saveSessionModelOverride(id, null)
                    settings.saveSessionProviderOverride(id, null)
                    db.messageDao().deleteBySession(id)
                    db.sessionDao().deleteById(id)
                }
                settings.deleteProvider(providerId)
                dao.deleteById(entry.id)
                assistants.delete(bound)
                assistants.delete(unbound)
            }
        }
    }

    private fun field(index: Int) = compose.onAllNodes(hasSetTextAction())[index]
    private fun label(resource: Int) = context.getString(resource)
    private fun await(resource: Int) = awaitText(label(resource))
    private fun awaitText(text: String) = compose.waitUntil(10_000) {
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    }
    private fun click(resource: Int) = clickText(label(resource))
    private fun clickText(text: String) = compose.onNode(hasClickAction() and hasText(text)).performClick()
}
