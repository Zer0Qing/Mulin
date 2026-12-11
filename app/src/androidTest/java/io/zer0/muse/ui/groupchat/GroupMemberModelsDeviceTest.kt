package io.zer0.muse.ui.groupchat

import android.content.Context
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelReference
import io.zer0.ai.core.ProviderConfig
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.groupchat.GroupChatRepository
import io.zer0.muse.ui.common.feedback.MUSE_DIALOG_CARD_TAG
import io.zer0.muse.ui.theme.MuseTheme
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class GroupMemberModelsDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val groups get() = GlobalContext.get().get<GroupChatRepository>()
    private val assistants get() = GlobalContext.get().get<AssistantRepository>()
    private val settings get() = GlobalContext.get().get<SettingsRepository>()

    @Test
    fun onlyCurrentMembersCanSaveAPairAndBrowsingOrFailedSavingLeavesTheBindingAlone() {
        val suffix = UUID.randomUUID().toString()
        val sharedModelId = "shared-chat-$suffix"
        val first = provider("alpha-$suffix", "Provider Alpha", sharedModelId, "Alpha model")
        val second = provider("beta-$suffix", "Provider Beta", sharedModelId, "Beta model")
        val member = AssistantEntity("member-$suffix", "Review member", providerId = first.id, modelId = sharedModelId)
        val outsider = AssistantEntity("outside-$suffix", "Outside assistant")
        val disabled = AssistantEntity("disabled-$suffix", "Inactive member", enabled = false)
        val name = "Model selection fixture"
        val groupId = runBlocking { groups.createChat(name, listOf(member.id, disabled.id)) }
        try {
            runBlocking {
                listOf(first, second).forEach { settings.upsertProvider(it) }
                listOf(member, outsider, disabled).forEach { assistants.upsert(it) }
                val draft = ModelReference(second.id, sharedModelId)
                val generation = ProcessWriteGate.generation
                assertFalse(groups.setMemberModel(groupId, outsider.id, draft, generation))
                assertFalse(groups.setMemberModel(groupId, disabled.id, draft, generation))
                assertFalse(groups.setMemberModel(groupId, member.id, draft, generation - 1))
            }
            compose.setContent { MuseTheme { GroupChatDetailScreen(groupId, onBack = {}) } }
            waitForText(name)
            openModels()
            waitForText(member.name)
            compose.onNodeWithText(outsider.name).assertDoesNotExist()
            compose.onNodeWithText(disabled.name).assertDoesNotExist()
            waitForText(label(R.string.live_model_label, first.displayName, first.models.single().name))
            compose.onNodeWithText(member.name).performClick()
            val secondLabel = label(R.string.model_switch_default, second.models.single().name)
            chooseProvider(second)
            assertEquals(first.id, runBlocking { assistants.getById(member.id)?.providerId })
            compose.onNodeWithText(label(R.string.model_switch_refresh)).assertDoesNotExist()
            clickDialog(R.string.common_close)
            waitForText(label(R.string.groupchat_edit_provider_title))
            assertEquals(first.id, runBlocking { assistants.getById(member.id)?.providerId })

            compose.onNodeWithText(member.name).performClick()
            chooseProvider(second)
            compose.onNodeWithText(secondLabel).performScrollTo().performClick()
            waitForText(label(R.string.groupchat_model_assistant_scope))
            waitForText(label(R.string.live_model_label, second.displayName, second.models.single().name))
            runBlocking { assistants.update(member.id) { it.copy(systemPrompt = "Independent edit") } }
            assertTrue(ProcessWriteGate.begin())
            try {
                clickDialog(R.string.common_save)
                waitForText(label(R.string.common_save_failed))
                assertEquals(first.id, runBlocking { assistants.getById(member.id)?.providerId })
            } finally {
                ProcessWriteGate.end()
            }
            clickDialog(R.string.common_retry)
            waitForNoText(label(R.string.groupchat_model_assistant_scope))
            val saved = runBlocking { requireNotNull(assistants.getById(member.id)) }
            assertEquals(second.id, saved.providerId)
            assertEquals(sharedModelId, saved.modelId)
            assertEquals("Independent edit", saved.systemPrompt)

            openModels()
            waitForText(label(R.string.live_model_label, second.displayName, second.models.single().name))
            compose.onNodeWithText(member.name).performClick()
            compose.onNodeWithText(label(R.string.groupchat_model_use_global)).performScrollTo().performClick()
            waitForText(label(R.string.groupchat_model_assistant_scope))
            clickDialog(R.string.common_save)
            waitForNoText(label(R.string.groupchat_model_assistant_scope))
            runBlocking {
                val following = requireNotNull(assistants.getById(member.id))
                assertNull(following.providerId)
                assertNull(following.modelId)
                assertTrue(groups.updateChat(groupId, memberIds = listOf(outsider.id)))
                assertFalse(groups.setMemberModel(groupId, member.id, ModelReference(first.id, sharedModelId), ProcessWriteGate.generation))
            }
        } finally {
            runBlocking {
                groups.deleteChat(groupId)
                listOf(member, outsider, disabled).forEach { assistants.delete(it.id) }
                settings.deleteProvider(first.id)
                settings.deleteProvider(second.id)
            }
        }
    }

    private fun openModels() {
        compose.onNodeWithContentDescription(label(R.string.chat_top_menu_cd)).performClick()
        compose.onNodeWithText(label(R.string.groupchat_edit_provider)).performClick()
    }

    private fun chooseProvider(provider: ProviderConfig) {
        compose.onNodeWithText(provider.displayName).performScrollTo().performClick()
        val modelLabel = label(R.string.model_switch_default, provider.models.single().name)
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(modelLabel)).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun provider(id: String, name: String, modelId: String, modelName: String) =
        ProviderConfig(id, name, models = listOf(Model(modelId, modelName, id)))

    private fun label(id: Int, vararg args: String): String = context.getString(id, *args)

    private fun clickDialog(id: Int) {
        val inDialog = hasAnyAncestor(hasTestTag(MUSE_DIALOG_CARD_TAG))
        compose.onNode(hasText(label(id)) and hasClickAction() and inDialog)
            .assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun waitForText(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(text).assertIsDisplayed()
    }

    private fun waitForNoText(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isEmpty() }
    }
}
