package io.zer0.muse.data

import android.content.Context
import android.content.ContextWrapper
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import io.zer0.common.AppJson
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
    fun switchingOffLegacyModelNamesEmitsAndPersistsAnExplicitOptOut() = runBlocking {
        val key = stringPreferencesKey("chat_preferences_json")
        val initialized = booleanPreferencesKey("reply_metadata_initialized")
        val dataStore = context.museSettingsDataStore
        dataStore.edit { prefs ->
            prefs.remove(initialized)
            prefs[key] = """{"agentShowModelName":true,"userBubbleColorArgb":123,"showTimestamp":true}"""
        }
        val settings = ChatSettingsStore(context)
        val before = settings.getChatPreferences()
        assertEquals(true, before.showModelName)
        coroutineScope {
            val observedLegacyValue = CompletableDeferred<Unit>()
            val changed = async(start = CoroutineStart.UNDISPATCHED) {
                settings.chatPreferencesFlow.onEach {
                    if (it.showModelName) observedLegacyValue.complete(Unit)
                }.drop(1).first()
            }
            withTimeout(5_000) { observedLegacyValue.await() }
            settings.updateChatPreferences { it.copy(showModelName = false) }
            assertEquals(before.copy(showModelName = false), withTimeout(5_000) { changed.await() })
        }

        val reentered = ChatSettingsStore(context)
        reentered.migrateCardOutputOnOnce()
        val restored = reentered.getChatPreferences()
        assertEquals(false, restored.showModelName)
        assertEquals(true, restored.agentShowModelName)
        assertEquals(true, restored.showTimestamp)
        assertEquals(123, restored.userBubbleColorArgb)
        assertEquals(true, dataStore.data.first()[initialized])
        val raw = requireNotNull(dataStore.data.first()[key])
        assertEquals(JsonPrimitive(false), AppJson.parseToJsonElement(raw).jsonObject["showModelName"])
    }

    @Test
    fun translucentMoodBackgroundDefaultsOffAndPersistsWithoutChangingMoodBehavior() = runBlocking {
        val key = stringPreferencesKey("chat_preferences_json")
        context.museSettingsDataStore.edit { prefs ->
            prefs[key] = """{"showMoodBlock":false,"agentShowMood":true,"moodExpandedByDefault":true}"""
            prefs[booleanPreferencesKey("reply_metadata_initialized")] = true
        }
        val settings = ChatSettingsStore(context)
        val before = settings.getChatPreferences()
        assertEquals(false, before.showProcessResults)
        assertEquals(false, before.translucentMoodBackground)
        assertEquals(false, before.showAssistantReplyBubbles)
        assertEquals(false, before.showMoodBlock)
        assertEquals(true, before.agentShowMood)
        assertEquals(true, before.moodExpandedByDefault)

        settings.updateChatPreferences { it.copy(translucentMoodBackground = true) }
        assertEquals(before.copy(translucentMoodBackground = true), ChatSettingsStore(context).getChatPreferences())

        settings.updateChatPreferences { it.copy(translucentMoodBackground = false) }
        assertEquals(before, ChatSettingsStore(context).getChatPreferences())

        settings.updateChatPreferences { it.copy(showAssistantReplyBubbles = true) }
        assertEquals(before.copy(showAssistantReplyBubbles = true), ChatSettingsStore(context).getChatPreferences())
    }

    @Test
    fun upgradeForcesTranslucentMoodBackgroundOffOnceAndKeepsLaterOptIn() = runBlocking {
        val files = File(context.cacheDir, "old-translucent-settings").apply { mkdirs() }
        val scope = CoroutineScope(Dispatchers.IO)
        val legacyStore = PreferenceDataStoreFactory.create(scope = scope) {
            File(files, "datastore/muse_settings.preferences_pb")
        }
        val key = stringPreferencesKey("chat_preferences_json")
        val oldJson = """{"translucentMoodBackground":true,"showModelName":true,"showMoodBlock":false,"futureField":"kept"}"""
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
        assertEquals(false, firstRead.translucentMoodBackground)
        assertEquals(true, firstRead.showModelName)
        assertEquals(false, firstRead.showMoodBlock)
        val migratedJson = upgradedContext.museSettingsDataStore.data.first()[key].orEmpty()
        assertEquals(
            AppJson.parseToJsonElement(oldJson.replace("\"translucentMoodBackground\":true", "\"translucentMoodBackground\":false")),
            AppJson.parseToJsonElement(migratedJson),
        )
        assertEquals(false, TranslucentMoodBackgroundDefaultOffMigration.shouldMigrate(upgradedContext.museSettingsDataStore.data.first()))

        settings.updateChatPreferences { it.copy(translucentMoodBackground = true) }
        assertEquals(false, TranslucentMoodBackgroundDefaultOffMigration.shouldMigrate(upgradedContext.museSettingsDataStore.data.first()))
        assertEquals(true, ChatSettingsStore(upgradedContext).getChatPreferences().translucentMoodBackground)
    }

    @Test
    fun previouslySavedMoodBackgroundOffSurvivesAnUnrelatedUpdate() = runBlocking {
        val key = stringPreferencesKey("chat_preferences_json")
        val store = context.museSettingsDataStore
        store.edit { prefs ->
            prefs[key] = """{"translucentMoodBackground":false,"showReasoning":true,"agentShowThinking":true}"""
        }
        val settings = ChatSettingsStore(context)
        val before = settings.getChatPreferences()
        assertEquals(false, before.translucentMoodBackground)
        assertEquals(true, before.showReasoning)
        assertEquals(false, before.agentShowThinking)

        settings.updateChatPreferences { it.copy(showModelName = true) }

        assertEquals(before.copy(showModelName = true), ChatSettingsStore(context).getChatPreferences())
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
    fun legacyPreferencesKeepTheirValuesAndDefaultToThemeText() = runBlocking {
        val key = stringPreferencesKey("chat_preferences_json")
        val legacy = ChatPreferences(
            streamResponse = false,
            showModelName = true,
            assistantBubbleless = true,
            showAssistantReplyBubbles = true,
            userBubbleColorArgb = 0xFF325984.toInt(),
        )
        val currentJson = AppJson.parseToJsonElement(AppJson.encodeToString(ChatPreferences.serializer(), legacy)).jsonObject
        val legacyJson = JsonObject(
            currentJson - setOf("userTextColorMode", "assistantTextColorMode", "userTextColorArgb", "assistantTextColorArgb"),
        )
        context.museSettingsDataStore.edit { it[key] = legacyJson.toString() }

        val reloaded = ChatSettingsStore(context).getChatPreferences()
        assertEquals(legacy, reloaded)
        assertEquals(ChatTextColorMode.THEME, reloaded.userTextColorMode)
        assertEquals(ChatTextColorMode.THEME, reloaded.assistantTextColorMode)
        assertNull(reloaded.userTextColorArgb)
        assertNull(reloaded.assistantTextColorArgb)
    }

    @Test
    fun unknownModesAndInvalidArgbDoNotResetOtherPreferences() = runBlocking {
        val key = stringPreferencesKey("chat_preferences_json")
        val settings = ChatSettingsStore(context)
        val dataStore = context.museSettingsDataStore
        dataStore.edit {
            it[key] = """{"userTextColorMode":"FUTURE","assistantTextColorMode":"CUSTOM","userTextColorArgb":-1,"assistantTextColorArgb":{"red":1},"showTimestamp":true,"streamResponse":false}"""
        }

        val before = settings.getChatPreferences()
        assertEquals(ChatTextColorMode.THEME, before.userTextColorMode)
        assertEquals(-1, before.userTextColorArgb)
        assertEquals(ChatTextColorMode.CUSTOM, before.assistantTextColorMode)
        assertNull(before.assistantTextColorArgb)
        assertEquals(true, before.showTimestamp)
        assertEquals(false, before.streamResponse)

        settings.updateChatPreferences { it.copy(enterToSend = true) }
        assertEquals(before.copy(enterToSend = true), ChatSettingsStore(context).getChatPreferences())

        dataStore.edit {
            it[key] = """{"userTextColorMode":[],"assistantTextColorMode":"AUTO","userTextColorArgb":-4294967296,"assistantTextColorArgb":16777215,"showTimestamp":true}"""
        }
        val malformed = settings.getChatPreferences()
        assertEquals(ChatTextColorMode.THEME, malformed.userTextColorMode)
        assertEquals(ChatTextColorMode.AUTO, malformed.assistantTextColorMode)
        assertNull(malformed.userTextColorArgb)
        assertNull(malformed.assistantTextColorArgb)
        assertEquals(true, malformed.showTimestamp)
    }

    @Test
    fun textColorsRoundTripAcrossLanguageChangesAndRestoreIndependently() = runBlocking {
        val settings = ChatSettingsStore(context)
        val original = ChatPreferences(
            userTextColorMode = ChatTextColorMode.CUSTOM,
            userTextColorArgb = 0xFFA9364D.toInt(),
            assistantTextColorMode = ChatTextColorMode.AUTO,
            assistantTextColorArgb = 0xFF153E70.toInt(),
            assistantBubbleColorArgb = 0xFF204758.toInt(),
        )
        settings.updateChatPreferences { original }
        val appSettings = AppSettingsStore(context)
        appSettings.saveLanguage("en")
        assertEquals("en", appSettings.languageFlow.first())
        assertEquals(original, ChatSettingsStore(context).getChatPreferences())

        appSettings.saveLanguage("ja")
        assertEquals("ja", appSettings.languageFlow.first())
        assertEquals(original, ChatSettingsStore(context).getChatPreferences())

        settings.updateChatPreferences { it.copy(userTextColorMode = ChatTextColorMode.THEME, userTextColorArgb = null) }
        assertEquals(
            original.copy(userTextColorMode = ChatTextColorMode.THEME, userTextColorArgb = null),
            ChatSettingsStore(context).getChatPreferences(),
        )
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
