package io.zer0.muse.ui.settings

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.core.graphics.ColorUtils
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.ai.core.ProxyProvider
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.ChatSettingsStore
import io.zer0.muse.data.ChatTextColorMode
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.audit.AuditLogDao
import io.zer0.muse.data.audit.AuditLogEntity
import io.zer0.muse.data.audit.AuditLogger
import io.zer0.muse.data.museSettingsDataStore
import io.zer0.muse.ui.chat.exportChatTextColorCapture
import io.zer0.muse.ui.common.feedback.MUSE_DIALOG_CARD_TAG
import io.zer0.muse.ui.theme.InstalledSkin
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.ui.theme.PluginSkinSource
import io.zer0.muse.util.RuntimeLocaleProvider
import io.zer0.muse.util.withAppLanguage
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import java.io.File
import kotlin.io.path.createTempDirectory

@RunWith(AndroidJUnit4::class)
class ChatTextColorSettingsDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun realAppearancePageKeepsTheSlotsIndependentAndPersistsConfirmedEdits() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = createTempDirectory(context.cacheDir.toPath(), "chat-text-color-settings-").toFile()
        val isolated = ChatColorSettingsContext(context, directory.resolve("live"))
        val rawKey = stringPreferencesKey("chat_preferences_json")
        val oldPreferences = """{"showAssistantName":false,"messageFontScale":1.2,"assistantBubbleless":true}"""
        val originalProxy = ProxyProvider.get()
        val settings = SettingsRepository(isolated, AuditLogger(UnusedChatColorAuditDao))
        val services = koinApplication {
            modules(
                module {
                    single { settings }
                    single<PluginSkinSource> { EmptyChatColorSkinSource }
                },
            )
        }
        val userColor = ColorUtils.HSLToColor(floatArrayOf(328f, 0.70f, 0.72f))
        val assistantColor = ColorUtils.HSLToColor(floatArrayOf(223f, 0.85f, 0.27f))
        var showPage by mutableStateOf(true)
        try {
            runBlocking { isolated.museSettingsDataStore.edit { it[rawKey] = oldPreferences } }
            val legacy = runBlocking { settings.getChatPreferences() }
            assertEquals(ChatTextColorMode.THEME, legacy.userTextColorMode)
            assertEquals(ChatTextColorMode.THEME, legacy.assistantTextColorMode)
            assertNull(legacy.userTextColorArgb)
            assertNull(legacy.assistantTextColorArgb)
            assertEquals(1.2f, legacy.messageFontScale, 0f)
            assertTrue(legacy.assistantBubbleless)

            compose.setContent {
                if (showPage) {
                    RuntimeLocaleProvider("zh-CN") {
                        val localized = LocalContext.current
                        val localSettings = remember(localized) { ChatColorSettingsContext(localized, isolated.filesDir) }
                        CompositionLocalProvider(LocalContext provides localSettings) {
                            KoinIsolatedContext(services) {
                                MuseTheme(darkTheme = false) {
                                    SettingsAppearanceSectionPage(AppearanceSection.CHAT_STYLE, onBack = {}, onOpenMaterials = {})
                                }
                            }
                        }
                    }
                }
            }

            openSlot(USER_ENTRY)
            mode(THEME).assertIsSelected()
            mode(CUSTOM).performClick()
            field().performScrollTo().performTextReplacement("hsl(999 50% 20%)")
            compose.onNodeWithTag(SAVE).assertIsNotEnabled()
            compose.onNodeWithTag(CANCEL).performClick()
            awaitClosed()
            assertEquals(oldPreferences, runBlocking { isolated.museSettingsDataStore.data.first()[rawKey] })

            editCustom(USER_ENTRY, "hsl(328 70% 72%)")
            awaitPreferences(settings) {
                it.userTextColorMode == ChatTextColorMode.CUSTOM && it.userTextColorArgb == userColor
            }
            openSlot(ASSISTANT_ENTRY)
            mode(THEME).assertIsSelected()
            mode(AUTO).performClick()
            compose.onNodeWithTag(SAVE).performClick()
            awaitPreferences(settings) { it.assistantTextColorMode == ChatTextColorMode.AUTO }
            awaitClosed()

            editCustom(ASSISTANT_ENTRY, "hsl(223 85% 27%)")
            val both = awaitPreferences(settings) {
                it.assistantTextColorMode == ChatTextColorMode.CUSTOM && it.assistantTextColorArgb == assistantColor
            }
            assertEquals(
                legacy.copy(
                    userTextColorMode = ChatTextColorMode.CUSTOM,
                    userTextColorArgb = userColor,
                    assistantTextColorMode = ChatTextColorMode.CUSTOM,
                    assistantTextColorArgb = assistantColor,
                ),
                both,
            )

            val diskPath = "datastore/muse_settings.preferences_pb"
            val reopened = ChatColorSettingsContext(context, directory.resolve("reopened"))
            isolated.filesDir.resolve(diskPath).copyTo(reopened.filesDir.resolve(diskPath))
            assertEquals(both, runBlocking { ChatSettingsStore(reopened).getChatPreferences() })

            openSlot(USER_ENTRY)
            mode(CUSTOM).assertIsSelected()
            exportChatTextColorCapture("editor-custom-zh", compose.onNodeWithTag(MUSE_DIALOG_CARD_TAG))
            val hue = context.withAppLanguage("zh-CN").getString(R.string.settings_theme_custom_color_h)
            compose.onNodeWithContentDescription(hue).performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) {
                assertTrue(it(45f))
            }
            field().performScrollTo().performTextReplacement("hsl(120 90% 50%)")
            compose.onNodeWithTag(CANCEL).performClick()
            awaitClosed()
            assertEquals(both, runBlocking { settings.getChatPreferences() })

            openSlot(USER_ENTRY)
            compose.onNodeWithTag(RESET).performScrollTo().performClick()
            if (compose.onAllNodes(hasTestTag(SAVE)).fetchSemanticsNodes().isNotEmpty()) {
                mode(THEME).assertIsSelected()
                compose.onNodeWithTag(SAVE).performClick()
            }
            val reset = awaitPreferences(settings) { it.userTextColorMode == ChatTextColorMode.THEME }
            assertEquals(ChatTextColorMode.CUSTOM, reset.assistantTextColorMode)
            assertEquals(assistantColor, reset.assistantTextColorArgb)
            awaitClosed()
        } finally {
            try {
                compose.runOnUiThread { showPage = false }
                compose.waitForIdle()
            } finally {
                settings.shutdown()
                ProxyProvider.set(originalProxy)
                services.close()
                check(directory.deleteRecursively()) { "Could not remove the synthetic chat color preferences" }
            }
        }
    }

    private fun openSlot(tag: String) {
        compose.onNodeWithTag(tag).performScrollTo().performClick()
        compose.onNodeWithTag(SAVE).assertIsDisplayed()
    }

    private fun editCustom(slot: String, code: String) {
        openSlot(slot)
        mode(CUSTOM).performClick()
        field().performScrollTo().performTextReplacement(code)
        compose.onNodeWithTag(SAVE).assertIsEnabled().performClick()
        awaitClosed()
    }

    private fun mode(tag: String) = compose.onNodeWithTag(tag).performScrollTo()

    private fun field() = compose.onNode(hasSetTextAction(), useUnmergedTree = true)

    private fun awaitClosed() {
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag(SAVE)).fetchSemanticsNodes().isEmpty() }
    }

    private fun awaitPreferences(settings: SettingsRepository, predicate: (ChatPreferences) -> Boolean): ChatPreferences {
        compose.waitUntil(10_000) { runBlocking { predicate(settings.getChatPreferences()) } }
        return runBlocking { settings.getChatPreferences() }
    }

    private companion object {
        const val USER_ENTRY = "chat_text_color_user"
        const val ASSISTANT_ENTRY = "chat_text_color_assistant"
        const val THEME = "chat_text_mode_theme"
        const val AUTO = "chat_text_mode_auto"
        const val CUSTOM = "chat_text_mode_custom"
        const val SAVE = "chat_text_color_save"
        const val CANCEL = "chat_text_color_cancel"
        const val RESET = "chat_text_color_reset"
    }
}

private class ChatColorSettingsContext(base: Context, private val directory: File) : ContextWrapper(base) {
    override fun getApplicationContext(): Context = this
    override fun getFilesDir(): File = directory
    override fun getSharedPreferences(name: String, mode: Int) =
        super.getSharedPreferences("${directory.parentFile?.name}-${directory.name}-$name", mode)
}

private object EmptyChatColorSkinSource : PluginSkinSource {
    override fun listInstalledSkins(includeDisabled: Boolean): List<InstalledSkin> = emptyList()
    override val revisionFlow = flowOf(0)
}

private object UnusedChatColorAuditDao : AuditLogDao {
    override suspend fun insert(log: AuditLogEntity): Long = error("Chat appearance does not write audit logs")
    override suspend fun query(limit: Int, offset: Int): List<AuditLogEntity> = error("No audit log is available")
    override suspend fun count(): Int = error("No audit log is available")
    override suspend fun deleteOldest(n: Int): Unit = error("No audit log is available")
    override suspend fun deleteOlderThan(before: Long): Unit = error("No audit log is available")
    override suspend fun deleteAll(): Unit = error("No audit log is available")
}
