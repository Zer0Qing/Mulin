package io.zer0.muse.ui.settings

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.unit.Density
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.tools.SessionPermissionMode
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.ui.theme.PluginSkinSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-w320dp-h680dp-mdpi")
class Settings141ChatPageComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val prefs = MutableStateFlow(
        ChatPreferences(
            showProcess = true,
            showModelName = true,
            showReasoning = true,
            showMoodBlock = true,
            showToolCallDetails = true,
            showProcessResults = true,
            showReasoningReceipt = true,
            groupShowMoodBlock = false,
            groupShowReasoning = false,
            showTimestamp = false,
            use24Hour = false,
            carryOverEnabled = false,
            forceReasoning = false,
            generativeUiEnabled = false,
            preferCardOutput = true,
        ),
    )
    private val writes = mutableListOf<ChatPreferences>()
    private val routes = mutableListOf<String>()
    private val paste = MutableStateFlow(false)
    private val settings = mockk<SettingsRepository>()
    private val skinSource = mockk<PluginSkinSource>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val services = koinApplication {
        modules(
            module {
                single { settings }
                single { skinSource }
                single { scope }
            },
        )
    }

    @After
    fun close() {
        scope.cancel()
        services.close()
    }

    private fun render(target: SettingsSearchFocus? = null) {
        every { settings.chatPreferencesFlow } returns prefs
        every { settings.customTitlePromptFlow } returns flowOf(null)
        every { settings.pasteAsFileEnabledFlow } returns paste
        every { settings.pasteAsFileThresholdFlow } returns flowOf(4000)
        every { settings.notificationPolicyFlow } returns flowOf("when_unfocused")
        every { settings.defaultSessionPermissionModeFlow } returns flowOf(SessionPermissionMode.STRICT)
        every { settings.toolLoopMaxRoundsFlow } returns flowOf(50)
        every { settings.tokenEstimateEnabledFlow } returns flowOf(false)
        every { settings.sessionCacheSizeFlow } returns flowOf(8)
        every { skinSource.revisionFlow } returns flowOf(0)
        every { skinSource.listInstalledSkins(any()) } returns emptyList()
        coEvery { settings.updateChatPreferences(any()) } answers {
            val edit = firstArg<(ChatPreferences) -> ChatPreferences>()
            prefs.value = edit(prefs.value)
            writes.add(prefs.value)
        }
        coEvery { settings.savePasteAsFileEnabled(any()) } answers { paste.value = firstArg() }
        compose.setContent {
            KoinIsolatedContext(services) {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, 1.6f),
                    LocalSettingsSearchFocus provides target,
                ) {
                    MuseTheme(darkTheme = true) {
                        ChatSettingsPage(
                            onBack = {},
                            onOpenQuickActions = { routes.add("quick") },
                            onOpenToolsSettings = { routes.add("tools") },
                            onOpenSessionTerms = { routes.add("terms") },
                            onOpenStickers = { routes.add("stickers") },
                            onOpenChatAppearance = { routes.add("appearance") },
                            onOpenShareTemplate = { routes.add("share") },
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun text(id: Int) = compose.activity.getString(id)
    private fun node(id: Int) = compose.onNodeWithText(text(id))
    private fun reveal(id: Int) = node(id).performScrollTo().assertIsDisplayed()
    private fun section(key: String) {
        compose.onNodeWithTag(SETTINGS_SCROLL_CONTAINER_TAG).performScrollToKey(key)
    }

    @Test
    fun quietModeHidesOnlyEffectiveMetadataAndRestoresSavedChoices() {
        render()
        val original = prefs.value
        compose.onNodeWithText("Qwen3-8B").performScrollTo().assertIsDisplayed()
        reveal(R.string.chat_show_process).performClick()
        compose.onNodeWithText("Qwen3-8B").assertDoesNotExist()
        reveal(R.string.settings_chat_show_model).assertIsOn().assert(hasText(text(R.string.settings141_chat_saved_process)))
        reveal(R.string.settings_chat_show_reasoning).assertIsOn()
        reveal(R.string.chat_show_reasoning_receipt).assertIsOn().assert(hasText(text(R.string.settings141_chat_saved_process)))
        reveal(R.string.settings141_chat_process_results).assertIsOn()
        reveal(R.string.settings_chat_group_show_mood).assertIsOff().performClick()
        reveal(R.string.settings_chat_group_show_reasoning).assertIsOff().performClick()
        reveal(R.string.chat_show_process).performClick()
        compose.onNodeWithText("Qwen3-8B").performScrollTo().assertIsDisplayed()
        reveal(R.string.chat_show_reasoning_receipt).assertIsOn().assert(!hasText(text(R.string.settings141_chat_saved_process)))
        compose.runOnIdle {
            assertEquals(original.copy(groupShowMoodBlock = true, groupShowReasoning = true), prefs.value)
            assertEquals(4, writes.size)
        }
    }

    @Test
    fun timestampAndClockFormatDoNotToggleEachOther() {
        render(SettingsSearchFocus.TimeFormat)
        compose.onNodeWithTag("settings-search-target-TimeFormat")
            .assertIsDisplayed().assert(hasText(text(R.string.settings_chat_24h))).assertIsOff()
        compose.runOnIdle { assertEquals(0, writes.size) }
        reveal(R.string.settings_chat_24h).performClick()
        reveal(R.string.settings_chat_show_timestamp).assertIsOff().performClick()
        compose.onNodeWithText("14:30").performScrollTo().assertIsDisplayed()
        reveal(R.string.settings_chat_show_timestamp).performClick()
        reveal(R.string.settings_chat_24h).assertIsOn()
        compose.onNodeWithText("14:30").assertDoesNotExist()
        compose.runOnIdle { assertEquals(3, writes.size) }
    }

    @Test
    fun sixSectionsShowTheirOwnRowsAndRouteToTheOriginalEditors() {
        render()
        reveal(R.string.settings_chat_message_display)
        reveal(R.string.settings_directory_chat_style).performClick()
        section("chat_interaction")
        reveal(R.string.settings141_chat_input)
        reveal(R.string.settings_chat_expand_button)
        node(R.string.settings_chat_paste_as_file_threshold).assertDoesNotExist()
        reveal(R.string.settings_chat_paste_as_file).performClick()
        reveal(R.string.settings_chat_paste_as_file_threshold)
        reveal(R.string.settings_chat_paste_as_file).performClick()
        node(R.string.settings_chat_paste_as_file_threshold).assertDoesNotExist()
        reveal(R.string.settings_chat_show_composer_send_disclosure)
        reveal(R.string.settings_chat_quick_customize).performClick()
        reveal(R.string.settings_memory_reply_notification)
        section("chat_replies")
        reveal(R.string.settings141_chat_replies)
        reveal(R.string.settings141_chat_detail)
        reveal(R.string.settings_chat_streaming)
        val carryCount = compose.activity.getString(R.string.settings_chat_carry_over_count, prefs.value.carryOverMessageCount)
        compose.onNodeWithText(carryCount).assertDoesNotExist()
        reveal(R.string.settings_chat_carry_over).assertIsOff().performClick()
        compose.onNodeWithText(carryCount).performScrollTo().assertIsDisplayed()
        reveal(R.string.settings_chat_carry_over).performClick()
        compose.onNodeWithText(carryCount).assertDoesNotExist()
        reveal(R.string.settings_chat_custom_title_prompt)
        section("chat_tools")
        reveal(R.string.settings141_chat_tools)
        reveal(SettingsDirectory.title(SettingsEntryId.TOOL_APPROVAL)).performClick()
        reveal(R.string.settings_chat_pause_tool_execution)
        reveal(R.string.settings_chat_tool_rounds)
        node(R.string.settings_chat_prefer_card_output).assertDoesNotExist()
        reveal(R.string.settings_chat_generative_ui).performClick()
        reveal(R.string.settings_chat_prefer_card_output).assertIsOn()
        reveal(R.string.settings_chat_generative_ui).performClick()
        node(R.string.settings_chat_prefer_card_output).assertDoesNotExist()
        compose.runOnIdle { assertEquals(true, prefs.value.preferCardOutput) }
        section("chat_resources")
        reveal(R.string.settings141_chat_resources)
        reveal(R.string.settings_chat_sticker_section).performClick()
        reveal(R.string.settings_security_share_template_section).performClick()
        reveal(SettingsDirectory.title(SettingsEntryId.SESSION_TERMS)).performClick()
        section("chat_performance")
        reveal(R.string.settings141_chat_performance)
        reveal(R.string.settings_chat_performance_mode)
        reveal(R.string.settings_chat_session_cache)
        reveal(R.string.settings_chat_token_estimate)
        compose.runOnIdle { assertEquals(listOf("appearance", "quick", "tools", "stickers", "share", "terms"), routes) }
    }

    @Test
    fun hiddenLevelLandsOnPrerequisiteAndDoesNotWriteUntilClicked() {
        render(SettingsSearchFocus.ReasoningLevel)
        compose.onNodeWithTag("settings-search-target-ReasoningLevel")
            .assertIsDisplayed().assert(hasText(text(R.string.settings141_chat_level_hint))).assertIsOff()
        node(R.string.thinking_global_level).assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, writes.size) }
        val before = prefs.value
        reveal(R.string.settings_chat_force_reasoning).performClick()
        reveal(R.string.thinking_global_level)
        reveal(R.string.settings_chat_force_reasoning).performClick()
        node(R.string.thinking_global_level).assertDoesNotExist()
        compose.runOnIdle { assertEquals(before, prefs.value) }
    }

    @Test
    fun hiddenCardOutputExplainsTheDependencyWithoutEnablingIt() {
        render(SettingsSearchFocus.CardOutput)
        compose.onNodeWithTag("settings-search-target-CardOutput")
            .assertIsDisplayed().assert(hasText(text(R.string.settings141_chat_card_hint))).assertIsOff()
        node(R.string.settings_chat_prefer_card_output).assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, writes.size) }
        reveal(R.string.settings_chat_generative_ui).performClick()
        reveal(R.string.settings_chat_prefer_card_output).assertIsOn()
    }

    @Test
    fun stickerReviewCanBeCancelledAndImportRequiresAnExplicitClick() {
        val visible = mutableStateOf(true)
        var imports = 0
        compose.setContent {
            MuseTheme {
                if (visible.value) {
                    StickerSelectionReview(
                        title = "Preview",
                        summary = "sample.zip",
                        images = emptyList(),
                        onClose = { visible.value = false },
                        onImport = { imports++ },
                    )
                }
            }
        }
        compose.onNodeWithText("sample.zip").assertIsDisplayed()
        node(R.string.common_cancel).performClick()
        compose.runOnIdle {
            assertEquals(0, imports)
            visible.value = true
        }
        node(R.string.import_review_import).performClick()
        compose.runOnIdle { assertEquals(1, imports) }
    }

    @Test
    fun quietReadingPreviewExplainsDisabledToolAndOnlySimulatesApproval() {
        compose.setContent {
            MuseTheme { ReadingPreviewCard(ChatPreferences(showProcess = false, showToolCallDetails = true)) }
        }
        compose.onNodeWithText(text(R.string.settings141_chat_hidden_steps), substring = true).assertIsNotEnabled()
        node(R.string.settings141_chat_simulate).performClick()
        node(R.string.reading_preview_approval_done).assertExists()
    }
}
