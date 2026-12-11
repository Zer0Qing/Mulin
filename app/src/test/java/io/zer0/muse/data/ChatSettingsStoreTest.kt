package io.zer0.muse.data

import android.content.Context
import android.content.ContextWrapper
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import io.zer0.common.AppJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ChatSettingsStoreTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun upgradeHidesOnlyReceiptBeforeFirstReadAndKeepsLaterOptIn() = runBlocking {
        val files = File(context.cacheDir, "old-receipt-settings").apply { mkdirs() }
        val scope = CoroutineScope(Dispatchers.IO)
        val legacyStore = PreferenceDataStoreFactory.create(scope = scope) {
            File(files, "datastore/muse_settings.preferences_pb")
        }
        val key = stringPreferencesKey("chat_preferences_json")
        val oldJson = """{"showReasoningReceipt":true,"showModelName":true,"showMoodBlock":false,"showReasoning":false,"forceReasoning":true,"futureField":"kept"}"""
        try {
            legacyStore.edit { prefs ->
                prefs[key] = oldJson
                prefs[booleanPreferencesKey("reply_metadata_initialized")] = true
            }
        } finally {
            scope.coroutineContext[Job]?.cancelAndJoin()
        }
        val upgradedContext = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = files
        }
        val settings = ChatSettingsStore(upgradedContext)
        val firstRead = settings.getChatPreferences()
        assertEquals(false, firstRead.showReasoningReceipt)
        assertEquals(true, firstRead.showModelName)
        assertEquals(false, firstRead.showMoodBlock)
        assertEquals(false, firstRead.showReasoning)
        assertEquals(true, firstRead.forceReasoning)
        val migratedJson = upgradedContext.museSettingsDataStore.data.first()[key].orEmpty()
        assertEquals(
            AppJson.parseToJsonElement(oldJson.replace("\"showReasoningReceipt\":true", "\"showReasoningReceipt\":false")),
            AppJson.parseToJsonElement(migratedJson),
        )

        settings.updateChatPreferences { it.copy(showReasoningReceipt = true) }
        ChatSettingsStore(upgradedContext).migrateCardOutputOnOnce()
        assertEquals(false, HideReasoningReceiptMigration.shouldMigrate(upgradedContext.museSettingsDataStore.data.first()))
        assertEquals(true, ChatSettingsStore(upgradedContext).getChatPreferences().showReasoningReceipt)
    }

    @Test
    fun chatPreferencesCanBeReadAndUpdatedWithTheRetired310Flag() = runBlocking {
        val legacyFlag = booleanPreferencesKey("message_gestures_hint_v1")
        val chatPreferences = stringPreferencesKey("chat_preferences_json")
        val store = context.museSettingsDataStore
        store.edit { prefs ->
            prefs[legacyFlag] = true
            prefs[chatPreferences] = """{"streamResponse":false,"showModelName":true}"""
        }
        val settings = ChatSettingsStore(context)
        val before = settings.getChatPreferences()
        assertEquals(false, before.streamResponse)
        assertEquals(true, before.showModelName)

        settings.updateChatPreferences { it.copy(enterToSend = true) }

        assertEquals(before.copy(enterToSend = true), ChatSettingsStore(context).getChatPreferences())
        assertEquals(true, store.data.first()[legacyFlag])
    }

    @Test
    fun chatSettings_defaultsThenSaveUpdates() = runBlocking {
        val store = ChatSettingsStore(context)

        assertEquals(false, store.tokenEstimateEnabledFlow.first())
        assertEquals(true, store.pasteAsFileEnabledFlow.first())
        assertEquals(2000, store.pasteAsFileThresholdFlow.first())
        assertEquals(false, store.floorLimiterEnabledFlow.first())
        assertEquals(16, store.floorLimitFlow.first())

        store.saveTokenEstimateEnabled(true)
        store.savePasteAsFileEnabled(false)
        store.savePasteAsFileThreshold(3000)
        store.saveFloorLimiterEnabled(true)
        store.saveFloorLimit(32)

        assertEquals(true, store.tokenEstimateEnabledFlow.first())
        assertEquals(false, store.pasteAsFileEnabledFlow.first())
        assertEquals(3000, store.pasteAsFileThresholdFlow.first())
        assertEquals(true, store.floorLimiterEnabledFlow.first())
        assertEquals(32, store.floorLimitFlow.first())
    }

    @Test
    fun preferredCardsDefaultOnAndKeepAnExplicitOptOutAcrossStartup() = runBlocking {
        val key = androidx.datastore.preferences.core.stringPreferencesKey("chat_preferences_json")
        context.museSettingsDataStore.edit { it.remove(key) }
        val store = ChatSettingsStore(context)
        assertEquals(true, store.getChatPreferences().preferCardOutput)
        store.updateChatPreferences { it.copy(preferCardOutput = false, assistantBubbleless = true, bubbleRadius = 8) }
        ChatSettingsStore(context).migrateCardOutputOnOnce()
        val restored = ChatSettingsStore(context).getChatPreferences()
        assertEquals(false, restored.preferCardOutput)
        assertEquals(true, restored.assistantBubbleless)
        assertEquals(8, restored.bubbleRadius)
    }

    @Test
    fun chatPreferences_roundTrips() = runBlocking {
        val store = ChatSettingsStore(context)
        val custom = ChatPreferences(
            showTokenEstimate = false,
            streamResponse = false,
            autoScrollToBottom = false,
            enterToSend = true,
            hapticFeedback = false,
            predictiveBackEnabled = false,
        )
        store.saveChatPreferences(custom)

        val loaded = store.getChatPreferences()
        assertEquals(false, loaded.showTokenEstimate)
        assertEquals(false, loaded.streamResponse)
        assertEquals(true, loaded.enterToSend)
        assertEquals(false, loaded.hapticFeedback)
        assertEquals(false, loaded.predictiveBackEnabled)
    }

    @Test
    fun chatPreferences_legacyJsonUsesPredictiveBackDefault() {
        val legacyJson = """{"streamResponse":false,"hapticFeedback":true}"""

        val loaded = AppJson.decodeFromString(ChatPreferences.serializer(), legacyJson)

        // 默认关：老配置里没有这个字段时按"不启用预测性返回"处理。
        assertEquals(false, loaded.predictiveBackEnabled)
    }

    @Test
    fun bubbleColorsAreOptionalAndRestoreIndependently() = runBlocking {
        val original = AppJson.decodeFromString(ChatPreferences.serializer(), """{"assistantBubbleless":true,"bubbleRadius":8}""")
        assertEquals(null, original.userBubbleColorArgb)
        assertEquals(null, original.assistantBubbleColorArgb)
        val settings = ChatSettingsStore(context)
        settings.saveChatPreferences(original)
        val user = 0xFF325984.toInt()
        val assistant = 0xFFF0C8A4.toInt()
        settings.updateChatPreferences { it.copy(userBubbleColorArgb = user) }
        settings.updateChatPreferences { it.copy(assistantBubbleColorArgb = assistant) }
        val reloaded = ChatSettingsStore(context).getChatPreferences()
        assertEquals(original.copy(userBubbleColorArgb = user, assistantBubbleColorArgb = assistant), reloaded)

        settings.updateChatPreferences { it.copy(userBubbleColorArgb = null) }
        assertEquals(original.copy(assistantBubbleColorArgb = assistant), settings.getChatPreferences())
    }

    @Test
    fun updateChatPreferences_appliesAtomicallyWithoutClobberingOtherFields() = runBlocking {
        val store = ChatSettingsStore(context)
        store.updateChatPreferences { it.copy(showTokenEstimate = false, streamResponse = false) }
        // 第二次只改另一个字段，不应把上一步的两项改动回退
        store.updateChatPreferences { it.copy(enterToSend = true) }

        val loaded = store.getChatPreferences()
        assertEquals(false, loaded.showTokenEstimate)
        assertEquals(false, loaded.streamResponse)
        assertEquals(true, loaded.enterToSend)
    }

    @Test
    fun updateChatPreferences_concurrentUpdatesDoNotLoseWrites() = runBlocking {
        val store = ChatSettingsStore(context)
        kotlinx.coroutines.coroutineScope {
            listOf(
                launch { store.updateChatPreferences { it.copy(showReasoning = false) } },
                launch { store.updateChatPreferences { it.copy(showModelName = false) } },
                launch { store.updateChatPreferences { it.copy(showTimestamp = true) } },
            ).forEach { it.join() }
        }

        val loaded = store.getChatPreferences()
        // 三处并发写都应存活，不出现后写覆盖前写
        assertEquals(false, loaded.showReasoning)
        assertEquals(false, loaded.showModelName)
        assertEquals(true, loaded.showTimestamp)
    }

    @Test
    fun corruptPreferencesJson_isBackedUpAndReset() = runBlocking {
        val store = ChatSettingsStore(context)
        // 直接往 DataStore 写坏 JSON
        context.museSettingsDataStore.edit { prefs ->
            prefs[androidx.datastore.preferences.core.stringPreferencesKey("chat_preferences_json")] = "{not-json"
        }
        // 触发一次更新，应备份坏值并正常写入新值
        store.updateChatPreferences { it.copy(showTokenEstimate = false) }

        val backup =
            context.getSharedPreferences("muse_settings_corrupt_backup", Context.MODE_PRIVATE)
                .getString("chat_preferences_json_corrupt", null)
        assertEquals("{not-json", backup)
        assertEquals(false, store.getChatPreferences().showTokenEstimate)
    }
}
