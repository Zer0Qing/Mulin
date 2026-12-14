package io.zer0.muse.channel

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.ui.channel.ChannelHubScreen
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ChannelHubBotScopeDeviceTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun selectingBotsFiltersAccountCardsWithoutWritingTheirAssignments() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dependencies = GlobalContext.get()
        val assistants = dependencies.get<AssistantRepository>()
        val manager = dependencies.get<ChannelManager>()
        val suffix = UUID.randomUUID().toString().take(8)
        val first = AssistantEntity(id = "fixture-a-$suffix", name = "小聆 · $suffix")
        val second = AssistantEntity(id = "fixture-b-$suffix", name = "BOT B · $suffix")
        val firstQq =
            ChannelConfig("fixture-qq-a-$suffix", ChannelPlatform.QQ, name = "QQ A · $suffix", enabled = false, assistantId = first.id)
        val firstWechat =
            ChannelConfig(
                "fixture-wechat-a-$suffix",
                ChannelPlatform.WECLAW,
                name = "ClawBot A · $suffix",
                enabled = false,
                assistantId = first.id,
            )
        val secondQq =
            ChannelConfig("fixture-qq-b-$suffix", ChannelPlatform.QQ, name = "QQ B · $suffix", enabled = false, assistantId = second.id)
        val fixtures = listOf(firstQq, firstWechat, secondQq)
        try {
            val bindingSnapshot = runBlocking {
                manager.refresh()
                assistants.upsert(first)
                assistants.upsert(second)
                fixtures.forEach { manager.upsert(it) }
                manager.channels.value.filter { config -> fixtures.any { it.id == config.id } }
            }
            compose.setContent {
                MuseTheme {
                    ChannelHubScreen(onBack = {}, onOpenConversations = {}, onOpenChat = { _, _ -> })
                }
            }

            selectBot(first.name)
            compose.onNodeWithText(firstQq.name).assertIsDisplayed()
            compose.onNodeWithText(firstWechat.name).assertIsDisplayed()
            compose.onNodeWithText(secondQq.name).assertDoesNotExist()
            screenshot(context, "channel-center-bot-a.png")

            selectBot(second.name)
            compose.onNodeWithText(secondQq.name).assertIsDisplayed()
            compose.onNodeWithText(firstQq.name).assertDoesNotExist()
            compose.onNodeWithText(firstWechat.name).assertDoesNotExist()
            screenshot(context, "channel-center-bot-b.png")

            selectBot(first.name)
            compose.onNodeWithText(firstQq.name).assertIsDisplayed()
            val saved = runBlocking {
                manager.refresh()
                manager.channels.value.filter { config -> fixtures.any { it.id == config.id } }
            }
            assertEquals(bindingSnapshot, saved)
        } finally {
            runBlocking {
                fixtures.forEach { manager.remove(it.id) }
                assistants.delete(first.id)
                assistants.delete(second.id)
            }
        }
    }

    @Test
    fun selectedAssistantWithNoChannelsCanOpenPlatformSelection() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val assistants = GlobalContext.get().get<AssistantRepository>()
        val suffix = UUID.randomUUID().toString().take(8)
        val assistant = AssistantEntity(id = "fixture-empty-$suffix", name = "Empty BOT · $suffix")
        try {
            runBlocking { assistants.upsert(assistant) }
            compose.setContent {
                MuseTheme {
                    ChannelHubScreen(onBack = {}, onOpenConversations = {}, onOpenChat = { _, _ -> })
                }
            }
            selectBot(assistant.name)
            compose.onNodeWithText(context.getString(R.string.channel_empty_title)).assertIsDisplayed()
            compose.onNodeWithText(context.getString(R.string.channel_empty_subtitle)).assertDoesNotExist()
            compose.onNode(hasClickAction() and hasText(context.getString(R.string.channel_hub_add_action))).performClick()
            compose.onNodeWithText(context.getString(R.string.channel_wizard_step1_title)).assertIsDisplayed()
        } finally {
            runBlocking { assistants.delete(assistant.id) }
        }
    }

    private fun selectBot(name: String) {
        compose.onNodeWithTag("channel_bot_selector").performClick()
        compose.waitUntil(8_000L) { compose.onAllNodesWithText(name).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(name).performClick()
        compose.waitForIdle()
    }

    private fun screenshot(context: Context, name: String) {
        context.cacheDir.resolve(name).outputStream().use { output ->
            check(compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, output))
        }
    }
}
