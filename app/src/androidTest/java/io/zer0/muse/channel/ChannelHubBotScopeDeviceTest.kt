package io.zer0.muse.channel

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantDao
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.assistant.openingOwner
import io.zer0.muse.data.channelChoice
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.settings.ChannelSettingsScreen
import io.zer0.muse.ui.theme.MuseTheme
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.compose.KoinIsolatedContext
import org.koin.core.context.GlobalContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module

@RunWith(AndroidJUnit4::class)
class ChannelHubBotScopeDeviceTest {
    // Queue frame work on the test scheduler instead of resuming layout inline on a Room or settings worker.
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(effectContext = StandardTestDispatcher())

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val isolated = object : ContextWrapper(context) {
        private val directory = createTempDirectory(context.cacheDir.toPath(), "channel-hub-").toFile()
        override fun getFilesDir(): File = directory
        override fun getApplicationContext(): Context = this
    }
    private val db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
    private val dao = db.assistantDao()
    private val dependencies = GlobalContext.get()
    private val settings = SettingsRepository(isolated, dependencies.get())
    private val slowWrite = CompletableDeferred<Unit>()
    private val releaseWrite = CompletableDeferred<Unit>()
    private var delayId: String? = null
    private val assistants = AssistantRepository(object : AssistantDao by dao {
        override suspend fun getById(id: String): AssistantEntity? {
            if (id == delayId) {
                slowWrite.complete(Unit)
                releaseWrite.await()
                error("synthetic check failure")
            }
            return dao.getById(id)
        }
    }, isolated, settings)
    private val manager = ChannelManager(isolated, emptyMap())
    private val services = koinApplication {
        modules(module {
            single { settings }
            single { assistants }
            single { manager }
            single { dependencies.get<WeClawReceiver>() }
            single { dependencies.get<TelegramReceiver>() }
            single { dependencies.get<DingtalkReceiver>() }
            single { dependencies.get<QqReceiver>() }
            single { dependencies.get<FeishuReceiver>() }
        })
    }
    private val first = AssistantEntity(id = "a", name = "读书助手", sortIndex = 1, createdAt = 10)
    private val second = AssistantEntity(id = "b", name = "日程助手", sortIndex = 2, createdAt = 20)
    private val firstQq = ChannelConfig("qq-a", ChannelPlatform.QQ, name = "读书会", enabled = false, assistantId = first.id)
    private val firstWechat = ChannelConfig("wechat-a", ChannelPlatform.WECLAW, name = "阅读笔记", enabled = false, assistantId = first.id)
    private val secondQq = ChannelConfig("qq-b", ChannelPlatform.QQ, name = "日程提醒", enabled = false, assistantId = second.id)
    private val restoration = StateRestorationTester(compose)
    private var source by mutableStateOf<String?>(null)
    private var visible by mutableStateOf(true)
    private var openedManagement = false

    @After fun close() {
        compose.runOnIdle { visible = false }
        compose.waitForIdle()
        services.close()
        settings.shutdown()
        db.close()
    }

    @Test
    fun selectingBotsFiltersAccountCardsWithoutWritingTheirAssignments() {
        val bindingSnapshot = runBlocking {
            dao.insertAll(listOf(first, second))
            settings.saveDefaultAssistantId(second.id)
            listOf(firstQq, firstWechat, secondQq).forEach { manager.upsert(it) }
            manager.channels.value
        }
        show()
        awaitText(secondQq.name)
        selector().assert(hasText(second.name))
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNodeWithText(firstQq.name).assertDoesNotExist()
        assertNull(lastChoice())
        screenshot("channel-center-default.png")

        selector().performClick()
        compose.waitUntil(8_000) { option(second.name).isDisplayed() }
        option(second.name).assertIsSelected()
        screenshot("channel-center-switch.png", dialog = true)
        compose.onNodeWithContentDescription(label(R.string.common_close)).performClick()
        awaitClosed()
        selector().assert(hasText(second.name))
        assertNull(lastChoice())

        selectBot(first.name)
        compose.onNodeWithText(firstQq.name).assertIsDisplayed()
        compose.onNodeWithText(firstWechat.name).assertIsDisplayed()
        compose.onNodeWithText(secondQq.name).assertDoesNotExist()
        screenshot("channel-center-bot-a.png")
        reopen()
        awaitText(firstQq.name)
        restoration.emulateSavedInstanceStateRestore()
        awaitText(firstQq.name)
        screenshot("channel-center-restored.png")

        compose.runOnIdle { source = second.id }
        awaitText(secondQq.name)
        selector().assert(hasText(second.name))
        assertEquals(first.openingOwner.channelChoice, lastChoice())
        screenshot("channel-center-directed.png")
        compose.runOnIdle { source = null }
        awaitText(firstQq.name)
        selectBot(second.name)
        compose.onNodeWithText(secondQq.name).assertIsDisplayed()
        compose.onNodeWithText(firstQq.name).assertDoesNotExist()
        compose.onNodeWithText(firstWechat.name).assertDoesNotExist()
        screenshot("channel-center-bot-b.png")

        selectBot(first.name)
        compose.onNodeWithText(firstQq.name).assertIsDisplayed()
        compose.waitUntil(8_000) { lastChoice() == first.openingOwner.channelChoice }
        val saved = runBlocking {
            manager.refresh()
            assertEquals(second.id, settings.getDefaultAssistantId())
            manager.channels.value
        }
        assertEquals(bindingSnapshot, saved)
    }

    @Test
    fun selectedAssistantWithNoChannelsCanOpenPlatformSelection() {
        runBlocking { dao.upsert(first) }
        show()
        awaitText(label(R.string.channel_empty_title))
        selector().assert(hasText(first.name))
        compose.onNodeWithText(label(R.string.channel_empty_title)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.channel_empty_subtitle)).assertDoesNotExist()
        compose.onNode(hasClickAction() and hasText(label(R.string.channel_hub_add_action))).performClick()
        val firstStep = context.getString(R.string.ui106_channels_wizard_step, 1, label(R.string.channel_wizard_step1_title))
        awaitText(firstStep)
        compose.onNodeWithText(label(R.string.channel_wizard_title)).assertIsDisplayed()
        assertNull(lastChoice())
        runBlocking { dao.setEnabled(first.id, false) }
        awaitText(label(R.string.channel_hub_no_assistant))
        compose.onNodeWithText(firstStep).assertDoesNotExist()
        compose.onNodeWithTag("channel_bot_selector").assertDoesNotExist()
        screenshot("channel-center-no-assistant.png")
        compose.onNodeWithText(label(R.string.channel_hub_manage_assistants)).performClick()
        compose.runOnIdle { assertTrue(openedManagement) }
    }

    @Test
    fun duplicateNamesInvalidRoutesAndPendingChannelsStaySeparate() {
        val twin = second.copy(name = first.name)
        runBlocking {
            dao.insertAll(listOf(first, twin))
            manager.upsert(firstQq)
            manager.upsert(secondQq)
        }
        source = "missing"
        show()
        awaitText(label(R.string.settings141_scope_reselect))
        compose.onNodeWithText(firstQq.name).assertDoesNotExist()
        compose.onNodeWithText(secondQq.name).assertDoesNotExist()
        screenshot("channel-center-reselect.png")
        val twinLabel = context.getString(R.string.ux89_world_same_name, first.name, 2)
        selectBot(twinLabel)
        awaitText(secondQq.name)
        selector().assert(hasText(twinLabel))
        compose.waitUntil(8_000) { lastChoice() == twin.openingOwner.channelChoice }
        compose.runOnIdle { source = null }
        awaitText(secondQq.name)
        runBlocking { dao.upsert(twin.copy(sortIndex = 0)) }
        selector().assert(hasText(twinLabel))
        screenshot("channel-center-twins.png")
        compose.onNodeWithContentDescription(label(R.string.channel_card_more_cd)).performScrollTo().performClick()
        compose.onNodeWithText(label(R.string.channel_card_edit_config)).performClick()
        awaitText(label(R.string.channel_config_tab_reply))
        runBlocking { dao.setEnabled(twin.id, false) }
        awaitText(firstQq.name)
        compose.onNodeWithText(label(R.string.channel_config_tab_reply)).assertDoesNotExist()
        compose.onNodeWithText(secondQq.name).assertDoesNotExist()
        screenshot("channel-center-disabled.png")
        selectBot(label(R.string.channel_owner_pending))
        awaitText(secondQq.name)
        screenshot("channel-center-pending.png")
        runBlocking { dao.deleteById(twin.id) }
        reopen()
        awaitText(firstQq.name)
        runBlocking { dao.upsert(twin.copy(createdAt = 30)) }
        reopen()
        awaitText(firstQq.name)
        assertEquals(twin.openingOwner.channelChoice, lastChoice())
    }

    @Test
    fun retainedEntryCannotOperateAReplacementWithTheSameId() {
        runBlocking {
            dao.insertAll(listOf(first, second))
            manager.upsert(firstQq)
            manager.upsert(secondQq)
        }
        source = second.id
        show()
        awaitText(secondQq.name)
        val replacement = second.copy(createdAt = 99)
        runBlocking {
            dao.deleteById(second.id)
            dao.upsert(replacement)
        }
        awaitText(label(R.string.settings141_scope_reselect))
        restoration.emulateSavedInstanceStateRestore()
        awaitText(label(R.string.settings141_scope_reselect))
        reopen()
        awaitText(label(R.string.settings141_scope_reselect))
        compose.onNodeWithText(secondQq.name).assertDoesNotExist()
        assertNull(lastChoice())
        selectBot(second.name)
        awaitText(secondQq.name)
        compose.waitUntil(8_000) { lastChoice() == replacement.openingOwner.channelChoice }
        compose.runOnIdle { source = first.id }
        awaitText(label(R.string.settings141_scope_reselect))
        compose.onNodeWithText(firstQq.name).assertDoesNotExist()
    }

    @Test
    fun immediatelyReopeningDuringSlowWritesOnlyExposesTheLastChoice() {
        val third = second.copy(id = "c", name = "旅行助手", createdAt = 30)
        val thirdQq = secondQq.copy(id = "qq-c", name = "行程记录", assistantId = third.id)
        runBlocking {
            dao.insertAll(listOf(first, second, third))
            listOf(firstQq, secondQq, thirdQq).forEach { manager.upsert(it) }
            settings.saveDefaultAssistantId(second.id)
        }
        show()
        awaitText(secondQq.name)
        selectBot(first.name)
        compose.waitUntil(8_000) { lastChoice() == first.openingOwner.channelChoice }
        compose.runOnIdle { delayId = second.id }
        try {
            selectBot(second.name)
            compose.waitUntil(8_000) { slowWrite.isCompleted }
            selectBot(third.name)
            reopen()
            awaitText(thirdQq.name)
            selector().assert(hasText(third.name))
            compose.onNodeWithText(firstQq.name).assertDoesNotExist()
            compose.onNodeWithText(secondQq.name).assertDoesNotExist()
            assertEquals(first.openingOwner.channelChoice, lastChoice())
        } finally {
            releaseWrite.complete(Unit)
        }
        compose.waitUntil(8_000) { lastChoice() == third.openingOwner.channelChoice }
        selector().assert(hasText(third.name))
        assertEquals(second.id, runBlocking { settings.getDefaultAssistantId() })
    }

    @Test fun inactiveSelectionDoesNotReportFailureOnTheFallbackAssistant() {
        verifyChoiceFailure(disableBeforeFailure = true)
    }

    @Test fun activeSelectionStillReportsItsOwnFailure() {
        verifyChoiceFailure(disableBeforeFailure = false)
    }

    private fun verifyChoiceFailure(disableBeforeFailure: Boolean) {
        runBlocking {
            dao.insertAll(listOf(first, second))
            manager.upsert(firstQq)
            manager.upsert(secondQq)
            settings.saveDefaultAssistantId(first.id)
        }
        delayId = second.id
        show()
        awaitText(firstQq.name)
        try {
            selectBot(second.name)
            compose.waitUntil(8_000) { slowWrite.isCompleted }
            awaitText(secondQq.name)
            if (disableBeforeFailure) {
                runBlocking { dao.setEnabled(second.id, false) }
                awaitText(firstQq.name)
                selector().assert(hasText(first.name))
            }
            MuseToast.show("sentinel")
            releaseWrite.complete(Unit)
            compose.waitUntil(8_000) { runBlocking { settings.channelHubView.first().lastChoice == null } }
            compose.waitForIdle()
            val expected = if (disableBeforeFailure) "sentinel" else label(R.string.settings_preference_save_failed)
            compose.runOnIdle { assertEquals(expected, MuseToast.message.value?.text) }
            assertNull(lastChoice())
        } finally {
            releaseWrite.complete(Unit)
            MuseToast.clear()
        }
    }

    private fun show() {
        restoration.setContent {
            if (visible) {
                KoinIsolatedContext(services) {
                    MuseTheme {
                        ChannelSettingsScreen(
                            onBack = { visible = false },
                            onOpenAssistants = { openedManagement = true },
                            initialAssistantId = source,
                            initialAssistantCreatedAt = second.createdAt.takeIf { source == second.id },
                            onOpenWebAccess = {},
                            onOpenConnectors = {},
                        )
                    }
                }
            }
        }
    }

    private fun reopen() {
        compose.runOnIdle { visible = false }
        compose.waitForIdle()
        compose.runOnIdle { visible = true }
    }

    private fun lastChoice() = runBlocking { settings.channelHubPreferences.first().lastChoice }
    private fun label(id: Int) = context.getString(id)
    private fun selector() = compose.onNodeWithTag("channel_bot_selector").assertIsDisplayed()
    private fun option(name: String) = compose.onNode(hasText(name) and hasAnyAncestor(isDialog()))

    private fun awaitText(name: String) {
        compose.waitUntil(8_000) { compose.onNodeWithText(name).isDisplayed() }
        compose.onNodeWithText(name).assertIsDisplayed()
    }

    private fun awaitClosed() {
        compose.waitUntil(8_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
    }

    private fun selectBot(name: String) {
        selector().performClick()
        compose.waitUntil(8_000) { option(name).isDisplayed() }
        option(name).assertIsDisplayed().performClick()
        awaitClosed()
    }

    private fun screenshot(name: String, dialog: Boolean = false) {
        val root = if (dialog) compose.onNode(isDialog()) else compose.onRoot()
        context.cacheDir.resolve(name).outputStream().use { output ->
            check(root.captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, output))
        }
    }
}
